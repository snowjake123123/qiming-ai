package com.qiming.ai.service;

import com.qiming.ai.common.BizException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 微信支付 APIv3 配置（规格 1.2，共 14 项）。
 *
 * <p>私钥与 APIv3 密钥「只写不读」：入库前用 AES-GCM 加密（主密钥来自环境变量
 * {@code APP_SECRET_KEY}），接口只回显掩码与是否已配置；支持环境变量注入并标记
 * 「由环境变量提供」。未配置完整时 {@link #ready} 为 false，下单接口返回 400
 * {@code PAY_DISABLED}，前端隐藏在线支付入口。</p>
 *
 * <p>本地 h2 profile 可打开 {@code pay.mock.enabled} 走模拟支付；该开关在非本地
 * profile 下恒为 false，生产包即使配置被误改也不会生效。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PayConfigService {

    public static final String KEY_ENABLED = "pay.wechat.enabled";
    public static final String KEY_APP_ID = "pay.wechat.appId";
    public static final String KEY_MCH_ID = "pay.wechat.mchId";
    public static final String KEY_SERIAL_NO = "pay.wechat.serialNo";
    public static final String KEY_PRIVATE_KEY = "pay.wechat.privateKey";
    public static final String KEY_API_V3_KEY = "pay.wechat.apiV3Key";
    public static final String KEY_PLATFORM_CERT = "pay.wechat.platformCert";
    public static final String KEY_NOTIFY_URL = "pay.wechat.notifyUrl";
    public static final String KEY_REFUND_NOTIFY_URL = "pay.wechat.refundNotifyUrl";
    public static final String KEY_H5_DOMAIN = "pay.wechat.h5Domain";
    public static final String KEY_BRAND_NAME = "pay.wechat.brandName";
    public static final String KEY_RECONCILE_ENABLED = "pay.wechat.reconcile.enabled";
    public static final String KEY_RECONCILE_CRON = "pay.wechat.reconcile.cron";
    public static final String KEY_OFFLINE_ENABLED = "pay.offline.enabled";
    /** 非规格项：仅本地 profile 生效的模拟支付开关 */
    public static final String KEY_MOCK_ENABLED = "pay.mock.enabled";

    public static final String DEFAULT_RECONCILE_CRON = "0 0 10 * * ?";
    private static final String CIPHER_PREFIX = "ENC1:";
    /** 只在本地 / 测试 profile 使用的开发主密钥，生产必须配 APP_SECRET_KEY */
    private static final String DEV_MASTER_KEY = "qiming-local-pay-dev-master-key";

    private final SettingService settingService;
    private final Environment environment;

    /** 14 项配置 + 本地模拟开关；密钥字段只存在于服务端内存，不进入任何 view */
    public record PayConfig(boolean enabled, String appId, String mchId, String serialNo,
                            String privateKey, String apiV3Key, String platformCert,
                            String notifyUrl, String refundNotifyUrl, String h5Domain, String brandName,
                            boolean reconcileEnabled, String reconcileCron, boolean offlineEnabled,
                            boolean mockEnabled, boolean privateKeyFromEnv, boolean apiV3KeyFromEnv,
                            boolean platformCertFromEnv, boolean secretKeyMissing) {

        /** 下单 / 退款 / 回调验签所需的最小配置 */
        public boolean ready() {
            return enabled && notBlank(mchId) && notBlank(serialNo) && notBlank(privateKey)
                    && notBlank(apiV3Key) && !secretKeyMissing;
        }

        public boolean wechatReady() {
            return ready() || (enabled && mockEnabled);
        }
    }

    public record CheckResult(boolean ok, String message) {
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    // ==================== 读取 ====================

    public PayConfig config(Long orgId) {
        String envPrivateKey = envValue("PAY_WECHAT_PRIVATE_KEY", "PAY_WECHAT_PRIVATE_KEY_PATH");
        String envApiV3Key = envValue("PAY_WECHAT_API_V3_KEY", null);
        String envPlatformCert = envValue("PAY_WECHAT_PLATFORM_CERT", "PAY_WECHAT_PLATFORM_CERT_PATH");
        String rawPrivateKey = notBlank(envPrivateKey) ? envPrivateKey : readSecret(orgId, KEY_PRIVATE_KEY);
        String rawApiV3Key = notBlank(envApiV3Key) ? envApiV3Key : readSecret(orgId, KEY_API_V3_KEY);
        String rawPlatformCert = notBlank(envPlatformCert) ? envPlatformCert : get(orgId, KEY_PLATFORM_CERT);
        boolean secretMissing = (notBlank(getRaw(orgId, KEY_PRIVATE_KEY)) && rawPrivateKey == null)
                || (notBlank(getRaw(orgId, KEY_API_V3_KEY)) && rawApiV3Key == null);
        return new PayConfig(
                boolValue(orgId, KEY_ENABLED, false),
                blankToNull(envValue("PAY_WECHAT_APP_ID", null), get(orgId, KEY_APP_ID)),
                blankToNull(envValue("PAY_WECHAT_MCH_ID", null), get(orgId, KEY_MCH_ID)),
                blankToNull(envValue("PAY_WECHAT_SERIAL_NO", null), get(orgId, KEY_SERIAL_NO)),
                rawPrivateKey,
                rawApiV3Key,
                rawPlatformCert,
                blankToNull(envValue("PAY_WECHAT_NOTIFY_URL", null), get(orgId, KEY_NOTIFY_URL)),
                blankToNull(envValue("PAY_WECHAT_REFUND_NOTIFY_URL", null), get(orgId, KEY_REFUND_NOTIFY_URL)),
                get(orgId, KEY_H5_DOMAIN),
                get(orgId, KEY_BRAND_NAME),
                boolValue(orgId, KEY_RECONCILE_ENABLED, true),
                cronValue(get(orgId, KEY_RECONCILE_CRON)),
                boolValue(orgId, KEY_OFFLINE_ENABLED, true),
                localProfile() && boolValue(orgId, KEY_MOCK_ENABLED, false),
                notBlank(envPrivateKey),
                notBlank(envApiV3Key),
                notBlank(envPlatformCert),
                secretMissing);
    }

    /**
     * 配置视图：14 项全部返回，但私钥 / APIv3 密钥只给掩码与 has 标记。
     * 页面保存时留空表示「保持原值」，需要清空传 clearPrivateKey / clearApiV3Key。
     */
    public Map<String, Object> view(Long orgId) {
        PayConfig cfg = config(orgId);
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("enabled", cfg.enabled());
        view.put("ready", cfg.ready());
        view.put("appId", cfg.appId());
        view.put("mchId", cfg.mchId());
        view.put("serialNo", cfg.serialNo());
        view.put("privateKeyMasked", mask(cfg.privateKey()));
        view.put("hasPrivateKey", notBlank(cfg.privateKey()));
        view.put("privateKeyFromEnv", cfg.privateKeyFromEnv());
        view.put("apiV3KeyMasked", mask(cfg.apiV3Key()));
        view.put("hasApiV3Key", notBlank(cfg.apiV3Key()));
        view.put("apiV3KeyFromEnv", cfg.apiV3KeyFromEnv());
        view.put("platformCert", cfg.platformCert());
        view.put("hasPlatformCert", notBlank(cfg.platformCert()));
        view.put("platformCertFromEnv", cfg.platformCertFromEnv());
        view.put("notifyUrl", cfg.notifyUrl());
        view.put("refundNotifyUrl", cfg.refundNotifyUrl());
        view.put("h5Domain", cfg.h5Domain());
        view.put("brandName", cfg.brandName());
        view.put("reconcileEnabled", cfg.reconcileEnabled());
        view.put("reconcileCron", cfg.reconcileCron());
        view.put("offlineEnabled", cfg.offlineEnabled());
        view.put("mockEnabled", cfg.mockEnabled());
        view.put("mockAvailable", localProfile());
        view.put("secretKeyMissing", cfg.secretKeyMissing());
        // 读取配置只做格式自检，不发起外网请求；完整连通性检查在保存时执行
        view.put("selfCheck", formatCheck(cfg));
        return view;
    }

    /**
     * 前端可选支付方式：只下发能不能用，不含任何密钥。
     * mock 打开时微信渠道也算可用（本地联调）。
     */
    public Map<String, Object> channels(Long orgId) {
        PayConfig cfg = config(orgId);
        boolean wechat = cfg.wechatReady();
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("wechat", wechat);
        view.put("wechatJsapi", wechat);
        view.put("wechatH5", wechat && notBlank(cfg.h5Domain()));
        view.put("wechatNative", wechat);
        view.put("offline", cfg.offlineEnabled());
        view.put("mock", cfg.mockEnabled());
        view.put("brandName", cfg.brandName());
        view.put("brandNameText", notBlank(cfg.brandName()) ? cfg.brandName() : "校区收费");
        view.put("disabledTip", wechat ? null : "在线支付未开通，请联系校区");
        // 兼容旧前端（商城按 wechat / alipay 两个布尔值渲染）
        view.put("alipay", false);
        return view;
    }

    /**
     * 支付是否可用：未配置 → PAY_DISABLED；配置了但自检不过 → PAID_MISCONFIGURED。
     * 由下单入口调用，保证「入口在、点了 500」不会出现。
     */
    public void requireOnlinePay(Long orgId) {
        PayConfig cfg = config(orgId);
        if (!cfg.enabled()) {
            throw new BizException(400, "PAY_DISABLED 在线支付未开通，请联系校区");
        }
        if (!cfg.ready()) {
            throw new BizException(400, "PAY_DISABLED 在线支付未配置完整，请联系校区");
        }
        CheckResult check = formatCheck(cfg);
        if (!check.ok()) {
            throw new BizException(400, "PAY_MISCONFIGURED " + check.message());
        }
    }

    public boolean onlineReady(Long orgId) {
        return config(orgId).wechatReady();
    }

    public boolean mockEnabled(Long orgId) {
        return config(orgId).mockEnabled();
    }

    public boolean offlineEnabled(Long orgId) {
        return config(orgId).offlineEnabled();
    }

    public boolean reconcileEnabled(Long orgId) {
        return config(orgId).reconcileEnabled();
    }

    /**
     * 根据回调里的 mchid 找机构：未知单回调也要能落到某个机构的对账差异里
     */
    public Long findOrgByMchId(String mchId) {
        if (!notBlank(mchId)) {
            return null;
        }
        try {
            List<Map<String, Object>> rows = jdbcQuery(
                    "SELECT org_id FROM org_setting WHERE setting_key = ? AND setting_value = ? LIMIT 1",
                    KEY_MCH_ID, mchId);
            if (!rows.isEmpty() && rows.get(0).get("org_id") != null) {
                return Long.parseLong(String.valueOf(rows.get(0).get("org_id")));
            }
        } catch (Exception e) {
            log.debug("find org by mchId failed: {}", e.getMessage());
        }
        return null;
    }

    /**
     * 判断当前时间是否命中机构配置的日结 cron（只支持「分 时 日 月 周」中的分与时字段，
     * 数值 / * / 步长三种写法），供每分钟跑一次的日结任务使用。
     */
    public boolean cronDue(PayConfig cfg, java.time.LocalDateTime now) {
        String[] parts = (cfg.reconcileCron() == null ? DEFAULT_RECONCILE_CRON : cfg.reconcileCron()).trim().split("\\s+");
        if (parts.length < 6) {
            parts = DEFAULT_RECONCILE_CRON.split("\\s+");
        }
        return fieldMatches(parts[1], now.getMinute()) && fieldMatches(parts[2], now.getHour());
    }

    private boolean fieldMatches(String field, int value) {
        if ("*".equals(field) || "?".equals(field)) {
            return true;
        }
        if (field.startsWith("*/")) {
            try {
                int step = Integer.parseInt(field.substring(2));
                return step > 0 && value % step == 0;
            } catch (Exception e) {
                return false;
            }
        }
        if (field.contains(",")) {
            for (String item : field.split(",")) {
                if (item.trim().equals(String.valueOf(value))) {
                    return true;
                }
            }
            return false;
        }
        return field.trim().equals(String.valueOf(value));
    }

    /** 供对账 / 主动查单需要的 org 列表：只返回启用了自动日结的机构 */    public List<Long> reconcileOrgIds() {
        try {
            return jdbcQuery("SELECT DISTINCT org_id FROM org_setting WHERE setting_key = ? AND setting_value <> '0'",
                    KEY_RECONCILE_ENABLED).stream()
                    .map(row -> Long.parseLong(String.valueOf(row.get("org_id"))))
                    .toList();
        } catch (Exception e) {
            return List.of();
        }
    }

    /**
     * 所有启用支付的机构：回调无法预先知道属于哪个机构，只能逐个尝试验签解密
     */
    public List<Long> enabledOrgIds() {
        try {
            return jdbcQuery("SELECT DISTINCT org_id FROM org_setting WHERE setting_key = ? AND setting_value = '1'",
                    KEY_ENABLED).stream()
                    .map(row -> Long.parseLong(String.valueOf(row.get("org_id"))))
                    .distinct().toList();
        } catch (Exception e) {
            log.debug("enabled pay orgs query failed: {}", e.getMessage());
            return List.of();
        }
    }

    // ==================== 保存与自检 ====================

    /** 运维按钮：刷新微信支付平台证书 */
    public Map<String, Object> refreshPlatformCert(Long orgId) {
        PayConfig cfg = config(orgId);
        if (!cfg.enabled()) {
            throw new BizException(400, "请先启用并保存微信支付配置");
        }
        Map<String, Object> view = new LinkedHashMap<>();
        if (cfg.mockEnabled()) {
            view.put("refreshed", false);
            view.put("message", "模拟模式无需刷新平台证书");
            return view;
        }
        String pem = client.fetchPlatformCertificate(cfg);
        put(orgId, KEY_PLATFORM_CERT, pem);
        view.put("refreshed", true);
        view.put("message", "平台证书已更新");
        view.put("selfCheck", formatCheck(config(orgId)));
        return view;
    }

    /**
     * 保存配置。密钥留空 = 保持原值；clearXxx=true = 清空。
     * 保存时做格式自检：私钥必须能解析、APIv3 密钥必须 32 字节，不通过则强制关闭入口并回传原因（W2）。
     */
    public Map<String, Object> save(Long orgId, Map<String, Object> body) {
        if (body == null) {
            throw new BizException("请填写支付配置");
        }
        boolean enabled = bool(body.get("enabled"));
        put(orgId, KEY_ENABLED, enabled ? "1" : "0");
        put(orgId, KEY_APP_ID, str(body.get("appId")));
        put(orgId, KEY_MCH_ID, str(body.get("mchId")));
        put(orgId, KEY_SERIAL_NO, str(body.get("serialNo")));
        put(orgId, KEY_NOTIFY_URL, str(body.get("notifyUrl")));
        put(orgId, KEY_REFUND_NOTIFY_URL, str(body.get("refundNotifyUrl")));
        put(orgId, KEY_H5_DOMAIN, str(body.get("h5Domain")));
        put(orgId, KEY_BRAND_NAME, str(body.get("brandName")));
        putIfPresent(orgId, KEY_RECONCILE_ENABLED, body.get("reconcileEnabled"), true);
        put(orgId, KEY_RECONCILE_CRON, cronValue(str(body.get("reconcileCron"))));
        putIfPresent(orgId, KEY_OFFLINE_ENABLED, body.get("offlineEnabled"), true);
        if (localProfile() && body.containsKey("mockEnabled")) {
            put(orgId, KEY_MOCK_ENABLED, bool(body.get("mockEnabled")) ? "1" : "0");
        }
        if (bool(body.get("clearPrivateKey"))) {
            put(orgId, KEY_PRIVATE_KEY, "");
        } else if (notBlank(str(body.get("privateKey")))) {
            put(orgId, KEY_PRIVATE_KEY, encrypt(orgId, str(body.get("privateKey")).trim()));
        }
        if (bool(body.get("clearApiV3Key"))) {
            put(orgId, KEY_API_V3_KEY, "");
        } else if (notBlank(str(body.get("apiV3Key")))) {
            put(orgId, KEY_API_V3_KEY, encrypt(orgId, str(body.get("apiV3Key")).trim()));
        }
        String cert = str(body.get("platformCert"));
        if (bool(body.get("clearPlatformCert"))) {
            put(orgId, KEY_PLATFORM_CERT, "");
        } else if (notBlank(cert)) {
            put(orgId, KEY_PLATFORM_CERT, cert.trim());
        }
        PayConfig cfg = config(orgId);
        CheckResult check = selfCheck(cfg);
        if (enabled && !check.ok()) {
            // 自检失败：配置已保存但入口强制关闭，避免「配置错了还能点支付」
            put(orgId, KEY_ENABLED, "0");
            log.warn("pay config self-check failed org={}: {}", orgId, check.message());
        }
        Map<String, Object> view = view(orgId);
        view.put("selfCheck", check);
        return view;
    }

    /**
     * 配置自检：格式校验 + （有真实凭据时）一次查询不存在订单的连通性检查。
     * 模拟模式只做格式校验，不发外网请求。
     */
    public CheckResult selfCheck(PayConfig cfg) {
        CheckResult format = formatCheck(cfg);
        if (!format.ok() || !cfg.enabled()) {
            return format;
        }
        if (cfg.mockEnabled()) {
            return format;
        }
        return client.selfCheck(cfg, parsePrivateKey(cfg.privateKey()));
    }

    /**
     * 纯格式自检（不发外网）：必填项、私钥可解析、APIv3 密钥 32 字节、平台证书可解析
     */
    public CheckResult formatCheck(PayConfig cfg) {
        if (!cfg.enabled()) {
            return new CheckResult(true, "未启用，无需自检");
        }
        if (!notBlank(cfg.mchId()) || !notBlank(cfg.privateKey()) || !notBlank(cfg.apiV3Key())) {
            return new CheckResult(false, "商户号、商户私钥、APIv3 密钥均为必填");
        }
        PrivateKey key = parsePrivateKey(cfg.privateKey());
        if (key == null) {
            return new CheckResult(false, "商户 API 私钥格式不正确（需 apiclient_key.pem 的 PKCS#8 内容）");
        }
        if (cfg.privateKeyFromEnv() == false && cfg.secretKeyMissing()) {
            return new CheckResult(false, "服务端未配置 APP_SECRET_KEY，无法解密已保存的密钥");
        }
        if (cfg.apiV3Key() == null || cfg.apiV3Key().getBytes(StandardCharsets.UTF_8).length != 32) {
            return new CheckResult(false, "APIv3 密钥必须是 32 字节（不是 32 位十六进制）");
        }
        if (notBlank(cfg.platformCert()) && parsePublicKey(cfg.platformCert()) == null) {
            return new CheckResult(false, "微信支付平台证书 / 公钥格式不正确");
        }
        if (!notBlank(cfg.serialNo())) {
            return new CheckResult(false, "商户证书序列号未填写");
        }
        return new CheckResult(true, cfg.mockEnabled()
                ? "模拟模式：格式校验通过（不发起真实请求）" : "格式校验通过");
    }

    // ==================== 密钥加解密 ====================

    /**
     * 读取密文：未加密的历史明文原样返回（迁移兼容），解密失败返回 null 并告警
     */
    private String readSecret(Long orgId, String key) {
        String raw = getRaw(orgId, key);
        if (!notBlank(raw)) {
            return "";
        }
        if (!raw.startsWith(CIPHER_PREFIX)) {
            return raw;
        }
        byte[] master = masterKey();
        if (master == null) {
            return null;
        }
        try {
            byte[] all = Base64.getDecoder().decode(raw.substring(CIPHER_PREFIX.length()));
            byte[] iv = Arrays.copyOfRange(all, 0, 12);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(master, "AES"), new GCMParameterSpec(128, iv));
            return new String(cipher.doFinal(Arrays.copyOfRange(all, 12, all.length)), StandardCharsets.UTF_8);
        } catch (Exception e) {
            log.warn("pay secret decrypt failed org={} key={}", orgId, key);
            return null;
        }
    }

    private String encrypt(Long orgId, String plain) {
        byte[] master = masterKey();
        if (master == null) {
            throw new BizException(400, "服务端未配置 APP_SECRET_KEY，暂不能保存支付密钥");
        }
        try {
            byte[] iv = new byte[12];
            new java.security.SecureRandom().nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(master, "AES"), new GCMParameterSpec(128, iv));
            byte[] encrypted = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            byte[] all = new byte[iv.length + encrypted.length];
            System.arraycopy(iv, 0, all, 0, iv.length);
            System.arraycopy(encrypted, 0, all, iv.length, encrypted.length);
            return CIPHER_PREFIX + Base64.getEncoder().encodeToString(all);
        } catch (Exception e) {
            throw new BizException(500, "支付密钥加密失败");
        }
    }

    private byte[] masterKey() {
        String raw = environment.getProperty("APP_SECRET_KEY");
        if (!notBlank(raw)) {
            raw = localProfile() ? DEV_MASTER_KEY : null;
        }
        if (!notBlank(raw)) {
            return null;
        }
        try {
            return MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 私钥解析：兼容 PEM 与纯 base64，只接受 PKCS#8（apiclient_key.pem 默认格式）
     */
    public static PrivateKey parsePrivateKey(String pem) {
        if (!notBlank(pem)) {
            return null;
        }
        try {
            String body = pem.replace("-----BEGIN PRIVATE KEY-----", "")
                    .replace("-----END PRIVATE KEY-----", "")
                    .replaceAll("\\s", "");
            byte[] der = Base64.getDecoder().decode(body);
            return KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(der));
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 平台证书 / 公钥解析：支持 X.509 证书 PEM 与 PUBLIC KEY PEM 两种形式
     */
    public static PublicKey parsePublicKey(String pem) {
        if (!notBlank(pem)) {
            return null;
        }
        try {
            if (pem.contains("BEGIN CERTIFICATE")) {
                CertificateFactory factory = CertificateFactory.getInstance("X.509");
                X509Certificate cert = (X509Certificate) factory.generateCertificate(
                        new java.io.ByteArrayInputStream(pem.getBytes(StandardCharsets.UTF_8)));
                return cert.getPublicKey();
            }
            String body = pem.replace("-----BEGIN PUBLIC KEY-----", "")
                    .replace("-----END PUBLIC KEY-----", "")
                    .replaceAll("\\s", "");
            return KeyFactory.getInstance("RSA")
                    .generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(body)));
        } catch (Exception e) {
            return null;
        }
    }

    // ==================== 小工具 ====================

    private boolean localProfile() {
        return Arrays.stream(environment.getActiveProfiles())
                .anyMatch(p -> "h2".equalsIgnoreCase(p) || "local".equalsIgnoreCase(p) || "dev".equalsIgnoreCase(p));
    }

    private String envValue(String directKey, String pathKey) {
        String direct = environment.getProperty(directKey);
        if (notBlank(direct)) {
            return direct.trim();
        }
        if (pathKey == null) {
            return null;
        }
        String path = environment.getProperty(pathKey);
        if (!notBlank(path)) {
            return null;
        }
        try {
            return Files.readString(new File(path.trim()).toPath());
        } catch (Exception e) {
            log.warn("pay env file read failed: {}", path);
            return null;
        }
    }

    private String blankToNull(String primary, String fallback) {
        return notBlank(primary) ? primary.trim() : (notBlank(fallback) ? fallback.trim() : "");
    }

    private String get(Long orgId, String key) {
        String value = getRaw(orgId, key);
        return value == null ? "" : value.trim();
    }

    private String getRaw(Long orgId, String key) {
        return settingService.get(orgId, key);
    }

    private void put(Long orgId, String key, String value) {
        settingService.saveValue(orgId, key, value == null ? "" : value);
    }

    private void putIfPresent(Long orgId, String key, Object raw, boolean fallback) {
        if (raw == null) {
            String old = get(orgId, key);
            if (!notBlank(old)) {
                put(orgId, key, fallback ? "1" : "0");
            }
            return;
        }
        put(orgId, key, bool(raw) ? "1" : "0");
    }

    private boolean boolValue(Long orgId, String key, boolean fallback) {
        String raw = get(orgId, key);
        if (!notBlank(raw)) {
            return fallback;
        }
        return "1".equals(raw.trim()) || "true".equalsIgnoreCase(raw.trim());
    }

    private boolean bool(Object raw) {
        if (raw instanceof Boolean value) {
            return value;
        }
        String text = raw == null ? "" : String.valueOf(raw).trim();
        return "1".equals(text) || "true".equalsIgnoreCase(text) || "on".equalsIgnoreCase(text);
    }

    private String str(Object raw) {
        return raw == null ? "" : String.valueOf(raw).trim();
    }

    /** 日结时间只接受 6 段 cron；填错回落默认次日 10:00，避免定时任务跑偏 */
    private String cronValue(String raw) {
        if (!notBlank(raw)) {
            return DEFAULT_RECONCILE_CRON;
        }
        String text = raw.trim();
        if (text.matches("\\S+\\s+\\S+\\s+\\S+\\s+\\S+\\s+\\S+\\s+\\S+")) {
            return text;
        }
        // 兼容 HH:mm：转成每天该时刻执行
        try {
            LocalTime time = LocalTime.parse(text.length() > 5 ? text.substring(0, 5) : text,
                    DateTimeFormatter.ofPattern("HH:mm"));
            return "0 " + time.getMinute() + " " + time.getHour() + " * * ?";
        } catch (Exception e) {
            return DEFAULT_RECONCILE_CRON;
        }
    }

    private String mask(String secret) {
        if (!notBlank(secret)) {
            return "";
        }
        // PEM 的末尾是 -----，取尾部有效字符更有辨识度；仍只暴露 4 位
        String tail = secret.replaceAll("[^A-Za-z0-9]", "");
        tail = tail.length() <= 4 ? tail : tail.substring(tail.length() - 4);
        return "****" + tail;
    }

    /** 只用于「按 mchid 找机构」这类运维查询，避免为一行 SQL 再建 Mapper */
    private List<Map<String, Object>> jdbcQuery(String sql, Object... args) {
        return settingService.queryForList(sql, args);
    }

    // 自检需要发一次真实请求；这里用 setter 注入避免与客户端形成构造器循环依赖
    private WechatPayV3Client client;

    @org.springframework.beans.factory.annotation.Autowired
    public void setClient(WechatPayV3Client client) {
        this.client = client;
    }
}
