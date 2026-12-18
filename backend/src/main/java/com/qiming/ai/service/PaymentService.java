package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.LoginUser;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.EduOrder;
import com.qiming.ai.entity.EduPayment;
import com.qiming.ai.entity.Org;
import com.qiming.ai.entity.Student;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.EduOrderMapper;
import com.qiming.ai.mapper.EduPaymentMapper;
import com.qiming.ai.mapper.OrgMapper;
import com.qiming.ai.mapper.StudentMapper;
import com.qiming.ai.mapper.SysUserMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.TreeMap;

/**
 * P0-4 家长端在线支付。
 * <p>
 * 设计原则：支付渠道凭证（微信商户号 / 支付宝应用私钥）由机构在 org_setting.payment_config 里配置，
 * 没有配置时下单接口直接抛中文提示「未配置」，绝不假装支付成功；
 * 无凭证环境下家长只能走「线下收款」，演示与验收走 mockEnabled 打开的「模拟支付」。
 * <p>
 * 回调是公开接口，必须先验签（微信 MD5、支付宝 RSA2）再入账；入账按 out_trade_no 幂等，
 * 同一笔支付单只会把订单收款与课时发放处理一次。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PaymentService {

    /** 支付配置：org_setting 的 key，值为 JSON */
    public static final String KEY_PAYMENT_CONFIG = "payment_config";

    public static final String CHANNEL_WECHAT = "WECHAT";
    public static final String CHANNEL_ALIPAY = "ALIPAY";
    public static final String CHANNEL_OFFLINE = "OFFLINE";

    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_PAID = "PAID";
    public static final String STATUS_FAILED = "FAILED";
    /** 渠道已收款但与订单应收不一致等异常，需人工对账；不能当普通待支付单重复入账 */
    public static final String STATUS_EXCEPTION = "EXCEPTION";
    public static final String STATUS_REFUNDED = "REFUNDED";

    public static final String PAY_NATIVE = "NATIVE";
    public static final String PAY_H5 = "H5";
    public static final String PAY_OFFLINE = "OFFLINE";
    public static final String PAY_MOCK = "MOCK";

    private static final String WECHAT_UNIFIED_ORDER = "https://api.mch.weixin.qq.com/pay/unifiedorder";
    private static final String ALIPAY_GATEWAY = "https://openapi.alipay.com/gateway.do";
    /** 待支付单复用窗口；超过后旧单关闭并重新下单，避免一直拿着过期二维码 */
    private static final int PENDING_REUSE_MINUTES = 30;

    private final EduPaymentMapper paymentMapper;
    private final EduOrderMapper orderMapper;
    private final StudentMapper studentMapper;
    private final OrgMapper orgMapper;
    private final SysUserMapper userMapper;
    private final SettingService settingService;
    private final EnrollmentService enrollmentService;
    private final ShopSeatService shopSeatService;
    private final ScopeService scopeService;
    private final QrCodeService qrCodeService;
    private final ObjectMapper objectMapper;
    private final MonthCloseService monthCloseService;
    private final TodoService todoService;

    /** 微信支付配置：appId + 商户号 + API 密钥（v2）齐全才算可用 */
    public record WechatConfig(boolean enabled, String appId, String mchId, String apiKey, String notifyUrl) {
        public boolean ready() {
            return enabled && notBlank(appId) && notBlank(mchId) && notBlank(apiKey);
        }
    }

    /** 支付宝配置：应用 ID + 应用私钥齐全才可下单，回调验签还需要支付宝公钥 */
    public record AlipayConfig(boolean enabled, String appId, String privateKey, String publicKey, String notifyUrl) {
        public boolean ready() {
            return enabled && notBlank(appId) && notBlank(privateKey);
        }
    }

    public record PaymentConfig(WechatConfig wechat, AlipayConfig alipay, boolean mockEnabled) {
    }

    /** 下单结果：线上渠道给二维码或跳转地址，线下与模拟支付给操作指引 */
    public record PayResult(String outTradeNo, String channel, String payType, String qrCode, String h5Url,
                            String qrImage, BigDecimal amount, String status, String tip) {
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    // ==================== 支付配置 ====================

    /**
     * 读取机构支付配置；没配过或 JSON 损坏时返回「全部关闭」，保证默认行为是安全的
     */
    public PaymentConfig config(Long orgId) {
        String raw = settingService.get(orgId, KEY_PAYMENT_CONFIG);
        if (raw == null || raw.isBlank()) {
            return new PaymentConfig(new WechatConfig(false, null, null, null, null),
                    new AlipayConfig(false, null, null, null, null), false);
        }
        try {
            JsonNode root = objectMapper.readTree(raw);
            JsonNode wechat = root.path("wechat");
            JsonNode alipay = root.path("alipay");
            return new PaymentConfig(
                    new WechatConfig(wechat.path("enabled").asBoolean(false), text(wechat, "appId"),
                            text(wechat, "mchId"), text(wechat, "apiKey"), text(wechat, "notifyUrl")),
                    new AlipayConfig(alipay.path("enabled").asBoolean(false), text(alipay, "appId"),
                            text(alipay, "privateKey"), text(alipay, "publicKey"), text(alipay, "notifyUrl")),
                    root.path("mockEnabled").asBoolean(false));
        } catch (Exception e) {
            log.warn("payment config parse failed: {}", e.getMessage());
            return new PaymentConfig(new WechatConfig(false, null, null, null, null),
                    new AlipayConfig(false, null, null, null, null), false);
        }
    }

    /**
     * 配置视图：密钥只回显是否已填，不回传明文，避免泄漏给前端
     */
    public Map<String, Object> configView(Long orgId) {
        PaymentConfig cfg = config(orgId);
        Map<String, Object> wechat = new LinkedHashMap<>();
        wechat.put("enabled", cfg.wechat().enabled());
        wechat.put("ready", cfg.wechat().ready());
        wechat.put("appId", cfg.wechat().appId());
        wechat.put("mchId", cfg.wechat().mchId());
        wechat.put("apiKeyFilled", notBlank(cfg.wechat().apiKey()));
        wechat.put("notifyUrl", cfg.wechat().notifyUrl());
        Map<String, Object> alipay = new LinkedHashMap<>();
        alipay.put("enabled", cfg.alipay().enabled());
        alipay.put("ready", cfg.alipay().ready());
        alipay.put("appId", cfg.alipay().appId());
        alipay.put("privateKeyFilled", notBlank(cfg.alipay().privateKey()));
        alipay.put("publicKeyFilled", notBlank(cfg.alipay().publicKey()));
        alipay.put("notifyUrl", cfg.alipay().notifyUrl());
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("wechat", wechat);
        view.put("alipay", alipay);
        view.put("mockEnabled", cfg.mockEnabled());
        view.put("mockTip", cfg.mockEnabled()
                ? "模拟支付已开启：仅用于演示与验收，不会产生真实资金流水"
                : "模拟支付未开启（需在支付配置里打开 mockEnabled）");
        return view;
    }

    /**
     * 保存支付配置：
     * AppID / 商户号 / 回调地址等文本字段留空即清除（未提交才保持旧值）；
     * 密钥留空表示「保持原值不动」，需要清空时传 clearApiKey / clearPrivateKey / clearPublicKey。
     */
    public Map<String, Object> saveConfig(Long orgId, Map<String, Object> body) {
        PaymentConfig old = config(orgId);
        Map<String, Object> wechat = mapOf(body.get("wechat"));
        Map<String, Object> alipay = mapOf(body.get("alipay"));
        Map<String, Object> root = new LinkedHashMap<>();
        Map<String, Object> wechatNode = new LinkedHashMap<>();
        wechatNode.put("enabled", boolValue(wechat.get("enabled")));
        // AppID / 商户号 / 回调地址属于「允许清除」字段：提交空串即真正清空，未提交才保持旧值。
        // 避免用户清空商户号保存后，旧值又被悄悄写回。
        wechatNode.put("appId", plainField(wechat, "appId", old.wechat().appId()));
        wechatNode.put("mchId", plainField(wechat, "mchId", old.wechat().mchId()));
        wechatNode.put("apiKey", boolValue(wechat.get("clearApiKey")) ? "" : str(wechat.get("apiKey"), old.wechat().apiKey()));
        wechatNode.put("notifyUrl", plainField(wechat, "notifyUrl", old.wechat().notifyUrl()));
        Map<String, Object> alipayNode = new LinkedHashMap<>();
        alipayNode.put("enabled", boolValue(alipay.get("enabled")));
        alipayNode.put("appId", plainField(alipay, "appId", old.alipay().appId()));
        alipayNode.put("privateKey", boolValue(alipay.get("clearPrivateKey"))
                ? "" : str(alipay.get("privateKey"), old.alipay().privateKey()));
        alipayNode.put("publicKey", boolValue(alipay.get("clearPublicKey"))
                ? "" : str(alipay.get("publicKey"), old.alipay().publicKey()));
        alipayNode.put("notifyUrl", plainField(alipay, "notifyUrl", old.alipay().notifyUrl()));
        root.put("wechat", wechatNode);
        root.put("alipay", alipayNode);
        root.put("mockEnabled", body.containsKey("mockEnabled")
                ? boolValue(body.get("mockEnabled")) : old.mockEnabled());
        try {
            settingService.saveValue(orgId, KEY_PAYMENT_CONFIG, objectMapper.writeValueAsString(root));
        } catch (Exception e) {
            throw new BizException(500, "支付配置保存失败");
        }
        return configView(orgId);
    }

    /**
     * 前端可选支付方式：只下发「能不能用」，不含任何密钥
     */
    public Map<String, Object> channels(Long orgId) {
        PaymentConfig cfg = config(orgId);
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("wechat", cfg.wechat().ready());
        view.put("alipay", cfg.alipay().ready());
        view.put("offline", true);
        view.put("mockEnabled", cfg.mockEnabled());
        view.put("hint", cfg.wechat().ready() || cfg.alipay().ready()
                ? "在线支付由第三方渠道收款，到账后系统自动发放课时"
                : "微信 / 支付宝支付尚未配置商户凭证，请选择线下收款或联系校区前台缴费");
        return view;
    }

    // ==================== 下单 ====================

    /**
     * 发起支付：返回二维码 / 跳转地址 / 线下指引。价格一律以订单欠费为准，前端传的金额不参与计算。
     */
    @Transactional
    public PayResult create(Long orderId, String channel, String clientType) {
        String payChannel = normalizeChannel(channel);
        // 锁订单行：同订单并发下单串行执行，后一个请求能看到前一个请求刚建的待支付单
        EduOrder order = requireOrderForUpdate(orderId);
        if (!CHANNEL_OFFLINE.equals(payChannel)) {
            if (STATUS_REFUNDED.equals(order.getStatus()) || "CANCELLED".equals(order.getStatus())) {
                throw new BizException("该订单已退费或已取消，不能再支付");
            }
        }
        // 锁定月禁止再发起收款（线上 / 线下同一口径）
        monthCloseService.assertCollectable(order);
        BigDecimal unpaid = unpaidOf(order);
        if (unpaid.compareTo(BigDecimal.ZERO) <= 0) {
            throw new BizException("该订单已收清，无需再支付");
        }
        Long orgId = UserContext.orgId();
        boolean mobile = "H5".equalsIgnoreCase(clientType);
        String requestedPayType = CHANNEL_OFFLINE.equals(payChannel) ? PAY_OFFLINE
                : mobile ? PAY_H5 : PAY_NATIVE;
        LocalDateTime reuseAfter = LocalDateTime.now().minusMinutes(PENDING_REUSE_MINUTES);
        EduPayment pending = paymentMapper.selectOne(new LambdaQueryWrapper<EduPayment>()
                .eq(EduPayment::getOrgId, orgId)
                .eq(EduPayment::getOrderId, order.getId())
                .eq(EduPayment::getChannel, payChannel)
                .eq(EduPayment::getPayType, requestedPayType)
                .eq(EduPayment::getStatus, STATUS_PENDING)
                .eq(EduPayment::getAmount, unpaid)
                .ge(EduPayment::getCreatedAt, reuseAfter)
                .orderByDesc(EduPayment::getId)
                .last("limit 1"));
        if (pending != null) {
            return reusedPayResult(pending);
        }

        PaymentConfig cfg = config(orgId);
        String outTradeNo = nextOutTradeNo();
        String payType;
        String qrCode = null;
        String h5Url = null;
        String tip;
        if (CHANNEL_OFFLINE.equals(payChannel)) {
            payType = PAY_OFFLINE;
            tip = "已登记线下缴费意向，请到校区前台缴费；老师收款登记后系统自动发放课时";
        } else if (CHANNEL_WECHAT.equals(payChannel)) {
            if (!cfg.wechat().ready()) {
                // 没有商户凭证：明确告知未配置，并给出可用的替代路径
                throw new BizException("微信支付尚未配置商户号与 API 密钥，暂时无法在线支付，请选择线下收款或联系校区");
            }
            payType = mobile ? PAY_H5 : PAY_NATIVE;
            Map<String, String> created = wechatUnifiedOrder(cfg.wechat(), outTradeNo, unpaid, payType);
            qrCode = created.get("qrCode");
            h5Url = created.get("h5Url");
            tip = mobile ? "请点击跳转按钮完成微信支付" : "请用微信扫一扫完成支付，支付完成后页面会自动刷新";
        } else {
            if (!cfg.alipay().ready()) {
                throw new BizException("支付宝支付尚未配置应用 ID 与应用私钥，暂时无法在线支付，请选择线下收款或联系校区");
            }
            payType = mobile ? PAY_H5 : PAY_NATIVE;
            Map<String, String> created = alipayCreate(cfg.alipay(), outTradeNo, unpaid, payType);
            qrCode = created.get("qrCode");
            h5Url = created.get("h5Url");
            tip = mobile ? "请点击跳转按钮完成支付宝支付" : "请用支付宝扫一扫完成支付，支付完成后页面会自动刷新";
        }

        EduPayment payment = new EduPayment();
        payment.setOrgId(orgId);
        payment.setOrderId(order.getId());
        payment.setStudentId(order.getStudentId());
        payment.setChannel(payChannel);
        payment.setAmount(unpaid);
        payment.setStatus(STATUS_PENDING);
        payment.setOutTradeNo(outTradeNo);
        payment.setPayType(payType);
        payment.setPrepayInfo(prepayInfo(qrCode, h5Url, tip));
        payment.setCreatedAt(LocalDateTime.now());
        payment.setUpdatedAt(LocalDateTime.now());
        paymentMapper.insert(payment);

        return new PayResult(outTradeNo, payChannel, payType, qrCode, h5Url,
                qrImage(payType, qrCode), unpaid, STATUS_PENDING, tip);
    }

    /** 复用待支付单时还原首次下单的二维码 / 跳转地址，不重复向渠道下单 */
    private PayResult reusedPayResult(EduPayment payment) {
        String qrCode = null;
        String h5Url = null;
        String tip = "请继续完成支付；如二维码已过期，请稍后重新发起";
        String raw = payment.getPrepayInfo();
        if (raw != null && !raw.isBlank()) {
            try {
                JsonNode info = objectMapper.readTree(raw);
                qrCode = text(info, "qrCode");
                h5Url = text(info, "h5Url");
                tip = defaultIfBlank(text(info, "tip"), tip);
            } catch (Exception ignored) {
                // 预支付信息不是 JSON 时仍可复用支付单号，提示用户重新发起
            }
        }
        return new PayResult(payment.getOutTradeNo(), payment.getChannel(), payment.getPayType(),
                qrCode, h5Url, qrImage(payment.getPayType(), qrCode),
                EnrollmentService.nz(payment.getAmount()), STATUS_PENDING, tip);
    }

    /**
     * 前端要的是能直接渲染的图片：扫码支付由后端把 code_url 转成 PNG 的 data URL
     */
    private String qrImage(String payType, String qrCode) {
        if (!PAY_NATIVE.equals(payType) || qrCode == null || qrCode.isBlank()) {
            return null;
        }
        try {
            byte[] png = qrCodeService.png(qrCode, 360);
            return "data:image/png;base64," + Base64.getEncoder().encodeToString(png);
        } catch (Exception e) {
            log.warn("payment qr image failed: {}", e.getMessage());
            return null;
        }
    }

    private String prepayInfo(String qrCode, String h5Url, String tip) {
        Map<String, String> info = new LinkedHashMap<>();
        if (qrCode != null) {
            info.put("qrCode", qrCode);
        }
        if (h5Url != null) {
            info.put("h5Url", h5Url);
        }
        info.put("tip", tip);
        try {
            return objectMapper.writeValueAsString(info);
        } catch (Exception e) {
            return tip;
        }
    }

    // ==================== 微信下单 ====================

    /**
     * 微信 v2 统一下单：NATIVE 扫码拿 code_url，MWEB（手机）拿 mweb_url。
     * 参数按 key 升序拼串后追加 API 密钥做 MD5 签名，凭证缺失时不会走到这里。
     */
    private Map<String, String> wechatUnifiedOrder(WechatConfig cfg, String outTradeNo,
                                                   BigDecimal amount, String payType) {
        boolean mobile = PAY_H5.equals(payType);
        TreeMap<String, String> params = new TreeMap<>();
        params.put("appid", cfg.appId());
        params.put("mch_id", cfg.mchId());
        params.put("nonce_str", nonce());
        params.put("body", clip(orgName(UserContext.orgId()) + "-课程费用", 120));
        params.put("out_trade_no", outTradeNo);
        // 微信金额单位为分
        params.put("total_fee", String.valueOf(amount.multiply(BigDecimal.valueOf(100))
                .setScale(0, RoundingMode.HALF_UP).intValue()));
        params.put("spbill_create_ip", "127.0.0.1");
        params.put("notify_url", notBlank(cfg.notifyUrl()) ? cfg.notifyUrl() : defaultNotifyUrl("WECHAT"));
        params.put("trade_type", mobile ? "MWEB" : "NATIVE");
        if (mobile) {
            params.put("scene_info", "{\"h5_info\":{\"type\":\"Wap\",\"wap_url\":\"https://qiming.ai\",\"wap_name\":\"启明AI\"}}");
        }
        params.put("sign", wechatSign(params, cfg.apiKey()));

        StringBuilder xml = new StringBuilder("<xml>");
        params.forEach((k, v) -> xml.append('<').append(k).append('>')
                .append("<![CDATA[").append(v).append("]]>")
                .append("</").append(k).append('>'));
        xml.append("</xml>");
        String resp = httpPostXml(WECHAT_UNIFIED_ORDER, xml.toString());

        String returnCode = tag(resp, "return_code");
        if (!"SUCCESS".equals(returnCode)) {
            throw new BizException("微信下单失败：" + defaultIfBlank(tag(resp, "return_msg"), "请检查商户号与 API 密钥配置"));
        }
        String resultCode = tag(resp, "result_code");
        if (!"SUCCESS".equals(resultCode)) {
            throw new BizException("微信下单失败：" + defaultIfBlank(tag(resp, "err_code_des"), tag(resp, "err_code")));
        }
        Map<String, String> created = new LinkedHashMap<>();
        if (mobile) {
            created.put("h5Url", tag(resp, "mweb_url"));
        } else {
            created.put("qrCode", tag(resp, "code_url"));
        }
        return created;
    }

    /**
     * 微信回调验签：除 sign 外的参数按 key 升序拼串 + &key=API密钥 做 MD5 大写比较
     */
    private boolean wechatVerify(WechatConfig cfg, Map<String, String> params) {
        String sign = params.get("sign");
        if (!notBlank(sign)) {
            return false;
        }
        TreeMap<String, String> sorted = new TreeMap<>(params);
        sorted.remove("sign");
        return sign.equalsIgnoreCase(wechatSign(sorted, cfg.apiKey()));
    }

    private String wechatSign(TreeMap<String, String> params, String apiKey) {
        StringBuilder content = new StringBuilder();
        params.forEach((k, v) -> {
            if (v != null && !v.isBlank() && !"sign".equals(k)) {
                content.append(k).append('=').append(v).append('&');
            }
        });
        content.append("key=").append(apiKey);
        return md5Upper(content.toString());
    }

    // ==================== 支付宝下单 ====================

    /**
     * 支付宝：PC 用 alipay.trade.precreate 拿二维码，手机用 alipay.trade.wap.pay 拿可跳转的网关地址。
     * 请求参数用应用私钥做 RSA2 签名，凭证缺失时不会走到这里。
     */
    private Map<String, String> alipayCreate(AlipayConfig cfg, String outTradeNo,
                                             BigDecimal amount, String payType) {
        boolean mobile = PAY_H5.equals(payType);
        TreeMap<String, String> biz = new TreeMap<>();
        biz.put("out_trade_no", outTradeNo);
        biz.put("total_amount", amount.setScale(2, RoundingMode.HALF_UP).toPlainString());
        biz.put("subject", clip(orgName(UserContext.orgId()) + "-课程费用", 120));
        biz.put("product_code", mobile ? "QUICK_WAP_WAY" : "FACE_TO_FACE_PAYMENT");
        String bizContent;
        try {
            bizContent = objectMapper.writeValueAsString(biz);
        } catch (Exception e) {
            throw new BizException(500, "支付宝下单参数生成失败");
        }
        TreeMap<String, String> params = new TreeMap<>();
        params.put("app_id", cfg.appId());
        params.put("method", mobile ? "alipay.trade.wap.pay" : "alipay.trade.precreate");
        params.put("format", "JSON");
        params.put("charset", "utf-8");
        params.put("sign_type", "RSA2");
        params.put("timestamp", LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
        params.put("version", "1.0");
        params.put("notify_url", notBlank(cfg.notifyUrl()) ? cfg.notifyUrl() : defaultNotifyUrl("ALIPAY"));
        params.put("biz_content", bizContent);
        // 签名用「不做 URL 编码」的原始值拼串，请求体/跳转地址才做编码，两者不能混用
        params.put("sign", rsa2Sign(joinRaw(params), cfg.privateKey()));

        String content = joinEncoded(params);
        if (mobile) {
            Map<String, String> created = new LinkedHashMap<>();
            created.put("h5Url", ALIPAY_GATEWAY + "?" + content);
            return created;
        }
        String resp = httpPostForm(ALIPAY_GATEWAY, content);
        try {
            JsonNode root = objectMapper.readTree(resp);
            JsonNode node = root.path("alipay_trade_precreate_response");
            if (!"10000".equals(node.path("code").asText())) {
                throw new BizException("支付宝下单失败：" + defaultIfBlank(node.path("sub_msg").asText(),
                        node.path("msg").asText("请检查应用 ID 与私钥配置")));
            }
            Map<String, String> created = new LinkedHashMap<>();
            created.put("qrCode", node.path("qr_code").asText());
            return created;
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(502, "支付宝下单返回异常，请稍后重试");
        }
    }

    /**
     * 支付宝回调验签：剔除 sign / sign_type 后按 key 升序拼串，用支付宝公钥做 RSA2 验签
     */
    private boolean alipayVerify(AlipayConfig cfg, Map<String, String> params) {
        if (!notBlank(cfg.publicKey())) {
            // 没有公钥就无从验签，一律拒绝，避免伪造回调把订单刷成已支付
            throw new BizException("支付宝支付尚未配置支付宝公钥，无法校验回调");
        }
        String sign = params.get("sign");
        if (!notBlank(sign)) {
            return false;
        }
        TreeMap<String, String> sorted = new TreeMap<>(params);
        sorted.remove("sign");
        sorted.remove("sign_type");
        try {
            Signature verifier = Signature.getInstance("SHA256WithRSA");
            verifier.initVerify(publicKey(cfg.publicKey()));
            verifier.update(joinRaw(sorted).getBytes(StandardCharsets.UTF_8));
            return verifier.verify(Base64.getDecoder().decode(sign));
        } catch (Exception e) {
            log.warn("alipay verify failed: {}", e.getMessage());
            return false;
        }
    }

    private String rsa2Sign(String content, String privateKey) {
        try {
            Signature signer = Signature.getInstance("SHA256WithRSA");
            signer.initSign(privateKey(privateKey));
            signer.update(content.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(signer.sign());
        } catch (Exception e) {
            throw new BizException("支付宝应用私钥不可用，请检查支付配置中的私钥格式");
        }
    }

    private PrivateKey privateKey(String raw) throws Exception {
        byte[] decoded = Base64.getMimeDecoder().decode(normalizeKey(raw, "PRIVATE KEY"));
        return KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(decoded));
    }

    private PublicKey publicKey(String raw) throws Exception {
        byte[] decoded = Base64.getMimeDecoder().decode(normalizeKey(raw, "PUBLIC KEY"));
        return KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(decoded));
    }

    /**
     * 配置里粘贴的密钥常常带着 PEM 头尾与换行，这里统一去掉再解码
     */
    private String normalizeKey(String raw, String type) {
        String text = raw == null ? "" : raw.trim();
        text = text.replace("-----BEGIN " + type + "-----", "")
                .replace("-----END " + type + "-----", "")
                .replace("-----BEGIN RSA " + type + "-----", "")
                .replace("-----END RSA " + type + "-----", "");
        return text.replaceAll("\\s", "");
    }

    // ==================== 回调入账 ====================

    /**
     * 支付回调：先验签，再按 out_trade_no 幂等入账。任何一步不通过都不改数据。
     */
    @Transactional
    public String notify(String channel, Map<String, String> params) {
        String payChannel = normalizeChannel(channel);
        if (CHANNEL_OFFLINE.equals(payChannel)) {
            throw new BizException("线下收款由校区前台登记，不支持回调");
        }
        String outTradeNo = params.get("out_trade_no");
        if (!notBlank(outTradeNo)) {
            throw new BizException("回调参数缺少 out_trade_no");
        }
        EduPayment payment = paymentMapper.selectOne(new LambdaQueryWrapper<EduPayment>()
                .eq(EduPayment::getOutTradeNo, outTradeNo.trim()).last("limit 1"));
        if (payment == null) {
            throw new BizException("支付单不存在：" + outTradeNo);
        }
        PaymentConfig cfg = config(payment.getOrgId());
        boolean verified;
        if (CHANNEL_WECHAT.equals(payChannel)) {
            if (!cfg.wechat().ready()) {
                throw new BizException("微信支付尚未配置，无法校验回调");
            }
            verified = wechatVerify(cfg.wechat(), params);
        } else {
            if (!cfg.alipay().ready()) {
                throw new BizException("支付宝支付尚未配置，无法校验回调");
            }
            verified = alipayVerify(cfg.alipay(), params);
        }
        if (!verified) {
            throw new BizException("支付回调验签失败，已拒绝本次通知");
        }
        String tradeNo = CHANNEL_WECHAT.equals(payChannel) ? params.get("transaction_id") : params.get("trade_no");
        // 微信回调没有登录态，这里临时兜一个系统上下文，供订单收款与课时发放取数
        boolean systemContext = !hasContext();
        if (systemContext) {
            UserContext.set(new LoginUser(operatorOf(payment), payment.getOrgId(), "支付回调", "SYSTEM"));
        }
        try {
            settle(payment, tradeNo);
        } finally {
            if (systemContext) {
                UserContext.clear();
            }
        }
        return CHANNEL_WECHAT.equals(payChannel)
                ? "<xml><return_code><![CDATA[SUCCESS]]></return_code><return_msg><![CDATA[OK]]></return_msg></xml>"
                : "success";
    }

    /**
     * 模拟支付：只在机构打开 mockEnabled 时可用，用于演示与验收，不产生真实资金流水
     */
    @Transactional
    public Map<String, Object> mockPay(Long orderId, String outTradeNo) {
        PaymentConfig cfg = config(UserContext.orgId());
        if (!cfg.mockEnabled()) {
            throw new BizException("模拟支付未开启，请在支付配置中打开 mockEnabled 后再试");
        }
        EduPayment payment;
        if (notBlank(outTradeNo)) {
            payment = paymentMapper.selectOne(new LambdaQueryWrapper<EduPayment>()
                    .eq(EduPayment::getOrgId, UserContext.orgId())
                    .eq(EduPayment::getOutTradeNo, outTradeNo.trim()).last("limit 1"));
            if (payment == null) {
                throw new BizException("支付单不存在");
            }
            requireOrderAccess(payment.getStudentId());
        } else {
            EduOrder order = requireOrderForUpdate(orderId);
            BigDecimal unpaid = unpaidOf(order);
            if (unpaid.compareTo(BigDecimal.ZERO) <= 0) {
                throw new BizException("该订单已收清，无需再支付");
            }
            payment = new EduPayment();
            payment.setOrgId(UserContext.orgId());
            payment.setOrderId(order.getId());
            payment.setStudentId(order.getStudentId());
            payment.setChannel(CHANNEL_WECHAT);
            payment.setAmount(unpaid);
            payment.setStatus(STATUS_PENDING);
            payment.setOutTradeNo(nextOutTradeNo());
            payment.setPayType(PAY_MOCK);
            payment.setRemark("模拟支付（演示）");
            payment.setPrepayInfo("{\"tip\":\"模拟支付：不产生真实资金流水\"}");
            payment.setCreatedAt(LocalDateTime.now());
            payment.setUpdatedAt(LocalDateTime.now());
            paymentMapper.insert(payment);
        }
        if (!STATUS_PENDING.equals(payment.getStatus())) {
            // 已经处理过的支付单直接返回当前状态，重复点击不会重复发课时
            return view(payment);
        }
        settle(payment, "MOCK" + payment.getOutTradeNo());
        return view(paymentMapper.selectById(payment.getId()));
    }

    /**
     * 入账：支付单 PENDING → PAID（条件更新保证只成功一次），再回写订单收款与课时
     */
    private void settle(EduPayment payment, String tradeNo) {
        LocalDateTime now = LocalDateTime.now();
        // 与下单共用「先锁订单」的顺序，避免同一订单多笔回调并发累加；锁后重读支付单保证幂等
        EduOrder order = lockOrder(payment.getOrderId(), payment.getOrgId());
        if (order == null) {
            throw new BizException("支付单关联订单不存在：" + payment.getOrderId());
        }
        EduPayment current = paymentMapper.selectById(payment.getId());
        if (current == null || !STATUS_PENDING.equals(current.getStatus())) {
            log.info("payment already settled: {}", payment.getOutTradeNo());
            return;
        }
        BigDecimal net = EnrollmentService.nz(order.getAmount())
                .subtract(EnrollmentService.nz(order.getDiscount())).max(BigDecimal.ZERO);
        BigDecimal alreadyPaid = EnrollmentService.nz(order.getPaid());
        BigDecimal remaining = net.subtract(alreadyPaid).max(BigDecimal.ZERO);
        BigDecimal incoming = EnrollmentService.nz(current.getAmount());
        // 锁定月：钱已经到渠道，但不能计入锁定月实收，记录异常 + 待办，等财务退款或调整期入账
        String orderMonth = MonthCloseService.monthOf(order.getCreatedAt());
        if (monthCloseService.isLocked(order.getOrgId(), orderMonth)) {
            String message = "锁定月收到支付：订单归属月 " + orderMonth + " 已锁定，本次 "
                    + incoming.toPlainString() + " 元未计入实收，请人工对账（原路退款或调整期入账）";
            log.error("payment on locked month outTradeNo={} order={} org={} month={} incoming={}",
                    current.getOutTradeNo(), order.getId(), order.getOrgId(), orderMonth, incoming);
            int marked = paymentMapper.update(null, new LambdaUpdateWrapper<EduPayment>()
                    .eq(EduPayment::getId, current.getId())
                    .eq(EduPayment::getStatus, STATUS_PENDING)
                    .set(EduPayment::getStatus, STATUS_EXCEPTION)
                    .set(EduPayment::getTradeNo, tradeNo)
                    .set(EduPayment::getUpdatedAt, now)
                    .set(EduPayment::getRemark, clipRemark(current.getRemark(), message)));
            if (marked > 0) {
                // 钱已到账，先把座位占住（LOCKED → SOLD），避免释放任务把已付款订单取消
                shopSeatService.holdSoldSeats(order.getId());
                todoService.createIfAbsent(order.getOrgId(), order.getCampusId(), "PAYMENT_LOCKED_MONTH",
                        "锁定月收到支付：" + order.getOrderNo(), message,
                        "ORDER", order.getId(), operatorOf(payment), now.plusDays(3));
            }
            return;
        }
        if (incoming.compareTo(BigDecimal.ZERO) <= 0 || incoming.compareTo(remaining) > 0) {
            String message = "支付回调金额异常：本次 " + incoming.toPlainString()
                    + " 元，订单剩余应收 " + remaining.toPlainString()
                    + " 元，未增加实收与课时，请人工对账";
            log.error("payment overpay detected outTradeNo={} order={} org={}: incoming={}, net={}, paid={}",
                    current.getOutTradeNo(), order.getId(), current.getOrgId(), incoming, net, alreadyPaid);
            paymentMapper.update(null, new LambdaUpdateWrapper<EduPayment>()
                    .eq(EduPayment::getId, current.getId())
                    .eq(EduPayment::getStatus, STATUS_PENDING)
                    .set(EduPayment::getStatus, STATUS_EXCEPTION)
                    .set(EduPayment::getTradeNo, tradeNo)
                    .set(EduPayment::getUpdatedAt, now)
                    .set(EduPayment::getRemark, clipRemark(current.getRemark(), message)));
            return;
        }

        int rows = paymentMapper.update(null, new LambdaUpdateWrapper<EduPayment>()
                .eq(EduPayment::getId, current.getId())
                .eq(EduPayment::getStatus, STATUS_PENDING)
                .set(EduPayment::getStatus, STATUS_PAID)
                .set(EduPayment::getTradeNo, tradeNo)
                .set(EduPayment::getPaidAt, now)
                .set(EduPayment::getUpdatedAt, now));
        if (rows == 0) {
            // 幂等：同一笔支付单只入账一次，重复回调直接当成成功
            log.info("payment already settled: {}", current.getOutTradeNo());
            return;
        }

        BigDecimal paid = alreadyPaid.add(incoming);
        order.setPaid(paid);
        order.setPayMethod(payMethodOf(current.getChannel()));
        order.setStatus(EnrollmentService.orderStatus(order));
        order.setPaidAt(now);
        int orderRows = orderMapper.update(null, new LambdaUpdateWrapper<EduOrder>()
                .eq(EduOrder::getId, order.getId())
                .eq(EduOrder::getPaid, alreadyPaid)
                .set(EduOrder::getPaid, paid)
                .set(EduOrder::getPayMethod, order.getPayMethod())
                .set(EduOrder::getStatus, order.getStatus())
                .set(EduOrder::getPaidAt, now));
        if (orderRows == 0) {
            // 收款已被其它流程改动：整笔回滚，支付单回到 PENDING，由渠道重试或人工核对
            throw new BizException("订单收款已发生变化，请稍后重试回调");
        }
        if (STATUS_PAID.equals(order.getStatus())) {
            // 收清后复用报名收费闭环：发课时、写课时流水、关闭待收款待办
            enrollmentService.activateOrderIfPaid(order);
            // 商城班期订单：座位 LOCKED → SOLD，并按机构配置自动生成待签署合同
            shopSeatService.onOrderPaid(order);
        }
    }

    private String clipRemark(String original, String message) {
        String prefix = original == null || original.isBlank() ? "" : original + "；";
        String value = prefix + message;
        return value.length() <= 500 ? value : value.substring(value.length() - 500);
    }

    private String payMethodOf(String channel) {
        if (CHANNEL_WECHAT.equals(channel)) {
            return "WECHAT";
        }
        return CHANNEL_ALIPAY.equals(channel) ? "ALIPAY" : "CASH";
    }

    // ==================== 查询 ====================

    /**
     * 按支付单号查询状态：家长端轮询支付结果用
     */
    public Map<String, Object> query(String outTradeNo) {
        EduPayment payment = paymentMapper.selectOne(new LambdaQueryWrapper<EduPayment>()
                .eq(EduPayment::getOrgId, UserContext.orgId())
                .eq(EduPayment::getOutTradeNo, outTradeNo == null ? "" : outTradeNo.trim())
                .last("limit 1"));
        if (payment == null) {
            throw new BizException("支付单不存在");
        }
        requireOrderAccess(payment.getStudentId());
        Map<String, Object> view = view(payment);
        EduOrder order = orderMapper.selectById(payment.getOrderId());
        if (order != null) {
            view.put("orderStatus", order.getStatus());
            view.put("orderPaid", EnrollmentService.nz(order.getPaid()));
            view.put("orderUnpaid", unpaidOf(order));
        }
        return view;
    }

    /**
     * 订单支付记录：PC 订单详情里展示每一次支付尝试
     */
    public List<Map<String, Object>> listByOrder(Long orderId) {
        if (orderId == null) {
            return List.of();
        }
        EduOrder order = orderMapper.selectById(orderId);
        if (order == null || !Objects.equals(order.getOrgId(), UserContext.orgId())) {
            return List.of();
        }
        requireOrderAccess(order.getStudentId());
        List<EduPayment> payments = paymentMapper.selectList(new LambdaQueryWrapper<EduPayment>()
                .eq(EduPayment::getOrgId, UserContext.orgId())
                .eq(EduPayment::getOrderId, orderId)
                .orderByDesc(EduPayment::getId));
        List<Map<String, Object>> items = new ArrayList<>();
        payments.forEach(payment -> items.add(view(payment)));
        return items;
    }

    private Map<String, Object> view(EduPayment payment) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", payment.getId());
        view.put("orderId", payment.getOrderId());
        view.put("studentId", payment.getStudentId());
        view.put("channel", payment.getChannel());
        view.put("channelLabel", channelLabel(payment.getChannel()));
        view.put("amount", EnrollmentService.nz(payment.getAmount()));
        view.put("status", payment.getStatus());
        view.put("statusLabel", statusLabel(payment.getStatus()));
        view.put("outTradeNo", payment.getOutTradeNo());
        view.put("tradeNo", payment.getTradeNo());
        view.put("payType", payment.getPayType());
        view.put("remark", payment.getRemark());
        view.put("paidAt", payment.getPaidAt());
        view.put("createdAt", payment.getCreatedAt());
        return view;
    }

    private String channelLabel(String channel) {
        if (CHANNEL_WECHAT.equals(channel)) {
            return "微信支付";
        }
        return CHANNEL_ALIPAY.equals(channel) ? "支付宝" : "线下收款";
    }

    private String statusLabel(String status) {
        if (STATUS_PAID.equals(status)) {
            return "已支付";
        }
        if (STATUS_FAILED.equals(status)) {
            return "支付失败";
        }
        if (STATUS_EXCEPTION.equals(status)) {
            return "支付异常待对账";
        }
        return STATUS_REFUNDED.equals(status) ? "已退款" : "待支付";
    }

    // ==================== 公共工具 ====================

    private EduOrder requireOrder(Long orderId) {
        EduOrder order = orderId == null ? null : orderMapper.selectById(orderId);
        if (order == null || !Objects.equals(order.getOrgId(), UserContext.orgId())) {
            throw new BizException("订单不存在");
        }
        requireOrderAccess(order.getStudentId());
        return order;
    }

    /** 支付下单 / 模拟支付入口：锁订单后再算待付金额并复用支付单 */
    private EduOrder requireOrderForUpdate(Long orderId) {
        Long orgId = UserContext.orgId();
        EduOrder order = orderId == null ? null : orderMapper.selectOne(new LambdaQueryWrapper<EduOrder>()
                .eq(EduOrder::getId, orderId)
                .eq(EduOrder::getOrgId, orgId)
                .last("FOR UPDATE"));
        if (order == null) {
            throw new BizException("订单不存在");
        }
        requireOrderAccess(order.getStudentId());
        return order;
    }

    /** 支付回调没有登录用户可依赖，按支付单上的机构锁订单 */
    private EduOrder lockOrder(Long orderId, Long orgId) {
        if (orderId == null) {
            return null;
        }
        return orderMapper.selectOne(new LambdaQueryWrapper<EduOrder>()
                .eq(EduOrder::getId, orderId)
                .eq(EduOrder::getOrgId, orgId)
                .last("FOR UPDATE"));
    }

    /**
     * 家长只能支付 / 查看自己孩子的订单，其它角色按数据权限范围判断
     */
    private void requireOrderAccess(Long studentId) {
        if (studentId == null) {
            return;
        }
        Student student = studentMapper.selectById(studentId);
        if (student == null || !Objects.equals(student.getOrgId(), UserContext.orgId())) {
            throw new BizException("学员不存在");
        }
        if (!scopeService.canAccessStudent(student)) {
            throw new BizException(403, "无权操作该学员的订单");
        }
    }

    public static BigDecimal unpaidOf(EduOrder order) {
        BigDecimal net = EnrollmentService.nz(order.getAmount()).subtract(EnrollmentService.nz(order.getDiscount()));
        return net.subtract(EnrollmentService.nz(order.getPaid())).max(BigDecimal.ZERO);
    }

    private String normalizeChannel(String channel) {
        String value = channel == null ? "" : channel.trim().toUpperCase();
        if (!List.of(CHANNEL_WECHAT, CHANNEL_ALIPAY, CHANNEL_OFFLINE).contains(value)) {
            throw new BizException("支付方式不合法，请选择微信 / 支付宝 / 线下收款");
        }
        return value;
    }

    private String nextOutTradeNo() {
        String time = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyMMddHHmmss"));
        for (int i = 0; i < 5; i++) {
            String candidate = "PAY" + time + (100 + new Random().nextInt(900));
            long exists = paymentMapper.selectCount(new LambdaQueryWrapper<EduPayment>()
                    .eq(EduPayment::getOutTradeNo, candidate));
            if (exists == 0) {
                return candidate;
            }
        }
        return "PAY" + time + System.nanoTime() % 100000L;
    }

    private String orgName(Long orgId) {
        Org org = orgMapper.selectById(orgId);
        return org == null || org.getName() == null ? "启明教育" : org.getName();
    }

    /**
     * 回调地址：机构没配时按默认域名拼，微信 / 支付宝后台需配置成同一个地址
     */
    private String defaultNotifyUrl(String channel) {
        return "https://www.doudouteng.com/qiming/api/payments/notify/" + channel;
    }

    private Long operatorOf(EduPayment payment) {
        EduOrder order = orderMapper.selectById(payment.getOrderId());
        if (order != null && order.getSalesId() != null) {
            return order.getSalesId();
        }
        SysUser boss = userMapper.selectOne(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getOrgId, payment.getOrgId())
                .eq(SysUser::getRole, "BOSS")
                .orderByAsc(SysUser::getId)
                .last("limit 1"));
        return boss == null ? null : boss.getId();
    }

    private boolean hasContext() {
        try {
            UserContext.get();
            return true;
        } catch (BizException e) {
            return false;
        }
    }

    private String md5Upper(String content) {
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("MD5");
            byte[] bytes = digest.digest(content.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : bytes) {
                hex.append(String.format("%02X", b));
            }
            return hex.toString();
        } catch (Exception e) {
            throw new BizException(500, "签名计算失败");
        }
    }

    private String nonce() {
        return Long.toHexString(System.nanoTime()) + new Random().nextInt(1000);
    }

    /**
     * 待签名字符串：按 key 升序拼 key=value，值不做 URL 编码（支付宝与微信签名都按这个口径）
     */
    private String joinRaw(TreeMap<String, String> params) {
        StringBuilder content = new StringBuilder();
        params.forEach((k, v) -> {
            if (v == null || v.isBlank() || "sign".equals(k)) {
                return;
            }
            if (content.length() > 0) {
                content.append('&');
            }
            content.append(k).append('=').append(v);
        });
        return content.toString();
    }

    /**
     * 请求报文 / 跳转地址：值按 URL 编码
     */
    private String joinEncoded(TreeMap<String, String> params) {
        StringBuilder content = new StringBuilder();
        params.forEach((k, v) -> {
            if (v == null || v.isBlank()) {
                return;
            }
            if (content.length() > 0) {
                content.append('&');
            }
            content.append(k).append('=').append(urlEncode(v));
        });
        return content.toString();
    }

    private String urlEncode(String value) {
        return java.net.URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private String httpPostXml(String url, String body) {
        return httpPost(url, body, "text/xml;charset=UTF-8");
    }

    private String httpPostForm(String url, String body) {
        return httpPost(url, body, "application/x-www-form-urlencoded;charset=UTF-8");
    }

    /**
     * 第三方接口调用：只在机构配好凭证后才会执行，失败统一转成中文提示
     */
    private String httpPost(String url, String body, String contentType) {
        try {
            HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(15))
                    .header("Content-Type", contentType)
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() / 100 != 2) {
                throw new BizException(502, "支付渠道返回异常（HTTP " + response.statusCode() + "），请稍后重试");
            }
            return response.body() == null ? "" : response.body();
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            log.warn("payment gateway call failed: {}", e.getMessage());
            throw new BizException(502, "支付渠道连接失败，请检查服务器网络或稍后重试");
        }
    }

    /**
     * 微信返回的是 XML，这里只取需要的标签值，避免引入额外依赖
     */
    private String tag(String xml, String name) {
        if (xml == null || xml.isBlank()) {
            return null;
        }
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("<" + name + ">(?:<!\\[CDATA\\[)?(.*?)(?:\\]\\]>)?</" + name + ">", java.util.regex.Pattern.DOTALL)
                .matcher(xml);
        return matcher.find() ? matcher.group(1).trim() : null;
    }

    private String clip(String text, int max) {
        return text == null || text.length() <= max ? text : text.substring(0, max);
    }

    private String defaultIfBlank(String value, String fallback) {
        return notBlank(value) ? value : fallback;
    }

    private String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isMissingNode() || value.isNull() ? null : value.asText();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> mapOf(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
    }

    private String str(Object value, String fallback) {
        if (value == null) {
            return fallback;
        }
        String text = String.valueOf(value).trim();
        // 密钥类字段留空表示不修改，避免前端只改开关时把已保存的凭证清掉
        return text.isEmpty() ? fallback : text;
    }

    /**
     * 非密钥文本字段（AppID / 商户号 / 回调地址）：
     * 未提交该键时保持旧值；显式提交空串表示用户要清除，落库为空串。
     * 密钥类字段仍走 str(...) 的「留空不修改」，清除需 clearApiKey / clearPrivateKey / clearPublicKey。
     */
    private String plainField(Map<String, Object> node, String field, String fallback) {
        if (!node.containsKey(field)) {
            return fallback;
        }
        Object value = node.get(field);
        return value == null ? "" : String.valueOf(value).trim();
    }

    private boolean boolValue(Object value) {
        if (value instanceof Boolean flag) {
            return flag;
        }
        String text = value == null ? "" : String.valueOf(value).trim();
        return "1".equals(text) || "true".equalsIgnoreCase(text) || "on".equalsIgnoreCase(text);
    }
}
