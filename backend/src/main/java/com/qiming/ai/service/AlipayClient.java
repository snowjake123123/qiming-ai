package com.qiming.ai.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 支付宝开放平台客户端（RSA2）：新版校区级支付体系使用。
 *
 * <p>支持：电脑网站扫码（alipay.trade.precreate）、手机网站支付（alipay.trade.wap.pay 跳转）、
 * 查单（alipay.trade.query）、关单（alipay.trade.close）、退款（alipay.trade.refund 同步返回）、
 * 交易账单下载（alipay.data.dataservice.bill.downloadurl.query）与异步通知验签。</p>
 *
 * <p>本地 mock：仅 {@code pay_alipay_config.mock_enabled} 打开且为本地 profile 时生效，
 * 预下单返回假二维码 / 跳转地址，付款由 mock 接口标记后走与真实回调一致的入账链路。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AlipayClient {

    private static final String PROD_GATEWAY = "https://openapi.alipay.com/gateway.do";
    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final ObjectMapper objectMapper;
    private final HttpClient httpClient = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();

    /** mock：outTradeNo → 金额（元） */
    private final Map<String, java.math.BigDecimal> mockPaid = new ConcurrentHashMap<>();
    /** mock：outRefundNo → SUCCESS / FAIL */
    private final Map<String, String> mockRefundResults = new ConcurrentHashMap<>();

    public record PrepayResult(String qrCode, String h5Url) {
    }

    public record QueryResult(boolean success, String tradeNo, java.math.BigDecimal amount,
                              String tradeState, String raw) {
        public static QueryResult notFound() {
            return new QueryResult(false, null, null, "NOTPAY", null);
        }
    }

    public record RefundResult(String refundIdWx, String status) {
    }

    public static class AlipayApiException extends RuntimeException {
        private final String code;

        public AlipayApiException(String code, String message) {
            super(message);
            this.code = code;
        }

        public String getCode() {
            return code;
        }
    }

    // ==================== 预下单 ====================

    /**
     * 预下单：NATIVE → alipay.trade.precreate 返回 qr_code（支付宝扫码链接）；
     * H5 → alipay.trade.wap.pay 返回带签名的网关跳转地址。
     */
    public PrepayResult prepay(AlipayConfigService.AlipayConfig cfg, String outTradeNo, String subject,
                               String channel, java.math.BigDecimal amount) {
        if (cfg.mockEnabled()) {
            String qr = "https://qr.alipay.com/mock/" + outTradeNo;
            String h5 = "https://openapi.alipay.com/gateway.do?mock_h5=1&out_trade_no=" + outTradeNo;
            return new PrepayResult("H5".equals(channel) ? null : qr, "H5".equals(channel) ? h5 : null);
        }
        Map<String, Object> biz = new LinkedHashMap<>();
        biz.put("out_trade_no", outTradeNo);
        biz.put("total_amount", amount.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString());
        biz.put("subject", clip(subject == null || subject.isBlank() ? "课程报名" : subject, 128));
        if ("H5".equals(channel)) {
            biz.put("product_code", "QUICK_WAP_WAY");
            TreeMap<String, String> params = signedParams(cfg, "alipay.trade.wap.pay", biz, true);
            String url = PROD_GATEWAY + "?" + encodeParams(params);
            return new PrepayResult(null, url);
        }
        biz.put("product_code", "FACE_TO_FACE_PAYMENT");
        TreeMap<String, String> params = signedParams(cfg, "alipay.trade.precreate", biz, true);
        JsonNode node = request(cfg, params, "alipay_trade_precreate_response");
        String qr = node.path("qr_code").asText(null);
        if (qr == null || qr.isBlank()) {
            throw new AlipayApiException("PREPAY_FAILED", "支付宝预下单未返回 qr_code");
        }
        return new PrepayResult(qr, null);
    }

    // ==================== 查单 / 关单 ====================

    public QueryResult queryOrder(AlipayConfigService.AlipayConfig cfg, String outTradeNo) {
        if (cfg.mockEnabled()) {
            java.math.BigDecimal paid = mockPaid.get(outTradeNo);
            if (paid == null) {
                return QueryResult.notFound();
            }
            String tradeNo = "MOCKALI" + outTradeNo;
            return new QueryResult(true, tradeNo, paid, "TRADE_SUCCESS",
                    "{\"trade_status\":\"TRADE_SUCCESS\",\"out_trade_no\":\"" + outTradeNo
                            + "\",\"trade_no\":\"" + tradeNo + "\",\"total_amount\":\""
                            + paid.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString() + "\"}");
        }
        Map<String, Object> biz = new LinkedHashMap<>();
        biz.put("out_trade_no", outTradeNo);
        TreeMap<String, String> params = signedParams(cfg, "alipay.trade.query", biz, false);
        JsonNode root = post(cfg, params);
        JsonNode node = root.path("alipay_trade_query_response");
        String code = node.path("code").asText("");
        String subCode = node.path("sub_code").asText("");
        if ("40004".equals(code) && (subCode.contains("TRADE_NOT_EXIST") || subCode.contains("ORDER_NOT_EXIST"))) {
            return QueryResult.notFound();
        }
        checkNode(node, "查询订单");
        String status = node.path("trade_status").asText("");
        String tradeNo = node.path("trade_no").asText(null);
        java.math.BigDecimal amount = parseAmount(node.path("total_amount").asText("0"));
        boolean success = "TRADE_SUCCESS".equals(status) || "TRADE_FINISHED".equals(status);
        return new QueryResult(success, tradeNo, amount, status, node.toString());
    }

    public void closeOrder(AlipayConfigService.AlipayConfig cfg, String outTradeNo) {
        if (cfg.mockEnabled()) {
            return;
        }
        Map<String, Object> biz = new LinkedHashMap<>();
        biz.put("out_trade_no", outTradeNo);
        TreeMap<String, String> params = signedParams(cfg, "alipay.trade.close", biz, false);
        JsonNode node = request(cfg, params, "alipay_trade_close_response");
        checkNode(node, "关闭交易");
    }

    // ==================== 退款 ====================

    /**
     * 退款：alipay.trade.refund 同步返回结果（code=10000 视为成功；fund_change=N 表示重复请求或未发生资金变动）。
     */
    public RefundResult refund(AlipayConfigService.AlipayConfig cfg, String outTradeNo, String outRefundNo,
                               java.math.BigDecimal refundAmount, java.math.BigDecimal totalAmount, String reason) {
        if (cfg.mockEnabled()) {
            String mockResult = mockRefundResults.getOrDefault(outRefundNo, "SUCCESS");
            if (!"SUCCESS".equals(mockResult)) {
                throw new AlipayApiException("REFUND_FAILED", "模拟退款失败：账户余额不足");
            }
            return new RefundResult("MOCKALIREFUND" + outRefundNo, "SUCCESS");
        }
        Map<String, Object> biz = new LinkedHashMap<>();
        biz.put("out_trade_no", outTradeNo);
        biz.put("refund_amount", refundAmount.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString());
        biz.put("out_request_no", outRefundNo);
        if (reason != null && !reason.isBlank()) {
            biz.put("refund_reason", clip(reason, 80));
        }
        TreeMap<String, String> params = signedParams(cfg, "alipay.trade.refund", biz, false);
        JsonNode node = request(cfg, params, "alipay_trade_refund_response");
        checkNode(node, "退款");
        return new RefundResult(node.path("trade_no").asText(null), "SUCCESS");
    }

    // ==================== 账单 ====================

    /**
     * 下载 T-1 交易账单：申请下载地址 → 下载 zip → 解压出含「商户订单号 / 支付宝交易号」的明细 CSV（GBK 编码）。
     */
    public String downloadBill(AlipayConfigService.AlipayConfig cfg, java.time.LocalDate billDate) {
        if (cfg.mockEnabled()) {
            return null;
        }
        Map<String, Object> biz = new LinkedHashMap<>();
        biz.put("bill_type", "trade");
        biz.put("bill_date", billDate.toString());
        TreeMap<String, String> params = signedParams(cfg,
                "alipay.data.dataservice.bill.downloadurl.query", biz, false);
        JsonNode node = request(cfg, params, "alipay_data_dataservice_bill_downloadurl_query_response");
        checkNode(node, "申请账单下载地址");
        String downloadUrl = node.path("bill_download_url").asText(null);
        if (downloadUrl == null || downloadUrl.isBlank()) {
            return null;
        }
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(downloadUrl))
                    .timeout(Duration.ofSeconds(30)).GET().build();
            HttpResponse<byte[]> response = httpClient.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() >= 400) {
                throw new AlipayApiException("BILL_DOWNLOAD_FAILED", "支付宝账单下载失败 " + response.statusCode());
            }
            return decodeBill(response.body());
        } catch (AlipayApiException e) {
            throw e;
        } catch (Exception e) {
            throw new AlipayApiException("BILL_DOWNLOAD_FAILED", "支付宝账单下载失败：" + e.getMessage());
        }
    }

    private String decodeBill(byte[] data) {
        if (data == null || data.length == 0) {
            return "";
        }
        Charset gbk = Charset.forName("GBK");
        // zip（PK 头）：逐个条目解码，优先取含明细表头的 CSV
        if (data.length > 4 && data[0] == 0x50 && data[1] == 0x4b) {
            String fallback = null;
            try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(data), gbk)) {
                ZipEntry entry;
                while ((entry = zip.getNextEntry()) != null) {
                    if (entry.isDirectory() || !entry.getName().toLowerCase().endsWith(".csv")) {
                        continue;
                    }
                    String text = new String(zip.readAllBytes(), gbk);
                    if (text.contains("商户订单号") && text.contains("支付宝交易号")) {
                        return text;
                    }
                    if (fallback == null && text.contains("商户订单号")) {
                        fallback = text;
                    }
                }
            } catch (Exception e) {
                throw new AlipayApiException("BILL_PARSE_FAILED", "支付宝账单解压失败：" + e.getMessage());
            }
            return fallback == null ? "" : fallback;
        }
        return new String(data, gbk);
    }

    // ==================== 回调验签 ====================

    /**
     * 异步通知验签：剔除 sign / sign_type 与空值，按参数名升序拼 k=v&...，用支付宝公钥做 RSA2 验签。
     */
    public boolean verifyNotify(AlipayConfigService.AlipayConfig cfg, Map<String, String> params) {
        if (params == null || params.isEmpty()) {
            return false;
        }
        String sign = params.get("sign");
        if (sign == null || sign.isBlank()) {
            return false;
        }
        PublicKey publicKey = PayConfigService.parsePublicKey(cfg.publicKey());
        if (publicKey == null) {
            throw new AlipayApiException("PUBLIC_KEY_INVALID", "支付宝公钥不可用");
        }
        TreeMap<String, String> sorted = new TreeMap<>();
        for (Map.Entry<String, String> entry : params.entrySet()) {
            String key = entry.getKey();
            String value = entry.getValue();
            if ("sign".equals(key) || "sign_type".equals(key)) {
                continue;
            }
            if (value == null || value.isEmpty()) {
                continue;
            }
            sorted.put(key, value);
        }
        try {
            Signature verifier = Signature.getInstance("SHA256withRSA");
            verifier.initVerify(publicKey);
            verifier.update(joinRaw(sorted).getBytes(StandardCharsets.UTF_8));
            return verifier.verify(Base64.getDecoder().decode(sign));
        } catch (Exception e) {
            log.warn("alipay notify verify failed: {}", e.getMessage());
            return false;
        }
    }

    // ==================== 连通性自检 ====================

    /** 查询一笔不存在的订单：返回 ACQ.TRADE_NOT_EXIST 说明应用凭据与网络正常 */
    public AlipayConfigService.CheckResult selfCheck(AlipayConfigService.AlipayConfig cfg) {
        String probe = "SELFCHECK" + System.currentTimeMillis();
        try {
            QueryResult result = queryOrder(cfg, probe);
            if (!result.success()) {
                return new AlipayConfigService.CheckResult(true, "配置连通性检查通过（查询返回交易不存在）");
            }
            return new AlipayConfigService.CheckResult(true, "配置连通性检查通过");
        } catch (AlipayApiException e) {
            if (e.getMessage() != null && (e.getMessage().contains("交易不存在")
                    || e.getCode().contains("TRADE_NOT_EXIST") || e.getMessage().contains("TRADE_NOT_EXIST"))) {
                return new AlipayConfigService.CheckResult(true, "配置连通性检查通过（查询返回交易不存在）");
            }
            return new AlipayConfigService.CheckResult(false, "连通性检查失败：" + e.getMessage());
        }
    }

    // ==================== mock 控制（仅本地） ====================

    public void markMockPaid(String outTradeNo, java.math.BigDecimal amount) {
        mockPaid.put(outTradeNo, amount);
    }

    public boolean isMockPaid(String outTradeNo) {
        return mockPaid.containsKey(outTradeNo);
    }

    public void mockRefundResult(String outRefundNo, String result) {
        mockRefundResults.put(outRefundNo, result);
    }

    // ==================== HTTP / 签名 ====================

    private TreeMap<String, String> signedParams(AlipayConfigService.AlipayConfig cfg, String method,
                                                 Map<String, Object> biz, boolean withNotify) {
        TreeMap<String, String> params = new TreeMap<>();
        params.put("app_id", cfg.appId());
        params.put("method", method);
        params.put("format", "JSON");
        params.put("charset", "utf-8");
        params.put("sign_type", "RSA2");
        params.put("timestamp", LocalDateTime.now().format(TIMESTAMP));
        params.put("version", "1.0");
        if (withNotify) {
            params.put("notify_url", cfg.effectiveNotifyUrl());
        }
        try {
            params.put("biz_content", objectMapper.writeValueAsString(biz));
        } catch (Exception e) {
            throw new AlipayApiException("BODY_INVALID", "支付宝请求参数生成失败");
        }
        PrivateKey privateKey = PayConfigService.parsePrivateKey(cfg.privateKey());
        if (privateKey == null) {
            throw new AlipayApiException("PRIVATE_KEY_INVALID", "支付宝应用私钥不可用");
        }
        params.put("sign", rsaSign(privateKey, joinRaw(params)));
        return params;
    }

    private JsonNode request(AlipayConfigService.AlipayConfig cfg, TreeMap<String, String> params, String responseKey) {
        JsonNode root = post(cfg, params);
        if (root.has("error_response")) {
            JsonNode err = root.path("error_response");
            throw new AlipayApiException(err.path("code").asText("ERROR") + ":" + err.path("sub_code").asText(""),
                    defaultIfBlank(err.path("sub_msg").asText(""), err.path("msg").asText("支付宝接口调用失败")));
        }
        JsonNode node = root.path(responseKey);
        if (node.isMissingNode() || node.isNull()) {
            throw new AlipayApiException("BAD_RESPONSE", "支付宝返回缺少 " + responseKey);
        }
        return node;
    }

    private JsonNode post(AlipayConfigService.AlipayConfig cfg, TreeMap<String, String> params) {
        String body = encodeParams(params);
        HttpRequest request = HttpRequest.newBuilder(URI.create(PROD_GATEWAY))
                .timeout(TIMEOUT)
                .header("Content-Type", "application/x-www-form-urlencoded;charset=utf-8")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        try {
            HttpResponse<String> response = httpClient.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            String text = response.body() == null ? "" : response.body();
            if (response.statusCode() >= 400) {
                throw new AlipayApiException("HTTP_" + response.statusCode(), "支付宝接口 HTTP " + response.statusCode());
            }
            JsonNode root = objectMapper.readTree(text);
            if (root == null) {
                throw new AlipayApiException("BAD_RESPONSE", "支付宝返回为空");
            }
            return root;
        } catch (AlipayApiException e) {
            throw e;
        } catch (Exception e) {
            throw new AlipayApiException("NETWORK_ERROR", "支付宝接口调用失败：" + e.getMessage());
        }
    }

    private void checkNode(JsonNode node, String action) {
        String code = node.path("code").asText("");
        if ("10000".equals(code)) {
            return;
        }
        String subCode = node.path("sub_code").asText("");
        String message = defaultIfBlank(node.path("sub_msg").asText(""),
                node.path("msg").asText(action + "失败"));
        throw new AlipayApiException(subCode.isBlank() ? code : subCode, message);
    }

    private String joinRaw(Map<String, String> params) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> entry : params.entrySet()) {
            if ("sign".equals(entry.getKey())) {
                continue;
            }
            String value = entry.getValue();
            if (value == null || value.isEmpty()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append('&');
            }
            sb.append(entry.getKey()).append('=').append(value);
        }
        return sb.toString();
    }

    private String encodeParams(Map<String, String> params) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> entry : params.entrySet()) {
            String value = entry.getValue();
            if (value == null || value.isEmpty()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append('&');
            }
            sb.append(entry.getKey()).append('=').append(URLEncoder.encode(value, StandardCharsets.UTF_8));
        }
        return sb.toString();
    }

    private String rsaSign(PrivateKey key, String content) {
        try {
            Signature signer = Signature.getInstance("SHA256withRSA");
            signer.initSign(key);
            signer.update(content.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(signer.sign());
        } catch (Exception e) {
            throw new AlipayApiException("SIGN_FAILED", "支付宝请求签名失败");
        }
    }

    private static java.math.BigDecimal parseAmount(String text) {
        try {
            return new java.math.BigDecimal(text == null || text.isBlank() ? "0" : text.trim());
        } catch (Exception e) {
            return java.math.BigDecimal.ZERO;
        }
    }

    private static String defaultIfBlank(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private static String clip(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max);
    }
}
