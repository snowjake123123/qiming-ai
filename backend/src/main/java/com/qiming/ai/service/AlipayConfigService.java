package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.entity.Campus;
import com.qiming.ai.entity.PayAlipayConfig;
import com.qiming.ai.mapper.CampusMapper;
import com.qiming.ai.mapper.PayAlipayConfigMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 校区级支付宝配置（新版校区级支付体系）：
 * 每个校区独立一套支付宝应用（AppID / 应用私钥 / 支付宝公钥 / 回调地址），
 * 每个真实校区一套，{@code campus_id = 0} 仅作机构级兜底（未分校区，启动迁移会搬到真实「总部」校区）；
 * 私钥以 AES-GCM 密文保存（主密钥与微信一致，来自 {@code APP_SECRET_KEY}），
 * 接口只回显掩码，支付宝公钥明文可读。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AlipayConfigService {

    public static final long HQ_CAMPUS_ID = 0L;
    public static final String DEFAULT_RECONCILE_CRON = "0 0 10 * * ?";
    public static final String DEFAULT_NOTIFY_PATH = "/api/pay/notify/alipay";
    private static final String CIPHER_PREFIX = "ENC1:";
    /** 只在本地 / 测试 profile 使用的开发主密钥，生产必须配 APP_SECRET_KEY */
    private static final String DEV_MASTER_KEY = "qiming-local-pay-dev-master-key";

    private final PayAlipayConfigMapper configMapper;
    private final CampusMapper campusMapper;
    private final Environment environment;

    @Value("${qiming.public-base-url:https://www.doudouteng.com/qiming}")
    private String publicBaseUrl;

    /** 配置对象（内部使用；密钥为明文，不进入任何接口响应） */
    public record AlipayConfig(Long orgId, Long campusId, boolean enabled, String appId, String privateKey,
                               String publicKey, String notifyUrl, String effectiveNotifyUrl, String brandName,
                               boolean reconcileEnabled, String reconcileCron,
                               boolean mockEnabled, boolean secretKeyMissing) {

        /** 下单 / 退款 / 验签所需的最小配置 */
        public boolean ready() {
            return enabled && notBlank(appId) && notBlank(privateKey) && notBlank(publicKey) && !secretKeyMissing;
        }

        /** 可发起支付：真实配置完整，或本地 mock 开启 */
        public boolean payReady() {
            return ready() || (enabled && mockEnabled);
        }
    }

    public record CheckResult(boolean ok, String message) {
    }

    // ==================== 读取 ====================

    public AlipayConfig config(Long orgId) {
        return config(orgId, HQ_CAMPUS_ID);
    }

    public AlipayConfig config(Long orgId, Long campusId) {
        Long cid = normalizeCampus(campusId);
        PayAlipayConfig row = row(orgId, cid);
        String storedPrivate = row == null ? "" : row.getPrivateKey();
        String rawPrivate = readSecret(storedPrivate);
        boolean secretMissing = notBlank(storedPrivate) && rawPrivate == null;
        String notifyUrl = value(row == null ? null : row.getNotifyUrl());
        return new AlipayConfig(
                orgId,
                cid,
                boolValue(row == null ? null : row.getEnabled(), false),
                value(row == null ? null : row.getAppId()),
                rawPrivate,
                value(row == null ? null : row.getPublicKey()),
                notifyUrl,
                notBlank(notifyUrl) ? notifyUrl : trimSlash(publicBaseUrl) + DEFAULT_NOTIFY_PATH,
                value(row == null ? null : row.getBrandName()),
                boolValue(row == null ? null : row.getReconcileEnabled(), true),
                cronValue(value(row == null ? null : row.getReconcileCron())),
                localProfile() && boolValue(row == null ? null : row.getMockEnabled(), false),
                secretMissing);
    }

    /** 配置视图：私钥只给掩码与是否已配置；支付宝公钥明文回显便于核对 */
    public Map<String, Object> view(Long orgId) {
        return view(orgId, HQ_CAMPUS_ID);
    }

    public Map<String, Object> view(Long orgId, Long campusId) {
        Long cid = normalizeCampus(campusId);
        PayAlipayConfig row = row(orgId, cid);
        AlipayConfig cfg = config(orgId, cid);
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("provider", PayOrderService.PROVIDER_ALIPAY);
        view.put("campusId", cid);
        view.put("campusName", campusLabel(orgId, cid));
        view.put("configured", row != null);
        view.put("enabled", cfg.enabled());
        view.put("ready", cfg.ready());
        view.put("appId", cfg.appId());
        view.put("privateKeyMasked", mask(cfg.privateKey()));
        view.put("hasPrivateKey", notBlank(cfg.privateKey()));
        // 由应用私钥推导出的「应用公钥」：不是机密，用于复制到支付宝开放平台「接口加签方式 → 应用公钥」
        view.put("appPublicKey", deriveAppPublicKey(cfg.privateKey()));
        view.put("publicKey", cfg.publicKey());
        view.put("hasPublicKey", notBlank(cfg.publicKey()));
        view.put("notifyUrl", cfg.notifyUrl());
        view.put("effectiveNotifyUrl", cfg.effectiveNotifyUrl());
        view.put("brandName", cfg.brandName());
        view.put("reconcileEnabled", cfg.reconcileEnabled());
        view.put("reconcileCron", cfg.reconcileCron());
        view.put("mockEnabled", cfg.mockEnabled());
        view.put("mockAvailable", localProfile());
        view.put("secretKeyMissing", cfg.secretKeyMissing());
        view.put("selfCheck", formatCheck(cfg));
        if (row == null) {
            view.put("tip", "该校区尚未配置支付宝，支付宝在线支付已关闭；微信支付与线下收款不受影响");
        }
        return view;
    }

    public void requireOnlinePay(Long orgId, Long campusId) {
        Long cid = normalizeCampus(campusId);
        AlipayConfig cfg = config(orgId, cid);
        String label = campusLabel(orgId, cid);
        if (!cfg.enabled()) {
            throw new BizException(400, "PAY_DISABLED " + label + "支付宝在线支付未开通，请联系校区");
        }
        if (!cfg.payReady()) {
            throw new BizException(400, "PAY_DISABLED " + label + "支付宝配置不完整，请联系校区");
        }
        if (!cfg.mockEnabled()) {
            CheckResult check = formatCheck(cfg);
            if (!check.ok()) {
                throw new BizException(400, "PAY_MISCONFIGURED " + check.message());
            }
        }
    }

    public boolean onlineReady(Long orgId, Long campusId) {
        return config(orgId, campusId).payReady();
    }

    public boolean onlineReady(Long orgId) {
        return onlineReady(orgId, HQ_CAMPUS_ID);
    }

    public boolean mockEnabled(Long orgId, Long campusId) {
        return config(orgId, campusId).mockEnabled();
    }

    public boolean hasMockEnabled(Long orgId) {
        for (PayAlipayConfig row : configMapper.selectList(new LambdaQueryWrapper<PayAlipayConfig>()
                .eq(PayAlipayConfig::getOrgId, orgId).eq(PayAlipayConfig::getEnabled, "1"))) {
            if (config(row.getOrgId(), row.getCampusId()).mockEnabled()) {
                return true;
            }
        }
        return false;
    }

    /** 所有已启用的支付宝校区配置（回调查找 / 日结任务使用） */
    public List<AlipayConfig> enabledCampusConfigs() {
        List<AlipayConfig> list = new ArrayList<>();
        for (PayAlipayConfig row : configMapper.selectList(new LambdaQueryWrapper<PayAlipayConfig>()
                .eq(PayAlipayConfig::getEnabled, "1")
                .orderByAsc(PayAlipayConfig::getId))) {
            list.add(config(row.getOrgId(), row.getCampusId()));
        }
        return list;
    }

    /** 启用了自动对账的支付宝校区配置 */
    public List<AlipayConfig> reconcileCampusConfigs() {
        List<AlipayConfig> list = new ArrayList<>();
        for (PayAlipayConfig row : configMapper.selectList(new LambdaQueryWrapper<PayAlipayConfig>()
                .eq(PayAlipayConfig::getEnabled, "1")
                .eq(PayAlipayConfig::getReconcileEnabled, "1")
                .orderByAsc(PayAlipayConfig::getId))) {
            list.add(config(row.getOrgId(), row.getCampusId()));
        }
        return list;
    }

    /** 按应用 AppID 定位校区配置（未知单回调 / 对账归属用） */
    public AlipayConfig findConfigByAppId(String appId) {
        if (!notBlank(appId)) {
            return null;
        }
        try {
            PayAlipayConfig row = configMapper.selectOne(new LambdaQueryWrapper<PayAlipayConfig>()
                    .eq(PayAlipayConfig::getAppId, appId.trim())
                    .eq(PayAlipayConfig::getEnabled, "1")
                    .orderByAsc(PayAlipayConfig::getId).last("limit 1"));
            return row == null ? null : config(row.getOrgId(), row.getCampusId());
        } catch (Exception e) {
            log.debug("find alipay config by appId failed: {}", e.getMessage());
            return null;
        }
    }

    public boolean cronDue(AlipayConfig cfg, java.time.LocalDateTime now) {
        String[] parts = (cfg.reconcileCron() == null ? DEFAULT_RECONCILE_CRON : cfg.reconcileCron()).trim().split("\\s+");
        if (parts.length < 6) {
            parts = DEFAULT_RECONCILE_CRON.split("\\s+");
        }
        return fieldMatches(parts[1], now.getMinute()) && fieldMatches(parts[2], now.getHour());
    }

    /** 日结重试窗口：计划时间起 windowMinutes 分钟内都允许自动重试 */
    public boolean cronWindowDue(AlipayConfig cfg, java.time.LocalDateTime now, int windowMinutes) {
        String[] parts = (cfg.reconcileCron() == null ? DEFAULT_RECONCILE_CRON : cfg.reconcileCron()).trim().split("\\s+");
        if (parts.length < 6) {
            parts = DEFAULT_RECONCILE_CRON.split("\\s+");
        }
        try {
            int minute = Integer.parseInt(parts[1].trim());
            int hour = Integer.parseInt(parts[2].trim());
            java.time.LocalDateTime scheduled = now.toLocalDate().atTime(hour, minute);
            return !now.isBefore(scheduled) && !now.isAfter(scheduled.plusMinutes(windowMinutes));
        } catch (Exception e) {
            return cronDue(cfg, now);
        }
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

    // ==================== 保存与自检 ====================

    public Map<String, Object> save(Long orgId, Map<String, Object> body) {
        Long campusId = body == null || body.get("campusId") == null
                ? HQ_CAMPUS_ID : parseCampus(body.get("campusId"));
        return save(orgId, campusId, body);
    }

    public Map<String, Object> save(Long orgId, Long campusId, Map<String, Object> body) {
        if (body == null) {
            throw new BizException("请填写支付宝配置");
        }
        Long cid = normalizeCampus(campusId);
        PayAlipayConfig row = row(orgId, cid);
        boolean created = row == null;
        if (created) {
            row = new PayAlipayConfig();
            row.setOrgId(orgId);
            row.setCampusId(cid);
            row.setCreatedAt(java.time.LocalDateTime.now());
        }
        row.setEnabled(bool(body.get("enabled")) ? "1" : "0");
        row.setAppId(str(body.get("appId")));
        row.setNotifyUrl(str(body.get("notifyUrl")));
        row.setBrandName(str(body.get("brandName")));
        row.setReconcileEnabled(boolOrKeep(body.get("reconcileEnabled"), row.getReconcileEnabled(), true) ? "1" : "0");
        row.setReconcileCron(cronValue(str(body.get("reconcileCron"))));
        if (localProfile() && body.containsKey("mockEnabled")) {
            row.setMockEnabled(bool(body.get("mockEnabled")) ? "1" : "0");
        } else if (created) {
            row.setMockEnabled("0");
        }
        if (bool(body.get("clearPrivateKey"))) {
            row.setPrivateKey("");
        } else if (notBlank(str(body.get("privateKey")))) {
            row.setPrivateKey(encrypt(str(body.get("privateKey")).trim()));
        } else if (created) {
            row.setPrivateKey("");
        }
        if (bool(body.get("clearPublicKey"))) {
            row.setPublicKey("");
        } else if (notBlank(str(body.get("publicKey")))) {
            row.setPublicKey(str(body.get("publicKey")).trim());
        } else if (created) {
            row.setPublicKey("");
        }
        row.setUpdatedAt(java.time.LocalDateTime.now());
        if (created) {
            configMapper.insert(row);
        } else {
            configMapper.updateById(row);
        }
        AlipayConfig cfg = config(orgId, cid);
        CheckResult check = selfCheck(cfg);
        if (cfg.enabled() && !check.ok()) {
            row.setEnabled("0");
            row.setUpdatedAt(java.time.LocalDateTime.now());
            configMapper.updateById(row);
            log.warn("alipay config self-check failed org={} campus={}: {}", orgId, cid, check.message());
        }
        Map<String, Object> view = view(orgId, cid);
        view.put("selfCheck", check);
        return view;
    }

    public Map<String, Object> copyFromHq(Long orgId, Long campusId) {
        Long cid = normalizeCampus(campusId);
        Long hqCampusId = headquartersCampusId(orgId);
        if (cid == HQ_CAMPUS_ID || (hqCampusId != null && hqCampusId.equals(cid))) {
            throw new BizException(400, "总部校区配置无需复制");
        }
        // 复制源：优先真实总部校区的配置；还没有真实校区时退回机构级（campus_id=0）兜底配置
        PayAlipayConfig hq = hqCampusId == null ? null : row(orgId, hqCampusId);
        if (hq == null) {
            hq = row(orgId, HQ_CAMPUS_ID);
        }
        if (hq == null) {
            throw new BizException(400, "总部尚未配置支付宝参数，无法复制");
        }
        PayAlipayConfig row = row(orgId, cid);
        boolean created = row == null;
        if (created) {
            row = new PayAlipayConfig();
            row.setOrgId(orgId);
            row.setCampusId(cid);
            row.setCreatedAt(java.time.LocalDateTime.now());
        }
        row.setEnabled(hq.getEnabled());
        row.setAppId(hq.getAppId());
        row.setPrivateKey(hq.getPrivateKey());
        row.setPublicKey(hq.getPublicKey());
        row.setNotifyUrl(hq.getNotifyUrl());
        row.setBrandName(hq.getBrandName());
        row.setReconcileEnabled(hq.getReconcileEnabled());
        row.setReconcileCron(hq.getReconcileCron());
        row.setMockEnabled(hq.getMockEnabled());
        row.setUpdatedAt(java.time.LocalDateTime.now());
        if (created) {
            configMapper.insert(row);
        } else {
            configMapper.updateById(row);
        }
        AlipayConfig cfg = config(orgId, cid);
        CheckResult check = selfCheck(cfg);
        if (cfg.enabled() && !check.ok()) {
            row.setEnabled("0");
            configMapper.updateById(row);
        }
        Map<String, Object> view = view(orgId, cid);
        view.put("copiedFromHq", true);
        view.put("selfCheck", check);
        return view;
    }

    /** 自检：格式 + 有真实凭据时查询一笔不存在订单（ACQ.TRADE_NOT_EXIST 视为连通） */
    public CheckResult selfCheck(AlipayConfig cfg) {
        CheckResult format = formatCheck(cfg);
        if (!format.ok() || !cfg.enabled()) {
            return format;
        }
        if (cfg.mockEnabled()) {
            return format;
        }
        return client.selfCheck(cfg);
    }

    public Map<String, Object> selfCheckCampus(Long orgId, Long campusId) {
        Long cid = normalizeCampus(campusId);
        AlipayConfig cfg = config(orgId, cid);
        CheckResult result = selfCheck(cfg);
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("campusId", cid);
        view.put("campusName", campusLabel(orgId, cid));
        view.put("configured", row(orgId, cid) != null);
        view.put("enabled", cfg.enabled());
        view.put("ready", cfg.ready());
        view.put("ok", result.ok());
        view.put("message", result.message());
        return view;
    }

    /** 纯格式自检（不发外网） */
    public CheckResult formatCheck(AlipayConfig cfg) {
        if (!cfg.enabled()) {
            return new CheckResult(true, "未启用，无需自检");
        }
        if (!notBlank(cfg.appId())) {
            return new CheckResult(false, "支付宝应用 AppID 为必填");
        }
        if (!notBlank(cfg.privateKey())) {
            return new CheckResult(false, "支付宝应用私钥为必填");
        }
        if (cfg.secretKeyMissing()) {
            return new CheckResult(false, "服务端未配置 APP_SECRET_KEY，无法解密已保存的应用私钥");
        }
        PrivateKey key = PayConfigService.parsePrivateKey(cfg.privateKey());
        if (key == null) {
            return new CheckResult(false, "应用私钥格式不正确（需 RSA2 应用私钥 PKCS#8，可带或不带 PEM 头）");
        }
        if (!notBlank(cfg.publicKey())) {
            return new CheckResult(false, "支付宝公钥为必填（回调验签依赖它）");
        }
        if (PayConfigService.parsePublicKey(cfg.publicKey()) == null) {
            return new CheckResult(false, "支付宝公钥格式不正确（需 RSA2 公钥，可带或不带 PEM 头）");
        }
        String notify = cfg.effectiveNotifyUrl();
        if (!notBlank(notify) || !notify.startsWith("http")) {
            return new CheckResult(false, "支付回调地址必须是 http(s) 开头的完整公网地址");
        }
        return new CheckResult(true, cfg.mockEnabled()
                ? "模拟模式：格式校验通过（不发起真实请求）" : "格式校验通过");
    }

    /** 供 PayConfigService.channels 汇总判断 */
    public boolean anyReady(Long orgId) {
        for (PayAlipayConfig row : configMapper.selectList(new LambdaQueryWrapper<PayAlipayConfig>()
                .eq(PayAlipayConfig::getOrgId, orgId).eq(PayAlipayConfig::getEnabled, "1"))) {
            if (config(orgId, row.getCampusId()).payReady()) {
                return true;
            }
        }
        return false;
    }

    // ==================== 加解密 ====================

    private String readSecret(String raw) {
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
            log.warn("alipay secret decrypt failed");
            return null;
        }
    }

    private String encrypt(String plain) {
        byte[] master = masterKey();
        if (master == null) {
            throw new BizException(400, "服务端未配置 APP_SECRET_KEY，暂不能保存支付宝密钥");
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
            throw new BizException(500, "支付宝密钥加密失败");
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

    // ==================== 小工具 ====================

    private PayAlipayConfig row(Long orgId, Long campusId) {
        try {
            return configMapper.selectOne(new LambdaQueryWrapper<PayAlipayConfig>()
                    .eq(PayAlipayConfig::getOrgId, orgId)
                    .eq(PayAlipayConfig::getCampusId, normalizeCampus(campusId))
                    .last("limit 1"));
        } catch (Exception e) {
            log.debug("pay alipay config lookup failed: {}", e.getMessage());
            return null;
        }
    }

    /** 校区展示名：0 是机构级兜底（未分校区），真实校区查 sys_campus，查不到回退 id */
    public String campusLabel(Long orgId, Long campusId) {
        Long cid = normalizeCampus(campusId);
        if (cid == HQ_CAMPUS_ID) {
            return "未分校区";
        }
        try {
            Campus campus = campusMapper.selectById(cid);
            if (campus != null && campus.getName() != null && !campus.getName().isBlank()) {
                return campus.getName();
            }
        } catch (Exception e) {
            log.debug("alipay campus label lookup failed: {}", e.getMessage());
        }
        return "校区#" + cid;
    }

    /**
     * 由应用私钥推导应用公钥（X.509 SPKI 的 Base64，无 PEM 头）。
     * 支付宝开放平台上传「应用公钥」时用的就是这个格式，方便用户直接复制，避免把支付宝公钥传错。
     */
    private String deriveAppPublicKey(String privateKeyPem) {
        if (!notBlank(privateKeyPem)) {
            return "";
        }
        PrivateKey privateKey = PayConfigService.parsePrivateKey(privateKeyPem);
        if (privateKey instanceof java.security.interfaces.RSAPrivateCrtKey rsa) {
            try {
                java.security.interfaces.RSAPublicKey publicKey = (java.security.interfaces.RSAPublicKey)
                        java.security.KeyFactory.getInstance("RSA").generatePublic(
                                new java.security.spec.RSAPublicKeySpec(rsa.getModulus(), rsa.getPublicExponent()));
                return Base64.getEncoder().encodeToString(publicKey.getEncoded());
            } catch (Exception e) {
                log.debug("alipay app public key derive failed: {}", e.getMessage());
            }
        }
        return "";
    }

    /**
     * 机构真实总部校区：优先名为「总部」的启用校区，否则取默认启用校区（排序最靠前）；
     * 机构还没有真实校区时返回 null（由调用方退回 campus_id=0 的机构级兜底配置）。
     */
    public Long headquartersCampusId(Long orgId) {
        try {
            List<Campus> campuses = campusMapper.selectList(new LambdaQueryWrapper<Campus>()
                    .eq(Campus::getOrgId, orgId)
                    .eq(Campus::getStatus, "ACTIVE")
                    .orderByAsc(Campus::getSortNo)
                    .orderByAsc(Campus::getId));
            if (campuses.isEmpty()) {
                return null;
            }
            for (Campus campus : campuses) {
                if (campus.getName() != null && "总部".equals(campus.getName().trim())) {
                    return campus.getId();
                }
            }
            return campuses.get(0).getId();
        } catch (Exception e) {
            log.debug("alipay headquarters campus lookup failed: {}", e.getMessage());
            return null;
        }
    }

    public static long normalizeCampus(Long campusId) {
        return campusId == null || campusId < 0 ? HQ_CAMPUS_ID : campusId;
    }

    /** 对外访问根地址（不带结尾斜杠），用于拼二维码短链等 */
    public String publicBaseUrl() {
        return trimSlash(publicBaseUrl);
    }

    private long parseCampus(Object raw) {
        try {
            long value = Long.parseLong(String.valueOf(raw).trim());
            return value < 0 ? HQ_CAMPUS_ID : value;
        } catch (Exception e) {
            return HQ_CAMPUS_ID;
        }
    }

    private boolean localProfile() {
        return Arrays.stream(environment.getActiveProfiles())
                .anyMatch(p -> "h2".equalsIgnoreCase(p) || "local".equalsIgnoreCase(p) || "dev".equalsIgnoreCase(p));
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    private static String value(String raw) {
        return raw == null ? "" : raw.trim();
    }

    private static String trimSlash(String url) {
        if (url == null) {
            return "";
        }
        String result = url.trim();
        while (result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }

    private static String str(Object raw) {
        return raw == null ? "" : String.valueOf(raw).trim();
    }

    private boolean bool(Object raw) {
        if (raw instanceof Boolean value) {
            return value;
        }
        String text = raw == null ? "" : String.valueOf(raw).trim();
        return "1".equals(text) || "true".equalsIgnoreCase(text) || "on".equalsIgnoreCase(text);
    }

    private boolean boolValue(String raw, boolean fallback) {
        if (!notBlank(raw)) {
            return fallback;
        }
        return "1".equals(raw.trim()) || "true".equalsIgnoreCase(raw.trim());
    }

    private boolean boolOrKeep(Object raw, String current, boolean fallback) {
        if (raw == null) {
            return boolValue(current, fallback);
        }
        return bool(raw);
    }

    private String cronValue(String raw) {
        if (!notBlank(raw)) {
            return DEFAULT_RECONCILE_CRON;
        }
        String text = raw.trim();
        if (text.matches("\\S+\\s+\\S+\\s+\\S+\\s+\\S+\\s+\\S+\\s+\\S+")) {
            return text;
        }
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
        String tail = secret.replaceAll("[^A-Za-z0-9]", "");
        tail = tail.length() <= 4 ? tail : tail.substring(tail.length() - 4);
        return "****" + tail;
    }

    // 自检需要发一次真实请求；用 setter 注入避免与客户端形成构造器循环依赖
    private AlipayClient client;

    @org.springframework.beans.factory.annotation.Autowired
    public void setClient(AlipayClient client) {
        this.client = client;
    }
}
