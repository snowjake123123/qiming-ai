package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.entity.OrgSetting;
import com.qiming.ai.mapper.OrgSettingMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 机构级设置读写。未配置时使用默认值，保证老机构升级后行为不变。
 */
@Service
@RequiredArgsConstructor
public class SettingService {

    public static final String KEY_CLAIM_DAILY_LIMIT = "lead_claim_daily_limit";
    public static final String KEY_RELEASE_COOLDOWN_DAYS = "lead_release_cooldown_days";
    public static final String KEY_REFERRAL_REWARD_HOURS = "referral_reward_hours";
    public static final String KEY_REFERRAL_REWARD_AMOUNT = "referral_reward_amount";
    /** 沉睡客户：多少天未跟进且未成交算沉睡 */
    public static final String KEY_DORMANT_INACTIVE_DAYS = "dormant_inactive_days";
    /** 沉睡客户：试听后多少天未转化算沉睡 */
    public static final String KEY_DORMANT_TRIAL_DAYS = "dormant_trial_days";
    /** 沉睡超过多少天自动回收到公海，0 表示不回收 */
    public static final String KEY_DORMANT_RECYCLE_DAYS = "dormant_recycle_days";
    /** 唤醒时自动发企微 */
    public static final String KEY_WAKE_WECOM_ENABLED = "wake_wecom_enabled";
    /** 唤醒时自动发短信 */
    public static final String KEY_WAKE_SMS_ENABLED = "wake_sms_enabled";
    /** 考勤规则：迟到超过多少分钟算异常 */
    public static final String KEY_ATTENDANCE_LATE_TOLERANCE = "attendance_late_tolerance_minutes";
    /** 考勤规则：缺勤且未请假是否生成提醒待办 */
    public static final String KEY_ATTENDANCE_ABSENT_NOTICE = "attendance_absent_notice_enabled";
    /** 考勤规则：每日异常扫描时间，HH:mm */
    public static final String KEY_ATTENDANCE_SCAN_HOUR = "attendance_scan_hour";
    /** 登录方式开关：企业微信登录，默认关闭 */
    public static final String KEY_LOGIN_WECOM_ENABLED = "login_wecom_enabled";
    /** 登录方式开关：微信登录，默认关闭 */
    public static final String KEY_LOGIN_WECHAT_ENABLED = "login_wechat_enabled";
    /** PC 微信扫码登录：微信开放平台网站应用 AppID / AppSecret（可选） */
    public static final String KEY_LOGIN_WECHAT_OPEN_APP_ID = "login_wechat_open_app_id";
    public static final String KEY_LOGIN_WECHAT_OPEN_APP_SECRET = "login_wechat_open_app_secret";

    public static final int DEFAULT_CLAIM_DAILY_LIMIT = 10;
    public static final int DEFAULT_RELEASE_COOLDOWN_DAYS = 7;
    public static final int DEFAULT_REFERRAL_REWARD_HOURS = 4;
    public static final BigDecimal DEFAULT_REFERRAL_REWARD_AMOUNT = new BigDecimal("200");
    public static final int DEFAULT_DORMANT_INACTIVE_DAYS = 30;
    public static final int DEFAULT_DORMANT_TRIAL_DAYS = 14;
    public static final int DEFAULT_DORMANT_RECYCLE_DAYS = 0;
    public static final int DEFAULT_ATTENDANCE_LATE_TOLERANCE = 15;
    public static final boolean DEFAULT_ATTENDANCE_ABSENT_NOTICE = true;
    public static final String DEFAULT_ATTENDANCE_SCAN_HOUR = "20:30";

    private final OrgSettingMapper settingMapper;
    private final JdbcTemplate jdbcTemplate;

    /**
     * 支付配置按 mchid 反查机构等运维查询直接走 SQL，不额外建 Mapper
     */
    public List<Map<String, Object>> queryForList(String sql, Object... args) {
        return jdbcTemplate.queryForList(sql, args);
    }

    public int claimDailyLimit(Long orgId) {
        return intValue(KEY_CLAIM_DAILY_LIMIT, orgId, DEFAULT_CLAIM_DAILY_LIMIT);
    }

    /**
     * 转介绍默认奖励课时：新发起推荐时带出，校长发放时可改
     */
    public int referralRewardHours(Long orgId) {
        return intValue(KEY_REFERRAL_REWARD_HOURS, orgId, DEFAULT_REFERRAL_REWARD_HOURS);
    }

    /**
     * 转介绍默认礼金：现金奖励发放时带出
     */
    public BigDecimal referralRewardAmount(Long orgId) {
        String raw = get(orgId, KEY_REFERRAL_REWARD_AMOUNT);
        if (raw == null || raw.isBlank()) {
            return DEFAULT_REFERRAL_REWARD_AMOUNT;
        }
        try {
            return new BigDecimal(raw.trim());
        } catch (Exception e) {
            return DEFAULT_REFERRAL_REWARD_AMOUNT;
        }
    }

    /**
     * 释放后同一顾问多少天内不能再次认领同一客户；0 表示永久不能再认领
     */
    public int releaseCooldownDays(Long orgId) {
        return intValue(KEY_RELEASE_COOLDOWN_DAYS, orgId, DEFAULT_RELEASE_COOLDOWN_DAYS);
    }

    /**
     * 长期未跟进且未成交，超过多少天算沉睡客户
     */
    public int dormantInactiveDays(Long orgId) {
        return intValue(KEY_DORMANT_INACTIVE_DAYS, orgId, DEFAULT_DORMANT_INACTIVE_DAYS);
    }

    /**
     * 试听完超过多少天还没转化，算沉睡客户
     */
    public int dormantTrialDays(Long orgId) {
        return intValue(KEY_DORMANT_TRIAL_DAYS, orgId, DEFAULT_DORMANT_TRIAL_DAYS);
    }

    /**
     * 沉睡超过多少天自动回收到公海；0 表示只提醒不回收
     */
    public int dormantRecycleDays(Long orgId) {
        return intValue(KEY_DORMANT_RECYCLE_DAYS, orgId, DEFAULT_DORMANT_RECYCLE_DAYS);
    }

    public boolean wakeWecomEnabled(Long orgId) {
        return boolValue(KEY_WAKE_WECOM_ENABLED, orgId, false);
    }

    public boolean wakeSmsEnabled(Long orgId) {
        return boolValue(KEY_WAKE_SMS_ENABLED, orgId, false);
    }

    /** 企业微信登录开关：默认关闭，关闭时登录页不展示入口 */
    public boolean wecomLoginEnabled(Long orgId) {
        return boolValue(KEY_LOGIN_WECOM_ENABLED, orgId, false);
    }

    /** 微信登录开关：默认关闭，关闭时登录页不展示入口 */
    public boolean wechatLoginEnabled(Long orgId) {
        return boolValue(KEY_LOGIN_WECHAT_ENABLED, orgId, false);
    }

    /** PC 微信扫码：开放平台网站应用 AppID */
    public String wechatOpenAppId(Long orgId) {
        String value = get(orgId, KEY_LOGIN_WECHAT_OPEN_APP_ID);
        return value == null ? "" : value.trim();
    }

    /** PC 微信扫码：开放平台网站应用 AppSecret */
    public String wechatOpenAppSecret(Long orgId) {
        String value = get(orgId, KEY_LOGIN_WECHAT_OPEN_APP_SECRET);
        return value == null ? "" : value.trim();
    }

    public void saveWechatOpenConfig(Long orgId, String appId, String appSecret) {
        if (appId != null) {
            put(orgId, KEY_LOGIN_WECHAT_OPEN_APP_ID, appId.trim());
            if (appId.isBlank()) {
                // 清空 AppID 时同步清空 Secret，避免残留无效凭据
                put(orgId, KEY_LOGIN_WECHAT_OPEN_APP_SECRET, "");
                return;
            }
        }
        if (appSecret != null && !appSecret.isBlank() && !appSecret.contains("****")) {
            put(orgId, KEY_LOGIN_WECHAT_OPEN_APP_SECRET, appSecret.trim());
        }
    }

    /** 保存登录方式开关，返回最新生效值 */
    public Map<String, Object> saveLoginConfig(Long orgId, boolean wecomEnabled, boolean wechatEnabled) {
        put(orgId, KEY_LOGIN_WECOM_ENABLED, wecomEnabled ? "1" : "0");
        put(orgId, KEY_LOGIN_WECHAT_ENABLED, wechatEnabled ? "1" : "0");
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("wecomLoginEnabled", wecomLoginEnabled(orgId));
        view.put("wechatLoginEnabled", wechatLoginEnabled(orgId));
        return view;
    }

    /**
     * 迟到多少分钟以上算异常：点名提示与异常扫描共用这一口径
     */
    public int attendanceLateToleranceMinutes(Long orgId) {
        return intValue(KEY_ATTENDANCE_LATE_TOLERANCE, orgId, DEFAULT_ATTENDANCE_LATE_TOLERANCE);
    }

    /**
     * 缺勤且没有请假记录时是否生成提醒待办；关掉后只统计异常不打扰老师
     */
    public boolean attendanceAbsentNoticeEnabled(Long orgId) {
        return boolValue(KEY_ATTENDANCE_ABSENT_NOTICE, orgId, DEFAULT_ATTENDANCE_ABSENT_NOTICE);
    }

    /**
     * 每日异常扫描时间 HH:mm；配置损坏时回落到默认 20:30
     */
    public String attendanceScanTime(Long orgId) {
        return timeOfDay(get(orgId, KEY_ATTENDANCE_SCAN_HOUR), DEFAULT_ATTENDANCE_SCAN_HOUR);
    }

    public Map<String, Object> view(Long orgId) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("claimDailyLimit", claimDailyLimit(orgId));
        view.put("releaseCooldownDays", releaseCooldownDays(orgId));
        view.put("referralRewardHours", referralRewardHours(orgId));
        view.put("referralRewardAmount", referralRewardAmount(orgId));
        view.put("dormantInactiveDays", dormantInactiveDays(orgId));
        view.put("dormantTrialDays", dormantTrialDays(orgId));
        view.put("dormantRecycleDays", dormantRecycleDays(orgId));
        view.put("wakeWecomEnabled", wakeWecomEnabled(orgId));
        view.put("wakeSmsEnabled", wakeSmsEnabled(orgId));
        view.put("attendanceLateToleranceMinutes", attendanceLateToleranceMinutes(orgId));
        view.put("attendanceAbsentNoticeEnabled", attendanceAbsentNoticeEnabled(orgId));
        view.put("attendanceScanTime", attendanceScanTime(orgId));
        return view;
    }

    /**
     * 保存机构设置：返回保存后的真实生效值与 warnings。
     * 服务端仍会做范围夹取，但凡提交值与实际生效值不同，都登记一条 warning 交给页面展示，
     * 避免出现「填 500 实际存 200，页面却只提示保存成功」的静默修正。
     */
    public Map<String, Object> save(Long orgId, Map<String, Object> body) {
        if (body == null) {
            Map<String, Object> view = view(orgId);
            view.put("warnings", List.of());
            return view;
        }
        Map<String, Object> payload = body;
        List<Map<String, Object>> warnings = new ArrayList<>();
        put(orgId, KEY_CLAIM_DAILY_LIMIT,
                clamp(payload, "claimDailyLimit", "每日认领上限", 1, 200, warnings));
        put(orgId, KEY_RELEASE_COOLDOWN_DAYS,
                clamp(payload, "releaseCooldownDays", "释放后冷却天数", 0, 3650, warnings));
        put(orgId, KEY_REFERRAL_REWARD_HOURS,
                clamp(payload, "referralRewardHours", "默认奖励课时", 1, 120, warnings));
        put(orgId, KEY_REFERRAL_REWARD_AMOUNT,
                money(payload, "referralRewardAmount", "默认礼金金额", warnings));
        if (payload.containsKey("dormantInactiveDays")) {
            put(orgId, KEY_DORMANT_INACTIVE_DAYS,
                    clamp(payload, "dormantInactiveDays", "沉睡判定未跟进天数", 1, 365, warnings));
        }
        if (payload.containsKey("dormantTrialDays")) {
            put(orgId, KEY_DORMANT_TRIAL_DAYS,
                    clamp(payload, "dormantTrialDays", "沉睡判定试听未转化天数", 1, 365, warnings));
        }
        if (payload.containsKey("dormantRecycleDays")) {
            put(orgId, KEY_DORMANT_RECYCLE_DAYS,
                    clamp(payload, "dormantRecycleDays", "沉睡超期回收天数", 0, 3650, warnings));
        }
        if (payload.containsKey("wakeWecomEnabled")) {
            put(orgId, KEY_WAKE_WECOM_ENABLED, bool(payload.get("wakeWecomEnabled")) ? "1" : "0");
        }
        if (payload.containsKey("wakeSmsEnabled")) {
            put(orgId, KEY_WAKE_SMS_ENABLED, bool(payload.get("wakeSmsEnabled")) ? "1" : "0");
        }
        if (payload.containsKey("attendanceLateToleranceMinutes")) {
            put(orgId, KEY_ATTENDANCE_LATE_TOLERANCE,
                    clamp(payload, "attendanceLateToleranceMinutes", "迟到容差", 0, 240, warnings));
        }
        if (payload.containsKey("attendanceAbsentNoticeEnabled")) {
            put(orgId, KEY_ATTENDANCE_ABSENT_NOTICE, bool(payload.get("attendanceAbsentNoticeEnabled")) ? "1" : "0");
        }
        if (payload.containsKey("attendanceScanTime")) {
            Object rawTime = payload.get("attendanceScanTime");
            String raw = rawTime == null ? null : String.valueOf(rawTime);
            String applied = timeOfDay(raw, DEFAULT_ATTENDANCE_SCAN_HOUR);
            put(orgId, KEY_ATTENDANCE_SCAN_HOUR, applied);
            if (raw != null && !raw.isBlank() && !sameTime(raw, applied)) {
                warnings.add(warning("attendanceScanTime", "每日扫描时间", raw.trim(), applied,
                        "「每日扫描时间」填写的 " + raw.trim() + " 不是合法的 HH:mm 时间，已按 " + applied + " 保存"));
            }
        }
        Map<String, Object> view = view(orgId);
        view.put("warnings", warnings);
        return view;
    }

    private String clamp(Map<String, Object> body, String field, String label, int min, int max,
                         List<Map<String, Object>> warnings) {
        Object raw = body.get(field);
        Integer requested = toInt(raw);
        int applied = requested == null ? min : Math.max(min, Math.min(max, requested));
        if (body.containsKey(field) && (requested == null || requested != applied)) {
            String requestedText = raw == null || String.valueOf(raw).isBlank() ? "空值" : String.valueOf(raw).trim();
            warnings.add(warning(field, label, requestedText, applied,
                    "「" + label + "」填写的 " + requestedText + " 不在允许范围（" + min + "–" + max
                            + "）内，已按 " + applied + " 保存"));
        }
        return String.valueOf(applied);
    }

    private Integer toInt(Object raw) {
        if (raw == null || String.valueOf(raw).isBlank()) {
            return null;
        }
        try {
            return Integer.parseInt(String.valueOf(raw).trim());
        } catch (Exception e) {
            return null;
        }
    }

    private boolean sameTime(String raw, String applied) {
        try {
            String hm = raw.trim().length() > 5 ? raw.trim().substring(0, 5) : raw.trim();
            return LocalTime.parse(hm).format(DateTimeFormatter.ofPattern("HH:mm")).equals(applied);
        } catch (Exception e) {
            return false;
        }
    }

    private Map<String, Object> warning(String field, String label, Object requested, Object applied, String message) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("field", field);
        item.put("label", label);
        item.put("requested", requested);
        item.put("applied", applied);
        item.put("message", message);
        return item;
    }

    /**
     * HH:mm 时间规范化；空值或格式不对时用默认值，避免脏配置让定时任务跑偏
     */
    private String timeOfDay(String raw, String fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        String text = raw.trim();
        try {
            String hm = text.length() > 5 ? text.substring(0, 5) : text;
            return LocalTime.parse(hm).format(DateTimeFormatter.ofPattern("HH:mm"));
        } catch (Exception e) {
            return fallback;
        }
    }

    private boolean bool(Object raw) {
        if (raw instanceof Boolean value) {
            return value;
        }
        String text = raw == null ? "" : String.valueOf(raw).trim();
        return "1".equals(text) || "true".equalsIgnoreCase(text) || "on".equalsIgnoreCase(text);
    }

    private boolean boolValue(String key, Long orgId, boolean fallback) {
        String raw = get(orgId, key);
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        return "1".equals(raw.trim()) || "true".equalsIgnoreCase(raw.trim());
    }

    private String money(Map<String, Object> body, String field, String label,
                         List<Map<String, Object>> warnings) {
        Object raw = body.get(field);
        BigDecimal requested = null;
        if (raw != null && !String.valueOf(raw).isBlank()) {
            try {
                requested = new BigDecimal(String.valueOf(raw).trim());
            } catch (Exception e) {
                requested = null;
            }
        }
        BigDecimal applied = (requested == null ? DEFAULT_REFERRAL_REWARD_AMOUNT : requested.max(BigDecimal.ZERO))
                .setScale(2, RoundingMode.HALF_UP);
        if (body.containsKey(field) && (requested == null || requested.compareTo(applied) != 0)) {
            String requestedText = raw == null || String.valueOf(raw).isBlank() ? "空值" : String.valueOf(raw).trim();
            warnings.add(warning(field, label, requestedText, applied.toPlainString(),
                    "「" + label + "」填写的 " + requestedText + " 已按服务端规则调整为 "
                            + applied.toPlainString() + " 保存"));
        }
        return applied.toPlainString();
    }

    private int intValue(String key, Long orgId, int fallback) {
        String raw = get(orgId, key);
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (Exception e) {
            return fallback;
        }
    }

    public String get(Long orgId, String key) {
        OrgSetting setting = settingMapper.selectOne(new LambdaQueryWrapper<OrgSetting>()
                .eq(OrgSetting::getOrgId, orgId)
                .eq(OrgSetting::getSettingKey, key)
                .last("limit 1"));
        return setting == null ? null : setting.getSettingValue();
    }

    /**
     * 供业务侧写入原始设置值（如课酬规则的 JSON 配置），已存在则覆盖
     */
    public void saveValue(Long orgId, String key, String value) {
        put(orgId, key, value);
    }

    private void put(Long orgId, String key, String value) {
        OrgSetting setting = settingMapper.selectOne(new LambdaQueryWrapper<OrgSetting>()
                .eq(OrgSetting::getOrgId, orgId)
                .eq(OrgSetting::getSettingKey, key)
                .last("limit 1"));
        if (setting == null) {
            setting = new OrgSetting();
            setting.setOrgId(orgId);
            setting.setSettingKey(key);
            setting.setSettingValue(value);
            setting.setUpdatedAt(LocalDateTime.now());
            settingMapper.insert(setting);
            return;
        }
        setting.setSettingValue(value);
        setting.setUpdatedAt(LocalDateTime.now());
        settingMapper.updateById(setting);
    }
}
