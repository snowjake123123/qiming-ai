package com.qiming.ai.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 微信支付 APIv3 客户端（规格 1.4 / 1.7）。
 *
 * <p>签名 SHA256withRSA（商户私钥），回调用平台证书 / 公钥验签，
 * 密文 AEAD_AES_256_GCM 解密；时间戳偏差超过 5 分钟直接拒绝。
 * 所有方法都以 {@link PayConfigService.PayConfig} 入参，不在内部读取配置，
 * 便于配置自检时先用「待保存的配置」发一次请求。</p>
 *
 * <p>本地 mock：仅在 {@code pay.mock.enabled} 打开且为本地 profile 时生效，
 * 预下单返回假 prepay_id / code_url，「用户付款」由 mock 接口标记后由主动查单补偿任务拉齐，
 * 走的是与真实回调完全相同的业务入账链路。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WechatPayV3Client {

    private static final String HOST = "https://api.mch.weixin.qq.com";
    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final ObjectMapper objectMapper;
    private final HttpClient httpClient = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();

    /** mock 模式下「家长已在微信完成支付」的标记：outTradeNo → 金额（元） */
    private final Map<String, java.math.BigDecimal> mockPaid = new ConcurrentHashMap<>();
    /** mock 退款结果：outRefundNo → SUCCESS / CLOSED（模拟余额不足等失败） */
    private final Map<String, String> mockRefundResults = new ConcurrentHashMap<>();

    public record PrepayResult(String prepayId, String codeUrl, String h5Url) {
    }

    public record QueryResult(boolean success, String transactionId, java.math.BigDecimal amount,
                              String tradeState, String raw) {
        public static QueryResult notFound() {
            return new QueryResult(false, null, null, "NOTPAY", null);
        }
    }

    public record RefundResult(String refundIdWx, String status) {
    }

    public record RefundQueryResult(String status, String refundIdWx, String successTime) {
    }

    public record NotifyPayload(String plainJson, JsonNode json) {
    }

    public static class PayApiException extends RuntimeException {
        private final String code;

        public PayApiException(String code, String message) {
            super(message);
            this.code = code;
        }

        public String getCode() {
            return code;
        }
    }

    // ==================== 预下单 ====================

    /**
     * 预下单：JSAPI 需要 openid，H5 需要 h5Domain，Native 返回 code_url。
     * mock 模式不发起外网请求。
     */
    public PrepayResult prepay(PayConfigService.PayConfig cfg, String outTradeNo, String description,
                               String channel, String scene, String openid, java.math.BigDecimal amount,
                               String clientIp) {
        if (cfg.mockEnabled()) {
            String prepayId = "mock_prepay_" + outTradeNo;
            String codeUrl = "weixin://wxpay/bizpayurl?pr=" + outTradeNo;
            String h5Url = "https://" + (cfg.h5Domain() == null || cfg.h5Domain().isBlank()
                    ? "pay.mock.local" : cfg.h5Domain()) + "/mock/h5?out_trade_no=" + outTradeNo;
            return new PrepayResult(prepayId, "NATIVE".equals(channel) ? codeUrl : null,
                    "H5".equals(channel) ? h5Url : null);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("appid", cfg.appId());
        body.put("mchid", cfg.mchId());
        body.put("description", description == null || description.isBlank() ? "课程报名" : description);
        body.put("out_trade_no", outTradeNo);
        body.put("notify_url", cfg.notifyUrl());
        body.put("amount", Map.of("total", toFen(amount), "currency", "CNY"));
        if ("JSAPI".equals(channel)) {
            body.put("payer", Map.of("openid", openid));
        }
        if ("H5".equals(channel)) {
            body.put("scene_info", Map.of("payer_client_ip", clientIp == null ? "127.0.0.1" : clientIp,
                    "h5_info", Map.of("type", "Wap", "app_name", cfg.brandName() == null ? "课程报名" : cfg.brandName(),
                            "app_url", "https://" + cfg.h5Domain())));
        }
        String path = switch (channel) {
            case "JSAPI" -> "/v3/pay/transactions/jsapi";
            case "H5" -> "/v3/pay/transactions/h5";
            default -> "/v3/pay/transactions/native";
        };
        JsonNode resp = call(cfg, "POST", path, body);
        String prepayId = resp.path("prepay_id").asText(null);
        String codeUrl = resp.path("code_url").asText(null);
        String h5Url = resp.path("h5_url").asText(null);
        if (prepayId == null && codeUrl == null) {
            throw new PayApiException("PREPAY_FAILED", "微信预下单未返回 prepay_id / code_url");
        }
        return new PrepayResult(prepayId, codeUrl, h5Url);
    }

    /**
     * JSAPI 唤起收银台参数：RSA 签名覆盖 appId\ntimeStamp\nnonceStr\npackage\n
     */
    public Map<String, Object> jsapiParams(PayConfigService.PayConfig cfg, String prepayId) {
        Map<String, Object> map = new LinkedHashMap<>();
        String timestamp = String.valueOf(Instant.now().getEpochSecond());
        String nonce = randomNonce();
        String packageValue = "prepay_id=" + prepayId;
        map.put("appId", cfg.appId());
        map.put("timeStamp", timestamp);
        map.put("nonceStr", nonce);
        map.put("package", packageValue);
        map.put("signType", "RSA");
        if (cfg.mockEnabled()) {
            map.put("paySign", "MOCK_SIGN");
            return map;
        }
        String message = cfg.appId() + "\n" + timestamp + "\n" + nonce + "\n" + packageValue + "\n";
        map.put("paySign", sign(cfg, message));
        return map;
    }

    /**
     * H5 支付跳转地址：微信返回的 h5_url 已带签名，直接给前端跳转
     */
    public String h5Url(PayConfigService.PayConfig cfg, String outTradeNo, String prepayId) {
        if (cfg.mockEnabled()) {
            return "https://" + (cfg.h5Domain() == null || cfg.h5Domain().isBlank() ? "pay.mock.local" : cfg.h5Domain())
                    + "/mock/h5?out_trade_no=" + outTradeNo;
        }
        // 真实 H5 预下单返回 h5_url；这里按微信规范由 prepay 结果回填，未回填时给统一收银台
        return HOST + "/v3/pay/transactions/h5?prepay_id=" + prepayId;
    }

    // ==================== 查单 / 关单 ====================

    public QueryResult queryOrder(PayConfigService.PayConfig cfg, String outTradeNo) {
        if (cfg.mockEnabled()) {
            java.math.BigDecimal paid = mockPaid.get(outTradeNo);
            if (paid == null) {
                return QueryResult.notFound();
            }
            String txn = "MOCKTXN" + outTradeNo;
            return new QueryResult(true, txn, paid, "SUCCESS",
                    "{\"trade_state\":\"SUCCESS\",\"out_trade_no\":\"" + outTradeNo + "\",\"transaction_id\":\""
                            + txn + "\",\"amount\":{\"total\":" + toFen(paid) + "}}");
        }
        String path = "/v3/pay/transactions/out-trade-no/" + outTradeNo + "?mchid=" + cfg.mchId();
        try {
            JsonNode resp = call(cfg, "GET", path, null);
            String state = resp.path("trade_state").asText("");
            java.math.BigDecimal amount = fromFen(resp.path("amount").path("total").asLong(0));
            return new QueryResult("SUCCESS".equals(state), resp.path("transaction_id").asText(null),
                    amount, state, resp.toString());
        } catch (PayApiException e) {
            if ("ORDER_NOT_EXIST".equals(e.getCode()) || "ORDERNOTEXIST".equals(e.getCode())) {
                return QueryResult.notFound();
            }
            throw e;
        }
    }

    public void closeOrder(PayConfigService.PayConfig cfg, String outTradeNo) {
        if (cfg.mockEnabled()) {
            return;
        }
        call(cfg, "POST", "/v3/pay/transactions/out-trade-no/" + outTradeNo + "/close",
                Map.of("mchid", cfg.mchId()));
    }

    // ==================== 退款 ====================

    public RefundResult refund(PayConfigService.PayConfig cfg, String outTradeNo, String outRefundNo,
                               java.math.BigDecimal refundAmount, java.math.BigDecimal totalAmount,
                               String reason, String notifyUrl) {
        if (cfg.mockEnabled()) {
            String mockResult = mockRefundResults.get(outRefundNo);
            if ("FAIL".equals(mockResult) || "CLOSED".equals(mockResult)) {
                throw new PayApiException("NOT_ENOUGH", "基本账户余额不足，请充值后重试");
            }
            mockRefundResults.put(outRefundNo, "PROCESSING");
            return new RefundResult("MOCKREFUND" + outRefundNo, "PROCESSING");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("out_trade_no", outTradeNo);
        body.put("out_refund_no", outRefundNo);
        body.put("reason", reason == null || reason.isBlank() ? "学员退费" : clip(reason, 80));
        body.put("notify_url", notifyUrl);
        body.put("amount", Map.of("refund", toFen(refundAmount), "total", toFen(totalAmount), "currency", "CNY"));
        JsonNode resp = call(cfg, "POST", "/v3/refund/domestic/refunds", body);
        return new RefundResult(resp.path("refund_id").asText(null), resp.path("status").asText("PROCESSING"));
    }

    /**
     * 查询单笔退款状态：SUCCESS / PROCESSING / CLOSED / ABNORMAL。
     * 微信侧不存在该退款单时抛出 code=RESOURCE_NOT_EXISTS 的 PayApiException。
     */
    public RefundQueryResult queryRefund(PayConfigService.PayConfig cfg, String outRefundNo) {
        if (cfg.mockEnabled()) {
            String status = mockRefundResults.get(outRefundNo);
            if (status == null) {
                throw new PayApiException("RESOURCE_NOT_EXISTS", "退款单不存在");
            }
            return new RefundQueryResult("FAIL".equals(status) ? "CLOSED" : status,
                    "MOCKREFUND" + outRefundNo, null);
        }
        JsonNode resp = call(cfg, "GET", "/v3/refund/domestic/refunds/" + outRefundNo, null);
        return new RefundQueryResult(resp.path("status").asText("PROCESSING"),
                resp.path("refund_id").asText(null), resp.path("success_time").asText(null));
    }

    // ==================== 账单 ====================

    /**
     * 申请并下载 T-1 账单（gzip CSV）。返回 CSV 文本；账单未生成时返回 null。
     */
    public String downloadBill(PayConfigService.PayConfig cfg, LocalDate billDate, String billType) {
        if (cfg.mockEnabled()) {
            // mock 账单由 PayReconcileService 基于本地数据生成
            return null;
        }
        String path = "/v3/bill/tradebill?bill_date=" + billDate + "&bill_type="
                + (billType == null ? "ALL" : billType);
        JsonNode meta = call(cfg, "GET", path, null);
        String downloadUrl = meta.path("download_url").asText(null);
        if (downloadUrl == null || downloadUrl.isBlank()) {
            return null;
        }
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(downloadUrl))
                    .timeout(Duration.ofSeconds(30)).GET().build();
            HttpResponse<byte[]> response = httpClient.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() >= 400) {
                throw new PayApiException("BILL_DOWNLOAD_FAILED", "账单下载失败 " + response.statusCode());
            }
            byte[] data = response.body();
            if (data.length > 2 && (data[0] == (byte) 0x1f && data[1] == (byte) 0x8b)) {
                try (java.util.zip.GZIPInputStream gzip = new java.util.zip.GZIPInputStream(
                        new java.io.ByteArrayInputStream(data))) {
                    return new String(gzip.readAllBytes(), StandardCharsets.UTF_8);
                }
            }
            return new String(data, StandardCharsets.UTF_8);
        } catch (PayApiException e) {
            throw e;
        } catch (Exception e) {
            throw new PayApiException("BILL_DOWNLOAD_FAILED", "账单下载失败：" + e.getMessage());
        }
    }

    // ==================== 回调验签 / 解密 ====================

    /**
     * 回调验签 + 解密（规格 1.4.2 第 1–4 步）。签名头缺失 / 时间戳偏差 / 验签失败都抛 401。
     */
    public NotifyPayload verifyAndDecrypt(PayConfigService.PayConfig cfg, String timestamp, String nonce,
                                          String signature, String serial, String body) {
        if (timestamp == null || nonce == null || signature == null || body == null) {
            throw new PayApiException("SIGN_MISSING", "缺少微信支付签名头");
        }
        long now = Instant.now().getEpochSecond();
        long ts;
        try {
            ts = Long.parseLong(timestamp.trim());
        } catch (Exception e) {
            throw new PayApiException("SIGN_INVALID", "时间戳格式不正确");
        }
        if (Math.abs(now - ts) > 300) {
            throw new PayApiException("SIGN_EXPIRED", "回调时间戳偏差超过 5 分钟");
        }
        // 微信支付公钥模式（新商户号默认）：回调头 Wechatpay-Serial 为公钥 ID（PUB_KEY_ID_...）；
        // 平台证书模式（老系统兼容）：头为平台证书序列号，public_key_id 留空
        String configuredKeyId = cfg.publicKeyId() == null ? "" : cfg.publicKeyId().trim();
        String callbackSerial = serial == null ? "" : serial.trim();
        if (!configuredKeyId.isEmpty()) {
            if (!callbackSerial.isEmpty() && !callbackSerial.equals(configuredKeyId)) {
                throw new PayApiException("SIGN_SERIAL_MISMATCH", "回调公钥 ID 与校区配置不一致，已拒绝");
            }
        } else if (callbackSerial.startsWith("PUB_KEY_ID_")) {
            throw new PayApiException("SIGN_KEY_MODE_MISMATCH",
                    "回调为微信支付公钥签名，请在校区配置填写微信支付公钥（pub_key.pem）与公钥 ID");
        }
        PublicKey publicKey = PayConfigService.parsePublicKey(cfg.platformCert());
        if (publicKey == null) {
            throw new PayApiException("PLATFORM_CERT_MISSING", "未配置微信支付公钥（或平台证书），无法验签");
        }
        String message = timestamp + "\n" + nonce + "\n" + body + "\n";
        try {
            Signature verifier = Signature.getInstance("SHA256withRSA");
            verifier.initVerify(publicKey);
            verifier.update(message.getBytes(StandardCharsets.UTF_8));
            if (!verifier.verify(Base64.getDecoder().decode(signature))) {
                throw new PayApiException("SIGN_INVALID", "回调验签失败");
            }
        } catch (PayApiException e) {
            throw e;
        } catch (Exception e) {
            throw new PayApiException("SIGN_INVALID", "回调验签失败");
        }
        JsonNode root;
        try {
            root = objectMapper.readTree(body);
        } catch (Exception e) {
            throw new PayApiException("BODY_INVALID", "回调报文不是合法 JSON");
        }
        JsonNode resource = root.path("resource");
        String plain = decryptResource(cfg, resource.path("ciphertext").asText(null),
                resource.path("nonce").asText(null), resource.path("associated_data").asText(""));
        JsonNode json;
        try {
            json = objectMapper.readTree(plain);
        } catch (Exception e) {
            throw new PayApiException("DECRYPT_FAILED", "回调密文解密后不是合法 JSON");
        }
        return new NotifyPayload(plain, json);
    }

    /**
     * AEAD_AES_256_GCM 解密：nonce 12 字节，associated_data 必须参与，否则解密必然失败
     */
    public String decryptResource(PayConfigService.PayConfig cfg, String ciphertext, String nonce,
                                  String associatedData) {
        if (ciphertext == null || nonce == null) {
            throw new PayApiException("DECRYPT_FAILED", "回调密文缺失");
        }
        try {
            byte[] key = cfg.apiV3Key().getBytes(StandardCharsets.UTF_8);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(128, nonce.getBytes(StandardCharsets.UTF_8)));
            if (associatedData != null && !associatedData.isEmpty()) {
                cipher.updateAAD(associatedData.getBytes(StandardCharsets.UTF_8));
            }
            return new String(cipher.doFinal(Base64.getDecoder().decode(ciphertext)), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new PayApiException("DECRYPT_FAILED", "回调密文解密失败");
        }
    }

    // ==================== 连通性自检 ====================

    /**
     * 用一条不存在的商户单号查单：返回 ORDER_NOT_EXIST 说明签名、证书序列号与网络都正常（W2）
     */
    public PayConfigService.CheckResult selfCheck(PayConfigService.PayConfig cfg, PrivateKey key) {
        String probe = "SELFCHECK" + System.currentTimeMillis();
        try {
            queryOrder(cfg, probe);
            // 理论上不会成功；能查单说明配置可用
            return new PayConfigService.CheckResult(true, "配置连通性检查通过");
        } catch (PayApiException e) {
            if ("ORDER_NOT_EXIST".equals(e.getCode()) || "ORDERNOTEXIST".equals(e.getCode())) {
                return new PayConfigService.CheckResult(true, "配置连通性检查通过（查询返回 ORDER_NOT_EXIST）");
            }
            return new PayConfigService.CheckResult(false, "连通性检查失败：" + e.getMessage());
        }
    }

    /**
     * 刷新微信支付平台证书：下载最新一份并解密成 PEM（运维按钮用）
     */
    public String fetchPlatformCertificate(PayConfigService.PayConfig cfg) {
        if (cfg.mockEnabled()) {
            return null;
        }
        if (cfg.publicKeyId() != null && !cfg.publicKeyId().isBlank()) {
            throw new PayApiException("PUBLIC_KEY_MODE",
                    "当前为微信支付公钥模式，无需下载平台证书；微信支付公钥请在商户平台下载后粘贴");
        }
        JsonNode resp = call(cfg, "GET", "/v3/certificates", null);
        JsonNode data = resp.path("data");
        if (!data.isArray() || data.isEmpty()) {
            throw new PayApiException("CERT_EMPTY", "微信支付未返回平台证书");
        }
        JsonNode latest = null;
        for (JsonNode item : data) {
            if (latest == null || item.path("effective_time").asText("")
                    .compareTo(latest.path("effective_time").asText("")) > 0) {
                latest = item;
            }
        }
        JsonNode encrypt = latest.path("encrypt_certificate");
        String plain = decryptResource(cfg, encrypt.path("ciphertext").asText(null),
                encrypt.path("nonce").asText(null), encrypt.path("associated_data").asText(""));
        try {
            JsonNode node = objectMapper.readTree(plain);
            String pem = node.path("certificate").asText(null);
            if (pem == null || pem.isBlank()) {
                throw new PayApiException("CERT_EMPTY", "平台证书内容为空");
            }
            return pem;
        } catch (PayApiException e) {
            throw e;
        } catch (Exception e) {
            throw new PayApiException("CERT_INVALID", "平台证书解析失败");
        }
    }

    // ==================== mock 控制（仅本地） ====================

    public void markMockPaid(String outTradeNo, java.math.BigDecimal amount) {
        mockPaid.put(outTradeNo, amount);
    }

    public void mockRefundResult(String outRefundNo, String result) {
        mockRefundResults.put(outRefundNo, result);
    }

    public boolean isMockPaid(String outTradeNo) {
        return mockPaid.containsKey(outTradeNo);
    }

    // ==================== HTTP / 签名 ====================

    private JsonNode call(PayConfigService.PayConfig cfg, String method, String path, Object body) {
        PrivateKey privateKey = PayConfigService.parsePrivateKey(cfg.privateKey());
        if (privateKey == null) {
            throw new PayApiException("PRIVATE_KEY_INVALID", "商户 API 私钥不可用");
        }
        String json = "";
        try {
            json = body == null ? "" : objectMapper.writeValueAsString(body);
        } catch (Exception e) {
            throw new PayApiException("BODY_INVALID", "请求体序列化失败");
        }
        long timestamp = Instant.now().getEpochSecond();
        String nonce = randomNonce();
        String message = method + "\n" + path + "\n" + timestamp + "\n" + nonce + "\n" + json + "\n";
        String signature = rsaSign(privateKey, message);
        String authorization = "WECHATPAY2-SHA256-RSA2048 mchid=\"" + cfg.mchId()
                + "\",nonce_str=\"" + nonce + "\",signature=\"" + signature
                + "\",timestamp=\"" + timestamp + "\",serial_no=\"" + cfg.serialNo() + "\"";
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(HOST + path))
                .timeout(TIMEOUT)
                .header("Authorization", authorization)
                .header("Accept", "application/json")
                .header("Content-Type", "application/json");
        if ("GET".equals(method)) {
            builder.GET();
        } else {
            builder.method(method, HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8));
        }
        try {
            HttpResponse<String> response = httpClient.send(builder.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            String text = response.body() == null ? "" : response.body();
            if (response.statusCode() >= 400) {
                JsonNode error = safeJson(text);
                String code = error.path("code").asText("HTTP_" + response.statusCode());
                String msg = error.path("message").asText("微信支付接口调用失败");
                throw new PayApiException(code, msg);
            }
            return safeJson(text);
        } catch (PayApiException e) {
            throw e;
        } catch (Exception e) {
            throw new PayApiException("NETWORK_ERROR", "微信支付接口调用失败：" + e.getMessage());
        }
    }

    private JsonNode safeJson(String text) {
        try {
            return text == null || text.isBlank() ? objectMapper.createObjectNode() : objectMapper.readTree(text);
        } catch (Exception e) {
            return objectMapper.createObjectNode();
        }
    }

    private String sign(PayConfigService.PayConfig cfg, String message) {
        PrivateKey key = PayConfigService.parsePrivateKey(cfg.privateKey());
        if (key == null) {
            throw new PayApiException("PRIVATE_KEY_INVALID", "商户 API 私钥不可用");
        }
        return rsaSign(key, message);
    }

    private String rsaSign(PrivateKey key, String message) {
        try {
            Signature signer = Signature.getInstance("SHA256withRSA");
            signer.initSign(key);
            signer.update(message.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(signer.sign());
        } catch (Exception e) {
            throw new PayApiException("SIGN_FAILED", "请求签名失败");
        }
    }

    private String randomNonce() {
        byte[] bytes = new byte[16];
        RANDOM.nextBytes(bytes);
        return new String(Base64.getEncoder().encode(bytes), StandardCharsets.UTF_8)
                .replaceAll("[^A-Za-z0-9]", "").substring(0, 16);
    }

    private static long toFen(java.math.BigDecimal amount) {
        return amount == null ? 0 : amount.movePointRight(2).setScale(0, java.math.RoundingMode.HALF_UP).longValue();
    }

    private static java.math.BigDecimal fromFen(long fen) {
        return java.math.BigDecimal.valueOf(fen).movePointLeft(2);
    }

    private static String clip(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max);
    }
}
