package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.Lead;
import com.qiming.ai.entity.LeadIntakeLog;
import com.qiming.ai.entity.LeadIntakeRaw;
import com.qiming.ai.entity.LeadIntentLog;
import com.qiming.ai.entity.LeadSourceConfig;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.LeadIntakeLogMapper;
import com.qiming.ai.mapper.LeadIntakeRawMapper;
import com.qiming.ai.mapper.LeadIntentLogMapper;
import com.qiming.ai.mapper.LeadMapper;
import com.qiming.ai.mapper.LeadSourceConfigMapper;
import com.qiming.ai.mapper.SysUserMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 线索聚合：各平台通过 Webhook 推送线索，按配置自动进公海或指定顾问私海。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LeadIntakeService {

    private static final List<String> PHONE_KEYS = List.of("phone", "mobile", "tel", "telephone", "phoneNumber",
            "手机", "手机号", "联系电话", "联系方式");
    private static final List<String> NAME_KEYS = List.of("name", "customerName", "contactName", "parentName",
            "联系人", "姓名", "客户姓名", "家长姓名");
    private static final List<String> CHILD_KEYS = List.of("childName", "child_name", "studentName", "kidsName",
            "孩子姓名", "学生姓名", "学员姓名");
    private static final List<String> REMARK_KEYS = List.of("remark", "remarks", "message", "content", "备注", "留言", "需求");
    private static final List<String> ID_KEYS = List.of("id", "leadId", "clueId", "leads_id", "clickId", "click_id", "platformLeadId");

    /** 支持的线索平台，前端按预设展示说明与字段映射 */
    private static final List<String> PLATFORMS = List.of("DOUYIN", "BAIDU", "TENCENT", "FEIYU",
            "MEITUAN", "XIAOHONGSHU", "WECHAT", "WEBSITE", "CUSTOM");

    private final LeadSourceConfigMapper configMapper;
    private final LeadIntakeLogMapper logMapper;
    private final LeadIntakeRawMapper rawMapper;
    private final LeadMapper leadMapper;
    private final LeadIntentLogMapper intentLogMapper;
    private final SysUserMapper userMapper;
    private final CampusService campusService;
    private final com.qiming.ai.wecom.WecomReadService readService;
    private final ObjectMapper objectMapper;

    // ---------------- 配置管理 ----------------

    /**
     * 平台接入预设：新建时直接选用，带默认来源与常用字段映射，减少对接沟通
     */
    public List<Map<String, Object>> presets() {
        List<Map<String, Object>> list = new ArrayList<>();
        list.add(preset("DOUYIN", "抖音", "抖音广告线索 / 私信表单 / 团购留资", "抖音",
                mapping("name", "联系人", "phone", "手机号", "remark", "留言需求")));
        list.add(preset("BAIDU", "百度", "百度搜索推广表单 / 基木鱼落地页", "百度",
                mapping("name", "姓名", "phone", "电话", "childName", "孩子姓名")));
        list.add(preset("TENCENT", "腾讯广告", "微信朋友圈 / 视频号广告表单", "腾讯广告",
                mapping("name", "客户姓名", "phone", "联系电话", "remark", "备注")));
        list.add(preset("FEIYU", "飞鱼 CRM", "巨量引擎飞鱼线索推送", "抖音",
                mapping("name", "name", "phone", "tel", "childName", "child_name")));
        list.add(preset("MEITUAN", "美团 / 大众点评", "团购订单与到店咨询留资", "美团",
                mapping("name", "联系人", "phone", "手机号", "remark", "购买项目")));
        list.add(preset("XIAOHONGSHU", "小红书", "笔记私信 / 聚光表单", "小红书",
                mapping("name", "昵称", "phone", "手机号", "remark", "咨询内容")));
        list.add(preset("WECHAT", "微信 / 视频号", "公众号表单 / 视频号留资", "微信",
                mapping("name", "姓名", "phone", "手机号", "remark", "需求")));
        list.add(preset("WEBSITE", "官网表单", "官网、落地页与活动报名表单", "官网",
                mapping("name", "姓名", "phone", "手机号", "childName", "孩子姓名")));
        list.add(preset("CUSTOM", "自定义", "其它平台或自建系统，按 Webhook 字段映射接入", "渠道",
                mapping("name", "name", "phone", "phone", "remark", "remark")));
        return list;
    }

    private Map<String, Object> preset(String platform, String label, String description,
                                       String defaultSource, Map<String, String> fieldMapping) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("platform", platform);
        item.put("label", label);
        item.put("description", description);
        item.put("defaultSource", defaultSource);
        item.put("fieldMapping", fieldMapping);
        return item;
    }

    private Map<String, String> mapping(String... pairs) {
        Map<String, String> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            map.put(pairs[i], pairs[i + 1]);
        }
        return map;
    }

    public List<Map<String, Object>> list() {
        List<LeadSourceConfig> configs = configMapper.selectList(new LambdaQueryWrapper<LeadSourceConfig>()
                .eq(LeadSourceConfig::getOrgId, UserContext.orgId())
                .orderByDesc(LeadSourceConfig::getId));
        Map<Long, SysUser> users = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getOrgId, UserContext.orgId())).stream()
                .collect(Collectors.toMap(SysUser::getId, Function.identity()));
        return configs.stream().map(config -> view(config, users)).toList();
    }

    public Map<String, Object> save(Map<String, Object> body) {
        Long id = body.get("id") == null ? null : Long.valueOf(String.valueOf(body.get("id")));
        String name = text(body.get("name"));
        if (name.isBlank()) {
            throw new BizException("请填写接入名称");
        }
        LeadSourceConfig config;
        if (id == null) {
            config = new LeadSourceConfig();
            config.setOrgId(UserContext.orgId());
            config.setRuleCode(uniqueRuleCode());
            config.setToken(UUID.randomUUID().toString().replace("-", ""));
            config.setReceivedCount(0);
            // 限频与签名校验默认关闭，避免老接入配置升级后中断推送
            config.setRateLimitPerMin(0);
            config.setRequireSign(0);
            config.setEnabled(1);
            config.setCreatedAt(LocalDateTime.now());
        } else {
            config = requireConfig(id);
        }
        config.setName(name);
        String platform = text(body.get("platform")).isBlank() ? "CUSTOM" : text(body.get("platform")).toUpperCase();
        config.setPlatform(PLATFORMS.contains(platform) ? platform : "CUSTOM");
        config.setImportPool("PRIVATE".equalsIgnoreCase(text(body.get("importPool"))) ? "PRIVATE" : "PUBLIC");
        config.setOwnerId(body.get("ownerId") == null || "".equals(String.valueOf(body.get("ownerId")))
                ? null : Long.valueOf(String.valueOf(body.get("ownerId"))));
        if ("PRIVATE".equals(config.getImportPool()) && config.getOwnerId() == null) {
            throw new BizException("导入到私海时需要指定负责顾问");
        }
        config.setDefaultSource(text(body.get("defaultSource")));
        config.setChannelCode(text(body.get("channelCode")));
        config.setFieldMapping(body.get("fieldMapping") == null ? null
                : objectMapper.valueToTree(body.get("fieldMapping")).toString());
        config.setRemark(text(body.get("remark")));
        if (body.get("ipWhitelist") != null) {
            config.setIpWhitelist(text(body.get("ipWhitelist")));
        }
        if (body.get("rateLimitPerMin") != null) {
            config.setRateLimitPerMin(parseLimit(body.get("rateLimitPerMin")));
        }
        if (body.get("signSecret") != null) {
            String signSecret = text(body.get("signSecret"));
            // 前端回显的是掩码，原样提交时保留原密钥；传 "-" 表示清空
            if ("-".equals(signSecret)) {
                config.setSignSecret(null);
            } else if (!signSecret.isBlank() && !signSecret.contains("*")) {
                config.setSignSecret(signSecret);
            }
        }
        if (body.get("requireSign") != null) {
            config.setRequireSign(Boolean.FALSE.equals(body.get("requireSign"))
                    || "0".equals(String.valueOf(body.get("requireSign"))) ? 0 : 1);
        }
        if (body.get("enabled") != null) {
            config.setEnabled(Boolean.FALSE.equals(body.get("enabled")) || "0".equals(String.valueOf(body.get("enabled"))) ? 0 : 1);
        }
        if (id == null) {
            configMapper.insert(config);
        } else {
            configMapper.updateById(config);
        }
        return view(config, Map.of());
    }

    public void delete(Long id) {
        LeadSourceConfig config = requireConfig(id);
        configMapper.deleteById(config.getId());
    }

    public Map<String, Object> rotateToken(Long id) {
        LeadSourceConfig config = requireConfig(id);
        config.setToken(UUID.randomUUID().toString().replace("-", ""));
        configMapper.updateById(config);
        return view(config, Map.of());
    }

    public List<Map<String, Object>> logs(Long id, Integer limit) {
        LeadSourceConfig config = requireConfig(id);
        int size = limit == null ? 30 : Math.max(1, Math.min(100, limit));
        return logMapper.selectList(new LambdaQueryWrapper<LeadIntakeLog>()
                        .eq(LeadIntakeLog::getConfigId, config.getId())
                        .orderByDesc(LeadIntakeLog::getId)
                        .last("limit " + size))
                .stream().map(item -> {
                    Map<String, Object> view = new LinkedHashMap<>();
                    view.put("id", item.getId());
                    view.put("platformLeadId", item.getPlatformLeadId());
                    view.put("name", item.getName());
                    view.put("phone", item.getPhone());
                    view.put("status", item.getStatus());
                    view.put("message", item.getMessage());
                    view.put("leadId", item.getLeadId());
                    view.put("ip", item.getIp());
                    view.put("createdAt", item.getCreatedAt());
                    return view;
                }).toList();
    }

    /**
     * 原始登记列表：失败排查与重放的入口，payload 只回前 500 字避免响应过大
     */
    public List<Map<String, Object>> raws(Long configId, Integer limit) {
        LeadSourceConfig config = requireConfig(configId);
        int size = limit == null ? 30 : Math.max(1, Math.min(200, limit));
        return rawMapper.selectList(new LambdaQueryWrapper<LeadIntakeRaw>()
                        .eq(LeadIntakeRaw::getConfigId, config.getId())
                        .orderByDesc(LeadIntakeRaw::getId)
                        .last("limit " + size))
                .stream().map(item -> {
                    Map<String, Object> view = new LinkedHashMap<>();
                    view.put("id", item.getId());
                    view.put("platformLeadId", item.getPlatformLeadId());
                    view.put("status", item.getStatus());
                    view.put("error", item.getError());
                    view.put("leadId", item.getLeadId());
                    view.put("ip", item.getIp());
                    view.put("createdAt", item.getCreatedAt());
                    String raw = item.getPayload();
                    view.put("payload", raw == null ? "" : (raw.length() > 500 ? raw.substring(0, 500) : raw));
                    return view;
                }).toList();
    }

    public LeadSourceConfig requireConfig(Long id) {
        LeadSourceConfig config = configMapper.selectById(id);
        if (config == null || !Objects.equals(config.getOrgId(), UserContext.orgId())) {
            throw new BizException("接入配置不存在");
        }
        return config;
    }

    // ---------------- 平台推送接收 ----------------

    public Map<String, Object> receive(String ruleCode, String token, Map<String, Object> payload, String ip) {
        Map<String, Object> result = new LinkedHashMap<>();
        LeadSourceConfig config = findConfig(ruleCode);
        if (config == null) {
            result.put("code", -1);
            result.put("notFound", true);
            result.put("message", "接入地址不存在");
            return result;
        }
        if (config.getEnabled() != null && config.getEnabled() == 0) {
            log.info("lead intake disabled rule={}", ruleCode);
            result.put("code", -1);
            result.put("message", "该接入已停用");
            saveLog(config, null, null, null, "FAILED", "接入已停用", payload, null, ip);
            return result;
        }
        if (config.getToken() != null && !config.getToken().isBlank()
                && !config.getToken().equals(token)) {
            log.info("lead intake token rejected rule={}, ip={}", ruleCode, ip);
            result.put("code", -1);
            result.put("message", "token 校验失败");
            saveLog(config, null, null, null, "FAILED", "token 校验失败", payload, null, ip);
            return result;
        }
        if (!ipAllowed(config, ip)) {
            log.warn("lead intake ip rejected rule={}, ip={}, whitelist={}", ruleCode, ip, config.getIpWhitelist());
            result.put("code", -1);
            result.put("message", "IP 不在白名单");
            saveLog(config, null, null, null, "FAILED", "IP 不在白名单", payload, null, ip);
            return result;
        }
        if (rateLimited(config)) {
            log.warn("lead intake rate limited rule={}, ip={}, limit={}/min",
                    ruleCode, ip, config.getRateLimitPerMin());
            result.put("code", -1);
            result.put("message", "请求过于频繁，请稍后再试");
            return result;
        }
        LeadIntakeRaw raw = openRaw(config, payload, ip);
        log.info("lead intake accepted rule={}, ip={}, rawId={}", ruleCode, ip, raw == null ? null : raw.getId());
        return process(config, payload, ip, raw);
    }

    /**
     * 带签名的接收入口：requireSign=1 时校验秒级时间戳（偏差 300 秒内）与 MD5 签名
     */
    public Map<String, Object> receiveSigned(String ruleCode, String token, String timestamp, String sign,
                                             Map<String, Object> payload, String ip) {
        LeadSourceConfig config = findConfig(ruleCode);
        if (config == null) {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("code", -1);
            result.put("notFound", true);
            result.put("message", "接入地址不存在");
            return result;
        }
        if (config.getRequireSign() != null && config.getRequireSign() == 1
                && !verifySign(config, timestamp, sign)) {
            log.warn("lead intake sign rejected rule={}, timestamp={}, ip={}", ruleCode, timestamp, ip);
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("code", -1);
            result.put("message", "签名校验失败");
            saveLog(config, null, null, null, "FAILED", "签名校验失败", payload, null, ip);
            return result;
        }
        return receive(ruleCode, token, payload, ip);
    }

    /**
     * 接收主体：token、IP、限频校验通过后按字段映射建线索，并把结果回写原始登记
     */
    private Map<String, Object> process(LeadSourceConfig config, Map<String, Object> payload, String ip,
                                        LeadIntakeRaw raw) {
        Map<String, Object> result = new LinkedHashMap<>();
        Map<String, Object> context = flatten(payload);
        Map<String, String> mapping = parseMapping(config.getFieldMapping());
        String phone = normalizePhone(pick(context, mapping, "phone", PHONE_KEYS));
        String name = pick(context, mapping, "name", NAME_KEYS);
        String childName = pick(context, mapping, "childName", CHILD_KEYS);
        String remark = pick(context, mapping, "remark", REMARK_KEYS);
        String platformLeadId = pick(context, mapping, "platformLeadId", ID_KEYS);
        if (platformLeadId.isBlank()) {
            platformLeadId = phone;
        }
        if (phone.length() < 6) {
            log.info("lead intake invalid phone rule={}, platformLeadId={}", config.getRuleCode(), platformLeadId);
            result.put("code", -1);
            result.put("message", "缺少有效手机号");
            saveLog(config, platformLeadId, name, phone, "FAILED", "缺少有效手机号", payload, null, ip);
            updateRaw(raw, "FAILED", "缺少有效手机号", null, platformLeadId);
            return result;
        }

        LeadIntakeLog duplicated = logMapper.selectOne(new LambdaQueryWrapper<LeadIntakeLog>()
                .eq(LeadIntakeLog::getConfigId, config.getId())
                .eq(LeadIntakeLog::getPlatformLeadId, platformLeadId)
                .in(LeadIntakeLog::getStatus, List.of("SUCCESS", "DUPLICATE"))
                .last("limit 1"));
        if (duplicated != null) {
            log.info("lead intake duplicate rule={}, platformLeadId={}", config.getRuleCode(), platformLeadId);
            result.put("code", 0);
            result.put("duplicate", true);
            result.put("message", "线索已接收过");
            saveLog(config, platformLeadId, name, phone, "DUPLICATE", "平台线索ID重复", payload, duplicated.getLeadId(), ip);
            updateRaw(raw, "DUPLICATE", "平台线索ID重复", duplicated.getLeadId(), platformLeadId);
            return result;
        }
        Lead exists = leadMapper.selectOne(new LambdaQueryWrapper<Lead>()
                .eq(Lead::getOrgId, config.getOrgId())
                .eq(Lead::getDeleted, 0)
                .eq(Lead::getPhone, phone)
                .last("limit 1"));
        if (exists != null) {
            log.info("lead intake phone exists rule={}, leadId={}", config.getRuleCode(), exists.getId());
            result.put("code", 0);
            result.put("duplicate", true);
            result.put("message", "该手机号已有线索");
            result.put("leadId", exists.getId());
            saveLog(config, platformLeadId, name, phone, "DUPLICATE", "手机号已存在", payload, exists.getId(), ip);
            updateRaw(raw, "DUPLICATE", "手机号已存在", exists.getId(), platformLeadId);
            return result;
        }

        Lead lead = new Lead();
        lead.setOrgId(config.getOrgId());
        lead.setCampusId(defaultCampusId(config.getOrgId()));
        lead.setChildName(childName.isBlank() ? (name.isBlank() ? "新线索" : name + " 家长") : childName);
        lead.setParentName(name.isBlank() ? "家长" : name);
        lead.setPhone(phone);
        lead.setSource(config.getDefaultSource() == null || config.getDefaultSource().isBlank()
                ? config.getName() : config.getDefaultSource());
        lead.setStage("NEW");
        lead.setIntentLevel("C");
        lead.setIntentScore(35);
        lead.setRemark(remark);
        lead.setChannelCode(config.getChannelCode());
        lead.setDeleted(0);
        lead.setCreatedAt(LocalDateTime.now());
        lead.setUpdatedAt(LocalDateTime.now());
        if ("PRIVATE".equals(config.getImportPool()) && config.getOwnerId() != null) {
            lead.setOwnerId(config.getOwnerId());
            lead.setClaimedAt(LocalDateTime.now());
        }
        leadMapper.insert(lead);
        // 渠道直接进私海：负责人首次挂上，客户已有企微会话时补交接基线
        if (lead.getOwnerId() != null) {
            readService.onOwnerChanged(lead.getOrgId(), lead.getExternalUserId(), lead.getOwnerId(),
                    "INTAKE", lead.getCreatedAt());
        }

        LeadIntentLog intentLog = new LeadIntentLog();
        intentLog.setOrgId(config.getOrgId());
        intentLog.setLeadId(lead.getId());
        intentLog.setScore(35);
        intentLog.setLevel("C");
        intentLog.setReason("渠道自动接入：" + config.getName());
        intentLog.setSource("INTAKE");
        intentLog.setCreatedAt(LocalDateTime.now());
        intentLogMapper.insert(intentLog);

        saveLog(config, platformLeadId, name, phone, "SUCCESS", "已导入线索池", payload, lead.getId(), ip);
        updateRaw(raw, "SUCCESS", null, lead.getId(), platformLeadId);
        log.info("lead intake success rule={}, leadId={}, platformLeadId={}",
                config.getRuleCode(), lead.getId(), platformLeadId);
        result.put("code", 0);
        result.put("message", "success");
        result.put("leadId", lead.getId());
        return result;
    }

    /**
     * 失败重放：按原始登记重新执行一次接收，复用现有去重逻辑，不会重复建线索
     */
    public Map<String, Object> replay(Long rawId) {
        LeadIntakeRaw raw = rawMapper.selectById(rawId);
        if (raw == null || !Objects.equals(raw.getOrgId(), UserContext.orgId())) {
            throw new BizException("原始登记不存在");
        }
        LeadSourceConfig config = raw.getConfigId() == null ? null : configMapper.selectById(raw.getConfigId());
        if (config == null) {
            throw new BizException("接入配置不存在");
        }
        log.info("lead intake replay start rawId={}, configId={}", raw.getId(), config.getId());
        Map<String, Object> result = process(config, parsePayload(raw.getPayload()), "REPLAY", raw);
        Object code = result.get("code");
        boolean done = code instanceof Number number && number.intValue() == 0;
        if (done) {
            // 重放成功或命中重复都算已处理，统一标记 REPLAYED 便于排查
            raw.setStatus("REPLAYED");
            raw.setError("");
            if (result.get("leadId") instanceof Number leadId) {
                raw.setLeadId(leadId.longValue());
            }
            try {
                rawMapper.updateById(raw);
            } catch (Exception e) {
                log.warn("lead intake replay raw update failed: {}", e.getMessage());
            }
            log.info("lead intake replay done rawId={}, leadId={}", raw.getId(), raw.getLeadId());
        } else {
            log.info("lead intake replay failed rawId={}, message={}", raw.getId(), result.get("message"));
        }
        return result;
    }

    private LeadSourceConfig findConfig(String ruleCode) {
        if (ruleCode == null || ruleCode.isBlank()) {
            return null;
        }
        return configMapper.selectOne(new LambdaQueryWrapper<LeadSourceConfig>()
                .eq(LeadSourceConfig::getRuleCode, ruleCode).last("limit 1"));
    }

    /**
     * IP 白名单：逗号分隔，支持精确 IP 与 10.0.0.* 这类前缀通配；未配置视为不校验
     */
    private boolean ipAllowed(LeadSourceConfig config, String ip) {
        String whitelist = config.getIpWhitelist();
        if (whitelist == null || whitelist.isBlank()) {
            return true;
        }
        String client = ip == null ? "" : ip.trim();
        if (client.isBlank()) {
            return false;
        }
        for (String item : whitelist.split("[,;\\s]+")) {
            String rule = item.trim();
            if (rule.isBlank()) {
                continue;
            }
            int star = rule.indexOf('*');
            if (star >= 0) {
                if (client.startsWith(rule.substring(0, star))) {
                    return true;
                }
            } else if (client.equals(rule)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 频率限制：统计该配置最近 60 秒的接收记录数，rateLimitPerMin 为 0 表示不限
     */
    private boolean rateLimited(LeadSourceConfig config) {
        Integer limit = config.getRateLimitPerMin();
        if (limit == null || limit <= 0) {
            return false;
        }
        Long count = logMapper.selectCount(new LambdaQueryWrapper<LeadIntakeLog>()
                .eq(LeadIntakeLog::getConfigId, config.getId())
                .ge(LeadIntakeLog::getCreatedAt, LocalDateTime.now().minusSeconds(60)));
        return count != null && count >= limit;
    }

    /**
     * 签名校验：timestamp 为秒级数字且与当前时间差不超过 300 秒，
     * sign = MD5(ruleCode + timestamp + signSecret) 小写 32 位
     */
    private boolean verifySign(LeadSourceConfig config, String timestamp, String sign) {
        String ts = timestamp == null ? "" : timestamp.trim();
        String given = sign == null ? "" : sign.trim();
        if (ts.isBlank() || given.isBlank()
                || config.getSignSecret() == null || config.getSignSecret().isBlank()) {
            return false;
        }
        long seconds;
        try {
            seconds = Long.parseLong(ts);
        } catch (NumberFormatException e) {
            return false;
        }
        if (Math.abs(System.currentTimeMillis() / 1000 - seconds) > 300) {
            return false;
        }
        return md5(config.getRuleCode() + ts + config.getSignSecret()).equals(given.toLowerCase());
    }

    private String md5(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("MD5");
            byte[] bytes = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(32);
            for (byte b : bytes) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (Exception e) {
            log.warn("lead intake md5 failed: {}", e.getMessage());
            return "";
        }
    }

    /**
     * 原始登记：推送内容先落库留痕，后续按处理结果回写状态
     */
    private LeadIntakeRaw openRaw(LeadSourceConfig config, Map<String, Object> payload, String ip) {
        LeadIntakeRaw raw = new LeadIntakeRaw();
        raw.setOrgId(config.getOrgId());
        raw.setConfigId(config.getId());
        raw.setStatus("RECEIVED");
        raw.setPayload(serialize(payload, 20000));
        raw.setIp(ip);
        raw.setCreatedAt(LocalDateTime.now());
        try {
            rawMapper.insert(raw);
            return raw;
        } catch (Exception e) {
            log.warn("lead intake raw save failed: {}", e.getMessage());
            return null;
        }
    }

    private void updateRaw(LeadIntakeRaw raw, String status, String error, Long leadId, String platformLeadId) {
        if (raw == null || raw.getId() == null) {
            return;
        }
        raw.setStatus(status);
        raw.setError(error == null ? "" : (error.length() > 300 ? error.substring(0, 300) : error));
        if (leadId != null) {
            raw.setLeadId(leadId);
        }
        if (platformLeadId != null && !platformLeadId.isBlank()) {
            raw.setPlatformLeadId(platformLeadId);
        }
        try {
            rawMapper.updateById(raw);
        } catch (Exception e) {
            log.warn("lead intake raw update failed: {}", e.getMessage());
        }
    }

    private Map<String, Object> parsePayload(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<Map<String, Object>>() {
            });
        } catch (Exception e) {
            log.warn("lead intake raw payload parse failed: {}", e.getMessage());
            return Map.of();
        }
    }

    private String serialize(Object payload, int max) {
        try {
            String text = payload == null ? "" : objectMapper.writeValueAsString(payload);
            return text.length() > max ? text.substring(0, max) : text;
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * 密钥只回显后 4 位，避免列表把明文密钥带回前端
     */
    private String maskSecret(String secret) {
        if (secret == null || secret.isBlank()) {
            return "";
        }
        return "****" + (secret.length() > 4 ? secret.substring(secret.length() - 4) : "");
    }

    private Integer parseLimit(Object value) {
        if (value == null || String.valueOf(value).isBlank()) {
            return 0;
        }
        try {
            return Math.max(0, Integer.parseInt(String.valueOf(value).trim()));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /**
     * 平台推送没有登录上下文，只能落到机构的默认校区，否则切换校区后看不到这条线索
     */
    private Long defaultCampusId(Long orgId) {
        Long campusId = campusService.defaultCampusId(orgId);
        return campusId == null || campusId <= 0 ? null : campusId;
    }

    private void saveLog(LeadSourceConfig config, String platformLeadId, String name, String phone,                         String status, String message, Map<String, Object> payload, Long leadId, String ip) {
        LeadIntakeLog logItem = new LeadIntakeLog();
        logItem.setOrgId(config.getOrgId());
        logItem.setConfigId(config.getId());
        logItem.setPlatformLeadId(platformLeadId);
        logItem.setName(name);
        logItem.setPhone(phone);
        logItem.setStatus(status);
        logItem.setMessage(message);
        logItem.setLeadId(leadId);
        logItem.setIp(ip);
        logItem.setCreatedAt(LocalDateTime.now());
        try {
            String raw = payload == null ? "" : objectMapper.writeValueAsString(payload);
            logItem.setPayload(raw.length() > 4000 ? raw.substring(0, 4000) : raw);
        } catch (Exception e) {
            logItem.setPayload("");
        }
        logMapper.insert(logItem);

        config.setReceivedCount((config.getReceivedCount() == null ? 0 : config.getReceivedCount()) + 1);
        config.setLastReceiveAt(LocalDateTime.now());
        config.setLastResult(status);
        config.setLastMessage(message);
        configMapper.updateById(config);
    }

    private Map<String, Object> view(LeadSourceConfig config, Map<Long, SysUser> users) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", config.getId());
        view.put("name", config.getName());
        view.put("platform", config.getPlatform());
        view.put("ruleCode", config.getRuleCode());
        view.put("token", config.getToken());
        view.put("importPool", config.getImportPool());
        view.put("ownerId", config.getOwnerId());
        SysUser owner = config.getOwnerId() == null ? null : users.get(config.getOwnerId());
        view.put("ownerName", owner == null ? "" : owner.getName());
        view.put("defaultSource", config.getDefaultSource());
        view.put("channelCode", config.getChannelCode());
        view.put("fieldMapping", parseMapping(config.getFieldMapping()));
        view.put("remark", config.getRemark());
        view.put("enabled", config.getEnabled() == null || config.getEnabled() == 1);
        view.put("receivedCount", config.getReceivedCount() == null ? 0 : config.getReceivedCount());
        view.put("lastReceiveAt", config.getLastReceiveAt());
        view.put("lastResult", config.getLastResult());
        view.put("lastMessage", config.getLastMessage());
        view.put("ipWhitelist", config.getIpWhitelist() == null ? "" : config.getIpWhitelist());
        view.put("rateLimitPerMin", config.getRateLimitPerMin() == null ? 0 : config.getRateLimitPerMin());
        view.put("signSecret", maskSecret(config.getSignSecret()));
        view.put("requireSign", config.getRequireSign() != null && config.getRequireSign() == 1);
        return view;
    }

    private String uniqueRuleCode() {
        while (true) {
            String code = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
            Long count = configMapper.selectCount(new LambdaQueryWrapper<LeadSourceConfig>()
                    .eq(LeadSourceConfig::getRuleCode, code));
            if (count == null || count == 0) {
                return code;
            }
        }
    }

    private Map<String, String> parseMapping(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<Map<String, String>>() {
            });
        } catch (Exception e) {
            return Map.of();
        }
    }

    /**
     * 把 payload 和常见的 data / lead / clue 子对象摊平，兼容各平台不同的外层结构
     */
    private Map<String, Object> flatten(Map<String, Object> payload) {
        Map<String, Object> context = new LinkedHashMap<>();
        if (payload == null) {
            return context;
        }
        context.putAll(payload);
        for (String key : List.of("data", "lead", "clue", "result", "form")) {
            Object nested = payload.get(key);
            if (nested instanceof Map<?, ?> map) {
                map.forEach((k, v) -> {
                    if (k != null && v != null && !(v instanceof Map) && !(v instanceof List)) {
                        context.putIfAbsent(String.valueOf(k), v);
                    }
                });
            }
        }
        return context;
    }

    private String pick(Map<String, Object> context, Map<String, String> mapping, String field, List<String> fallbacks) {
        String path = mapping.get(field);
        if (path != null && !path.isBlank()) {
            String value = text(readPath(context, path));
            if (!value.isBlank()) {
                return value;
            }
        }
        for (String key : fallbacks) {
            String value = text(readPath(context, key));
            if (!value.isBlank()) {
                return value;
            }
        }
        return "";
    }

    private Object readPath(Map<String, Object> context, String path) {
        Object current = context;
        for (String part : path.split("\\.")) {
            if (!(current instanceof Map<?, ?> map)) {
                return null;
            }
            current = map.get(part);
        }
        return current;
    }

    private String normalizePhone(String value) {
        if (value == null) {
            return "";
        }
        String phone = value.replaceAll("[^0-9+]", "");
        if (phone.startsWith("+86")) {
            phone = phone.substring(3);
        }
        return phone;
    }

    private String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }
}
