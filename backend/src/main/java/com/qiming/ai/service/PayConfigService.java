package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.entity.Campus;
import com.qiming.ai.entity.PayCampusConfig;
import com.qiming.ai.mapper.CampusMapper;
import com.qiming.ai.mapper.PayCampusConfigMapper;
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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 校区级微信支付 APIv3 配置（规格 1.2，共 14 项）。
 *
 * <p>每个校区独立一套商户号 / 证书 / 密钥，落在 {@code pay_campus_config}，
 * 唯一键 {@code (org_id, campus_id)}；每个真实校区一套，{@code campus_id = 0} 仅作机构级兜底（未分校区），
 * 启动迁移会把历史 0 配置搬到名为「总部」的真实校区。
 * 私钥与 APIv3 密钥「只写不读」：入库前用 AES-GCM 加密（主密钥来自环境变量
 * {@code APP_SECRET_KEY}），接口只回显掩码与是否已配置。</p>
 *
 * <p>该校区没有配置或未启用时 {@link #requireOnlinePay} 返回 400 {@code PAY_DISABLED}，
 * 线下收款不受影响。环境变量注入只对总部（campus_id=0）生效，避免所有校区共用同一把密钥。</p>
 *
 * <p>本地 h2 profile 可打开 {@code pay.mock.enabled} 走模拟支付；该开关在非本地
 * profile 下恒为 false，生产包即使配置被误改也不会生效。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PayConfigService {

    /** 历史机构级配置键：仅用于迁移说明，新配置落在 pay_campus_config */
    public static final String KEY_ENABLED = "pay.wechat.enabled";
    public static final String KEY_APP_ID = "pay.wechat.appId";
    public static final String KEY_MCH_ID = "pay.wechat.mchId";
    public static final String KEY_SERIAL_NO = "pay.wechat.serialNo";
    public static final String KEY_PRIVATE_KEY = "pay.wechat.privateKey";
    public static final String KEY_API_V3_KEY = "pay.wechat.apiV3Key";
    public static final String KEY_PLATFORM_CERT = "pay.wechat.platformCert";
    public static final String KEY_PUBLIC_KEY_ID = "pay.wechat.publicKeyId";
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
    /** 总部校区的固定标识 */
    public static final long HQ_CAMPUS_ID = 0L;

    private static final String CIPHER_PREFIX = "ENC1:";
    /** 只在本地 / 测试 profile 使用的开发主密钥，生产必须配 APP_SECRET_KEY */
    private static final String DEV_MASTER_KEY = "qiming-local-pay-dev-master-key";

    private final PayCampusConfigMapper configMapper;
    private final CampusMapper campusMapper;
    private final Environment environment;

    /** 14 项配置 + 本地模拟开关；密钥字段只存在于服务端内存，不进入任何 view */
    public record PayConfig(Long orgId, Long campusId, boolean enabled, String appId, String mchId, String serialNo,
                            String privateKey, String apiV3Key, String platformCert, String publicKeyId,
                            String notifyUrl, String refundNotifyUrl, String h5Domain, String brandName,
                            boolean reconcileEnabled, String reconcileCron, boolean offlineEnabled,
                            boolean mockEnabled, boolean privateKeyFromEnv, boolean apiV3KeyFromEnv,
                            boolean platformCertFromEnv, boolean secretKeyMissing) {

        /** 下单 / 退款 / 回调验签所需的最小配置；回调地址是微信下单必填项（本地 mock 除外） */
        public boolean ready() {
            return enabled && notBlank(mchId) && notBlank(serialNo) && notBlank(privateKey)
                    && notBlank(apiV3Key) && (notBlank(notifyUrl) || mockEnabled) && !secretKeyMissing;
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

    /** 兼容旧调用：未指定校区时按总部处理 */
    public PayConfig config(Long orgId) {
        return config(orgId, HQ_CAMPUS_ID);
    }

    public PayConfig config(Long orgId, Long campusId) {
        Long cid = normalizeCampus(campusId);
        PayCampusConfig row = row(orgId, cid);
        // 环境变量只对总部生效：多校区必须各用各的商户密钥
        boolean envAllowed = cid == HQ_CAMPUS_ID;
        String envPrivateKey = envAllowed ? envValue("PAY_WECHAT_PRIVATE_KEY", "PAY_WECHAT_PRIVATE_KEY_PATH") : null;
        String envApiV3Key = envAllowed ? envValue("PAY_WECHAT_API_V3_KEY", null) : null;
        String envPlatformCert = envAllowed ? envValue("PAY_WECHAT_PLATFORM_CERT", "PAY_WECHAT_PLATFORM_CERT_PATH") : null;
        String envPublicKeyId = envAllowed ? envValue("PAY_WECHAT_PUBLIC_KEY_ID", null) : null;
        String storedPrivateKey = row == null ? "" : row.getPrivateKey();
        String storedApiV3Key = row == null ? "" : row.getApiV3Key();
        String rawPrivateKey = notBlank(envPrivateKey) ? envPrivateKey : readSecret(storedPrivateKey);
        String rawApiV3Key = notBlank(envApiV3Key) ? envApiV3Key : readSecret(storedApiV3Key);
        String rawPlatformCert = notBlank(envPlatformCert) ? envPlatformCert : value(row == null ? null : row.getPlatformCert());
        boolean secretMissing = (notBlank(storedPrivateKey) && rawPrivateKey == null)
                || (notBlank(storedApiV3Key) && rawApiV3Key == null);
        return new PayConfig(
                orgId,
                cid,
                boolValue(row == null ? null : row.getEnabled(), false),
                blankToNull(envAllowed ? envValue("PAY_WECHAT_APP_ID", null) : null, value(row == null ? null : row.getAppId())),
                blankToNull(envAllowed ? envValue("PAY_WECHAT_MCH_ID", null) : null, value(row == null ? null : row.getMchId())),
                blankToNull(envAllowed ? envValue("PAY_WECHAT_SERIAL_NO", null) : null, value(row == null ? null : row.getSerialNo())),
                rawPrivateKey,
                rawApiV3Key,
                rawPlatformCert,
                blankToNull(envPublicKeyId, value(row == null ? null : row.getPublicKeyId())),
                blankToNull(envAllowed ? envValue("PAY_WECHAT_NOTIFY_URL", null) : null, value(row == null ? null : row.getNotifyUrl())),
                blankToNull(envAllowed ? envValue("PAY_WECHAT_REFUND_NOTIFY_URL", null) : null, value(row == null ? null : row.getRefundNotifyUrl())),
                value(row == null ? null : row.getH5Domain()),
                value(row == null ? null : row.getBrandName()),
                boolValue(row == null ? null : row.getReconcileEnabled(), true),
                cronValue(value(row == null ? null : row.getReconcileCron())),
                boolValue(row == null ? null : row.getOfflineEnabled(), true),
                localProfile() && boolValue(row == null ? null : row.getMockEnabled(), false),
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
        return view(orgId, HQ_CAMPUS_ID);
    }

    public Map<String, Object> view(Long orgId, Long campusId) {
        Long cid = normalizeCampus(campusId);
        PayCampusConfig row = row(orgId, cid);
        PayConfig cfg = config(orgId, cid);
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("campusId", cid);
        view.put("campusName", campusLabel(orgId, cid));
        view.put("configured", row != null);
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
        view.put("publicKeyId", cfg.publicKeyId() == null ? "" : cfg.publicKeyId());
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
        if (row == null) {
            view.put("tip", "该校区尚未配置商户号，在线支付已关闭；线下收款不受影响");
        }
        return view;
    }

    /**
     * 前端可选支付方式：只下发能不能用，不含任何密钥。
     * 传 campusId 按该校区判断；不传则取所有已启用校区的并集（商城列表页用）。
     */
    public Map<String, Object> channels(Long orgId) {
        return channels(orgId, null);
    }

    public Map<String, Object> channels(Long orgId, Long campusId) {
        boolean wechat;
        boolean h5;
        boolean offline;
        boolean mock;
        boolean alipay;
        boolean alipayMock;
        String brandName;
        if (campusId != null) {
            PayConfig cfg = config(orgId, campusId);
            wechat = cfg.wechatReady();
            h5 = wechat && notBlank(cfg.h5Domain());
            offline = cfg.offlineEnabled();
            mock = cfg.mockEnabled();
            alipay = alipayConfigService.onlineReady(orgId, campusId);
            alipayMock = alipay && alipayConfigService.mockEnabled(orgId, campusId);
            brandName = cfg.brandName();
        } else {
            List<PayCampusConfig> rows = enabledRows(orgId);
            wechat = false;
            h5 = false;
            offline = false;
            mock = false;
            brandName = "";
            for (PayCampusConfig row : rows) {
                PayConfig cfg = config(orgId, row.getCampusId());
                wechat = wechat || cfg.wechatReady();
                h5 = h5 || (cfg.wechatReady() && notBlank(cfg.h5Domain()));
                offline = offline || cfg.offlineEnabled();
                mock = mock || cfg.mockEnabled();
                if (!notBlank(brandName)) {
                    brandName = cfg.brandName();
                }
            }
            if (rows.isEmpty()) {
                // 还没配置任何校区时按总部默认值展示（线下收款默认开启）
                PayConfig cfg = config(orgId, HQ_CAMPUS_ID);
                wechat = cfg.wechatReady();
                h5 = wechat && notBlank(cfg.h5Domain());
                offline = cfg.offlineEnabled();
                mock = cfg.mockEnabled();
                brandName = cfg.brandName();
            }
            alipay = alipayConfigService.anyReady(orgId);
            alipayMock = alipay && alipayConfigService.hasMockEnabled(orgId);
        }
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("wechat", wechat);
        view.put("wechatJsapi", wechat);
        view.put("wechatH5", h5);
        view.put("wechatNative", wechat);
        view.put("alipay", alipay);
        view.put("alipayNative", alipay);
        view.put("alipayH5", alipay);
        view.put("offline", offline);
        view.put("mock", mock || alipayMock);
        view.put("brandName", brandName);
        view.put("brandNameText", notBlank(brandName) ? brandName : "校区收费");
        view.put("disabledTip", (wechat || alipay) ? null : "该校区在线支付未开通，请联系校区");
        return view;
    }

    /**
     * 支付是否可用：该校区未配置 → PAY_DISABLED；配置了但自检不过 → PAY_MISCONFIGURED。
     * 由下单入口调用，保证「入口在、点了 500」不会出现。
     */
    public void requireOnlinePay(Long orgId) {
        requireOnlinePay(orgId, HQ_CAMPUS_ID);
    }

    public void requireOnlinePay(Long orgId, Long campusId) {
        Long cid = normalizeCampus(campusId);
        PayConfig cfg = config(orgId, cid);
        String label = campusLabel(orgId, cid);
        if (!cfg.enabled()) {
            throw new BizException(400, "PAY_DISABLED " + label + "在线支付未开通，请联系校区");
        }
        if (!cfg.ready()) {
            throw new BizException(400, "PAY_DISABLED " + label + "在线支付未配置完整，请联系校区");
        }
        CheckResult check = formatCheck(cfg);
        if (!check.ok()) {
            throw new BizException(400, "PAY_MISCONFIGURED " + check.message());
        }
    }

    public boolean onlineReady(Long orgId) {
        return onlineReady(orgId, HQ_CAMPUS_ID);
    }

    public boolean onlineReady(Long orgId, Long campusId) {
        return config(orgId, campusId).wechatReady();
    }

    public boolean mockEnabled(Long orgId) {
        return mockEnabled(orgId, HQ_CAMPUS_ID);
    }

    public boolean mockEnabled(Long orgId, Long campusId) {
        return config(orgId, campusId).mockEnabled();
    }

    public boolean offlineEnabled(Long orgId) {
        return offlineEnabled(orgId, HQ_CAMPUS_ID);
    }

    public boolean offlineEnabled(Long orgId, Long campusId) {
        return config(orgId, campusId).offlineEnabled();
    }

    public boolean reconcileEnabled(Long orgId) {
        return reconcileEnabled(orgId, HQ_CAMPUS_ID);
    }

    public boolean reconcileEnabled(Long orgId, Long campusId) {
        return config(orgId, campusId).reconcileEnabled();
    }

    /**
     * 根据回调里的 mchid 找机构：未知单回调也要能落到某个机构的对账差异里
     */
    public Long findOrgByMchId(String mchId) {
        PayCampusConfig row = rowByMchId(mchId);
        return row == null ? null : row.getOrgId();
    }

    /** 根据 mchid 定位校区配置；找不到返回 null（回调直接拒绝） */
    public PayConfig findConfigByMchId(String mchId) {
        PayCampusConfig row = rowByMchId(mchId);
        return row == null ? null : config(row.getOrgId(), row.getCampusId());
    }

    private PayCampusConfig rowByMchId(String mchId) {
        if (!notBlank(mchId)) {
            return null;
        }
        try {
            return configMapper.selectOne(new LambdaQueryWrapper<PayCampusConfig>()
                    .eq(PayCampusConfig::getMchId, mchId.trim())
                    .eq(PayCampusConfig::getEnabled, "1")
                    .orderByAsc(PayCampusConfig::getId).last("limit 1"));
        } catch (Exception e) {
            log.debug("find campus config by mchId failed: {}", e.getMessage());
            return null;
        }
    }

    /**
     * 判断当前时间是否命中配置的日结 cron（只支持「分 时 日 月 周」中的分与时字段，
     * 数值 / * / 步长三种写法），供每分钟跑一次的日结任务使用。
     */
    public boolean cronDue(PayConfig cfg, java.time.LocalDateTime now) {
        String[] parts = (cfg.reconcileCron() == null ? DEFAULT_RECONCILE_CRON : cfg.reconcileCron()).trim().split("\\s+");
        if (parts.length < 6) {
            parts = DEFAULT_RECONCILE_CRON.split("\\s+");
        }
        return fieldMatches(parts[1], now.getMinute()) && fieldMatches(parts[2], now.getHour());
    }

    /** 日结重试窗口：计划时间起 windowMinutes 分钟内都允许自动重试（失败/账单未生成时补齐） */
    public boolean cronWindowDue(PayConfig cfg, java.time.LocalDateTime now, int windowMinutes) {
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

    /** 供日结 / 回调使用：所有已启用校区的配置（每校区一套商户号） */
    public List<PayConfig> enabledCampusConfigs() {
        List<PayConfig> list = new ArrayList<>();
        for (PayCampusConfig row : configMapper.selectList(new LambdaQueryWrapper<PayCampusConfig>()
                .eq(PayCampusConfig::getEnabled, "1")
                .orderByAsc(PayCampusConfig::getId))) {
            list.add(config(row.getOrgId(), row.getCampusId()));
        }
        return list;
    }

    /** 供日结任务：启用了自动对账的校区 */
    public List<PayConfig> reconcileCampusConfigs() {
        List<PayConfig> list = new ArrayList<>();
        for (PayCampusConfig row : configMapper.selectList(new LambdaQueryWrapper<PayCampusConfig>()
                .eq(PayCampusConfig::getEnabled, "1")
                .eq(PayCampusConfig::getReconcileEnabled, "1")
                .orderByAsc(PayCampusConfig::getId))) {
            list.add(config(row.getOrgId(), row.getCampusId()));
        }
        return list;
    }

    /** 某机构所有已启用校区 */
    public List<PayCampusConfig> enabledRows(Long orgId) {
        return configMapper.selectList(new LambdaQueryWrapper<PayCampusConfig>()
                .eq(PayCampusConfig::getOrgId, orgId)
                .eq(PayCampusConfig::getEnabled, "1")
                .orderByAsc(PayCampusConfig::getCampusId));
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
            log.debug("campus label lookup failed: {}", e.getMessage());
        }
        return "校区#" + cid;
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
            log.debug("headquarters campus lookup failed: {}", e.getMessage());
            return null;
        }
    }

    // ==================== 保存与自检 ====================

    /** 运维按钮：刷新微信支付平台证书 */
    public Map<String, Object> refreshPlatformCert(Long orgId) {
        return refreshPlatformCert(orgId, HQ_CAMPUS_ID);
    }

    public Map<String, Object> refreshPlatformCert(Long orgId, Long campusId) {
        Long cid = normalizeCampus(campusId);
        PayConfig cfg = config(orgId, cid);
        if (!cfg.enabled()) {
            throw new BizException(400, "请先启用并保存该校区微信支付配置");
        }
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("campusId", cid);
        view.put("campusName", campusLabel(orgId, cid));
        if (cfg.mockEnabled()) {
            view.put("refreshed", false);
            view.put("message", "模拟模式无需刷新平台证书");
            return view;
        }
        if (notBlank(cfg.publicKeyId())) {
            view.put("refreshed", false);
            view.put("message", "当前为微信支付公钥模式，无需刷新平台证书；请在商户平台「API 安全 → 微信支付公钥」下载 pub_key.pem 与公钥 ID 后粘贴保存");
            return view;
        }
        String pem = client.fetchPlatformCertificate(cfg);
        PayCampusConfig row = requireRow(orgId, cid);
        row.setPlatformCert(pem);
        row.setUpdatedAt(java.time.LocalDateTime.now());
        configMapper.updateById(row);
        view.put("refreshed", true);
        view.put("message", "平台证书已更新");
        view.put("selfCheck", formatCheck(config(orgId, cid)));
        return view;
    }

    /** 保存配置（默认总部） */
    public Map<String, Object> save(Long orgId, Map<String, Object> body) {
        Long campusId = body == null || body.get("campusId") == null
                ? HQ_CAMPUS_ID : parseCampus(body.get("campusId"));
        return save(orgId, campusId, body);
    }

    /**
     * 保存某校区配置。密钥留空 = 保持原值；clearXxx=true = 清空。
     * 保存时做格式自检：私钥必须能解析、APIv3 密钥必须 32 字节，不通过则强制关闭入口并回传原因（W2）。
     */
    public Map<String, Object> save(Long orgId, Long campusId, Map<String, Object> body) {
        if (body == null) {
            throw new BizException("请填写支付配置");
        }
        Long cid = normalizeCampus(campusId);
        PayCampusConfig row = row(orgId, cid);
        boolean created = row == null;
        if (created) {
            row = new PayCampusConfig();
            row.setOrgId(orgId);
            row.setCampusId(cid);
            row.setCreatedAt(java.time.LocalDateTime.now());
        }
        boolean enabled = bool(body.get("enabled"));
        row.setEnabled(enabled ? "1" : "0");
        row.setAppId(str(body.get("appId")));
        row.setMchId(str(body.get("mchId")));
        row.setSerialNo(str(body.get("serialNo")));
        row.setPublicKeyId(str(body.get("publicKeyId")));
        row.setNotifyUrl(str(body.get("notifyUrl")));
        row.setRefundNotifyUrl(str(body.get("refundNotifyUrl")));
        row.setH5Domain(str(body.get("h5Domain")));
        row.setBrandName(str(body.get("brandName")));
        row.setReconcileEnabled(boolOrKeep(body.get("reconcileEnabled"), row.getReconcileEnabled(), true) ? "1" : "0");
        row.setReconcileCron(cronValue(str(body.get("reconcileCron"))));
        row.setOfflineEnabled(boolOrKeep(body.get("offlineEnabled"), row.getOfflineEnabled(), true) ? "1" : "0");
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
        if (bool(body.get("clearApiV3Key"))) {
            row.setApiV3Key("");
        } else if (notBlank(str(body.get("apiV3Key")))) {
            row.setApiV3Key(encrypt(str(body.get("apiV3Key")).trim()));
        } else if (created) {
            row.setApiV3Key("");
        }
        String cert = str(body.get("platformCert"));
        if (bool(body.get("clearPlatformCert"))) {
            row.setPlatformCert("");
        } else if (notBlank(cert)) {
            row.setPlatformCert(cert.trim());
        } else if (created) {
            row.setPlatformCert("");
        }
        row.setUpdatedAt(java.time.LocalDateTime.now());
        if (created) {
            configMapper.insert(row);
        } else {
            configMapper.updateById(row);
        }
        PayConfig cfg = config(orgId, cid);
        CheckResult check = selfCheck(cfg);
        if (enabled && !check.ok()) {
            // 自检失败：配置已保存但入口强制关闭，避免「配置错了还能点支付」
            row.setEnabled("0");
            row.setUpdatedAt(java.time.LocalDateTime.now());
            configMapper.updateById(row);
            log.warn("pay config self-check failed org={} campus={}: {}", orgId, cid, check.message());
        }
        Map<String, Object> view = view(orgId, cid);
        view.put("selfCheck", check);
        return view;
    }

    /**
     * 从总部复制配置到当前校区（密钥连同密文一起复制，不在页面回显）。
     * 总部未配置时拒绝；复制后同样跑一次自检，不通过则强制关闭入口。
     */
    public Map<String, Object> copyFromHq(Long orgId, Long campusId) {
        Long cid = normalizeCampus(campusId);
        Long hqCampusId = headquartersCampusId(orgId);
        if (cid == HQ_CAMPUS_ID || (hqCampusId != null && hqCampusId.equals(cid))) {
            throw new BizException(400, "总部校区配置无需复制");
        }
        // 复制源：优先真实总部校区的配置；还没有真实校区时退回机构级（campus_id=0）兜底配置
        PayCampusConfig hq = hqCampusId == null ? null : row(orgId, hqCampusId);
        if (hq == null) {
            hq = row(orgId, HQ_CAMPUS_ID);
        }
        if (hq == null) {
            throw new BizException(400, "总部尚未配置支付参数，无法复制");
        }
        PayCampusConfig row = row(orgId, cid);
        boolean created = row == null;
        if (created) {
            row = new PayCampusConfig();
            row.setOrgId(orgId);
            row.setCampusId(cid);
            row.setCreatedAt(java.time.LocalDateTime.now());
        }
        row.setEnabled(hq.getEnabled());
        row.setAppId(hq.getAppId());
        row.setMchId(hq.getMchId());
        row.setSerialNo(hq.getSerialNo());
        row.setPrivateKey(hq.getPrivateKey());
        row.setApiV3Key(hq.getApiV3Key());
        row.setPlatformCert(hq.getPlatformCert());
        row.setPublicKeyId(hq.getPublicKeyId());
        row.setNotifyUrl(hq.getNotifyUrl());
        row.setRefundNotifyUrl(hq.getRefundNotifyUrl());
        row.setH5Domain(hq.getH5Domain());
        row.setBrandName(hq.getBrandName());
        row.setReconcileEnabled(hq.getReconcileEnabled());
        row.setReconcileCron(hq.getReconcileCron());
        row.setOfflineEnabled(hq.getOfflineEnabled());
        row.setMockEnabled(hq.getMockEnabled());
        row.setUpdatedAt(java.time.LocalDateTime.now());
        if (created) {
            configMapper.insert(row);
        } else {
            configMapper.updateById(row);
        }
        PayConfig cfg = config(orgId, cid);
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

    /** 逐校区自检按钮：不保存、不修改配置，只回传该校区当前是否可用 */
    public Map<String, Object> selfCheckCampus(Long orgId, Long campusId) {
        Long cid = normalizeCampus(campusId);
        PayConfig cfg = config(orgId, cid);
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
            return new CheckResult(false, "微信支付公钥 / 平台证书格式不正确");
        }
        if (notBlank(cfg.publicKeyId())) {
            if (!notBlank(cfg.platformCert())) {
                return new CheckResult(false, "已填写微信支付公钥 ID，但未粘贴微信支付公钥（pub_key.pem）");
            }
            if (cfg.platformCert().contains("BEGIN CERTIFICATE")) {
                return new CheckResult(false, "微信支付公钥模式下请粘贴 pub_key.pem 公钥内容（BEGIN PUBLIC KEY），不要粘贴平台证书");
            }
        }
        if (!notBlank(cfg.serialNo())) {
            return new CheckResult(false, "商户证书序列号未填写");
        }
        if (!cfg.mockEnabled() && !notBlank(cfg.notifyUrl())) {
            return new CheckResult(false, "支付回调地址未填写（微信支付下单必填）");
        }
        if (notBlank(cfg.notifyUrl()) && !cfg.notifyUrl().trim().startsWith("http")) {
            return new CheckResult(false, "支付回调地址必须是 http(s) 开头的完整公网地址");
        }
        return new CheckResult(true, cfg.mockEnabled()
                ? "模拟模式：格式校验通过（不发起真实请求）" : "格式校验通过");
    }

    // ==================== 密钥加解密 ====================

    /**
     * 读取密文：未加密的历史明文原样返回（迁移兼容），解密失败返回 null 并告警
     */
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
            log.warn("pay secret decrypt failed");
            return null;
        }
    }

    private String encrypt(String plain) {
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

    private PayCampusConfig row(Long orgId, Long campusId) {
        try {
            return configMapper.selectOne(new LambdaQueryWrapper<PayCampusConfig>()
                    .eq(PayCampusConfig::getOrgId, orgId)
                    .eq(PayCampusConfig::getCampusId, normalizeCampus(campusId))
                    .last("limit 1"));
        } catch (Exception e) {
            log.debug("pay campus config lookup failed: {}", e.getMessage());
            return null;
        }
    }

    private PayCampusConfig requireRow(Long orgId, Long campusId) {
        PayCampusConfig row = row(orgId, campusId);
        if (row == null) {
            throw new BizException(400, "该校区尚未保存支付配置");
        }
        return row;
    }

    public static long normalizeCampus(Long campusId) {
        return campusId == null || campusId < 0 ? HQ_CAMPUS_ID : campusId;
    }

    private static long parseCampus(Object raw) {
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

    private static String value(String raw) {
        return raw == null ? "" : raw.trim();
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

    // 自检需要发一次真实请求；这里用 setter 注入避免与客户端形成构造器循环依赖
    private WechatPayV3Client client;
    private AlipayConfigService alipayConfigService;

    @org.springframework.beans.factory.annotation.Autowired
    public void setClient(WechatPayV3Client client) {
        this.client = client;
    }

    @org.springframework.beans.factory.annotation.Autowired
    public void setAlipayConfigService(AlipayConfigService alipayConfigService) {
        this.alipayConfigService = alipayConfigService;
    }
}
