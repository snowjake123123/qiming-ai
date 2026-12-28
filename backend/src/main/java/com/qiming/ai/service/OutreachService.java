package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qiming.ai.ai.AiService;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.CallLog;
import com.qiming.ai.entity.Lead;
import com.qiming.ai.entity.MktOutreachAttempt;
import com.qiming.ai.entity.MktOutreachCampaign;
import com.qiming.ai.entity.MktOutreachConfig;
import com.qiming.ai.entity.MktOutreachContact;
import com.qiming.ai.entity.MktOutreachEvent;
import com.qiming.ai.entity.MktOutreachLink;
import com.qiming.ai.entity.MktOutreachStrategy;
import com.qiming.ai.entity.Org;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.entity.WecomCustomerContact;
import com.qiming.ai.entity.WecomGroupSendResult;
import com.qiming.ai.mapper.CallLogMapper;
import com.qiming.ai.mapper.LeadMapper;
import com.qiming.ai.mapper.MktOutreachAttemptMapper;
import com.qiming.ai.mapper.MktOutreachCampaignMapper;
import com.qiming.ai.mapper.MktOutreachConfigMapper;
import com.qiming.ai.mapper.MktOutreachContactMapper;
import com.qiming.ai.mapper.MktOutreachEventMapper;
import com.qiming.ai.mapper.MktOutreachLinkMapper;
import com.qiming.ai.mapper.MktOutreachStrategyMapper;
import com.qiming.ai.mapper.OrgMapper;
import com.qiming.ai.mapper.SysUserMapper;
import com.qiming.ai.mapper.WecomCustomerContactMapper;
import com.qiming.ai.mapper.WecomGroupSendResultMapper;
import com.qiming.ai.wecom.WecomCustomerService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 沉睡客户主动触达引擎：
 * 分层/顾虑 → 策略频控与时间窗 → 授权/退订/黑名单校验 → AI 文案 → 企微群发（员工确认）/短信发送
 * → H5 短链点击与留资 → 意向待办 → 统一事件与指标。
 * 客户对象当前接入 CRM 沉睡线索（CRM_LEAD），数据结构预留 subjectType 以便后续接加盟线索/招聘候选人。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OutreachService {

    private static final List<String> TIERS = List.of("A", "B", "C");
    private static final String SUBJECT_LEAD = "CRM_LEAD";
    private static final String CHANNEL_WECOM = "WECOM";
    private static final String CHANNEL_SMS = "SMS";
    private static final String ATTEMPT_SKIPPED = "SKIPPED";
    private static final String ATTEMPT_PENDING = "PENDING_CONFIRM";
    private static final String ATTEMPT_SENT = "SENT";
    private static final String ATTEMPT_FAILED = "FAILED";
    private static final String ATTEMPT_REPLIED = "REPLIED";
    private static final DateTimeFormatter HHMM = DateTimeFormatter.ofPattern("HH:mm");
    private static final int ATTRIBUTION_DAYS = 30;

    private final MktOutreachConfigMapper configMapper;
    private final MktOutreachStrategyMapper strategyMapper;
    private final MktOutreachContactMapper contactMapper;
    private final MktOutreachCampaignMapper campaignMapper;
    private final MktOutreachAttemptMapper attemptMapper;
    private final MktOutreachLinkMapper linkMapper;
    private final MktOutreachEventMapper eventMapper;
    private final LeadMapper leadMapper;
    private final CallLogMapper callLogMapper;
    private final SysUserMapper userMapper;
    private final OrgMapper orgMapper;
    private final WecomCustomerContactMapper wecomCustomerContactMapper;
    private final WecomGroupSendResultMapper wecomGroupSendResultMapper;
    private final LeadTestDataFilter leadTestDataFilter;
    private final WecomCustomerService wecomCustomerService;
    private final SmsService smsService;
    private final TodoService todoService;
    private final AiService aiService;
    private final LeadPhoneHistoryService phoneHistoryService;
    private final ObjectMapper objectMapper;

    @Value("${qiming.public-base-url:https://www.doudouteng.com/qiming}")
    private String publicBaseUrl;

    // ==================== 配置与策略 ====================

    public MktOutreachConfig ensureConfig(Long orgId) {
        MktOutreachConfig config = configMapper.selectOne(new LambdaQueryWrapper<MktOutreachConfig>()
                .eq(MktOutreachConfig::getOrgId, orgId).last("limit 1"));
        if (config == null) {
            config = new MktOutreachConfig();
            config.setOrgId(orgId);
            config.setEnabled(1);
            config.setTimeWindowStart("09:00");
            config.setTimeWindowEnd("20:00");
            config.setRequireConsent(0);
            config.setSmsCost(BigDecimal.ZERO);
            config.setWecomCost(BigDecimal.ZERO);
            config.setCreatedAt(LocalDateTime.now());
            config.setUpdatedAt(LocalDateTime.now());
            configMapper.insert(config);
        }
        ensureStrategies(orgId);
        return config;
    }

    private void ensureStrategies(Long orgId) {
        List<MktOutreachStrategy> existing = strategyMapper.selectList(new LambdaQueryWrapper<MktOutreachStrategy>()
                .eq(MktOutreachStrategy::getOrgId, orgId));
        Map<String, MktOutreachStrategy> map = existing.stream()
                .collect(Collectors.toMap(s -> safe(s.getTier()).toUpperCase(), Function.identity(), (a, b) -> a));
        for (String tier : TIERS) {
            if (map.containsKey(tier)) {
                continue;
            }
            MktOutreachStrategy strategy = new MktOutreachStrategy();
            strategy.setOrgId(orgId);
            strategy.setTier(tier);
            strategy.setEnabled(1);
            strategy.setChannels("WECOM,SMS");
            if ("A".equals(tier)) {
                strategy.setMaxAttempts(5);
                strategy.setMinIntervalHours(24);
                strategy.setDailyLimit(1);
            } else if ("B".equals(tier)) {
                strategy.setMaxAttempts(3);
                strategy.setMinIntervalHours(48);
                strategy.setDailyLimit(1);
            } else {
                strategy.setMaxAttempts(2);
                strategy.setMinIntervalHours(72);
                strategy.setDailyLimit(1);
            }
            strategy.setCreatedAt(LocalDateTime.now());
            strategy.setUpdatedAt(LocalDateTime.now());
            try {
                strategyMapper.insert(strategy);
            } catch (Exception e) {
                log.debug("outreach strategy init skipped org={} tier={}: {}", orgId, tier, e.getMessage());
            }
        }
    }

    private Map<String, MktOutreachStrategy> strategyMap(Long orgId) {
        ensureStrategies(orgId);
        return strategyMapper.selectList(new LambdaQueryWrapper<MktOutreachStrategy>()
                        .eq(MktOutreachStrategy::getOrgId, orgId)).stream()
                .collect(Collectors.toMap(s -> safe(s.getTier()).toUpperCase(), Function.identity(), (a, b) -> a));
    }

    public Map<String, Object> configView(Long orgId) {
        MktOutreachConfig config = ensureConfig(orgId);
        Map<String, MktOutreachStrategy> strategies = strategyMap(orgId);
        boolean smsReady = smsService.ready(orgId);
        Map<String, Object> wecomConfig = wecomCustomerService.configView(orgId, "");
        boolean wecomReady = Boolean.TRUE.equals(wecomConfig.get("ready"))
                && "1".equals(String.valueOf(wecomConfig.get("enabled")));
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("enabled", nvl(config.getEnabled(), 1) == 1);
        view.put("timeWindowStart", safe(config.getTimeWindowStart(), "09:00"));
        view.put("timeWindowEnd", safe(config.getTimeWindowEnd(), "20:00"));
        view.put("requireConsent", nvl(config.getRequireConsent(), 0) == 1);
        view.put("smsCost", config.getSmsCost() == null ? BigDecimal.ZERO : config.getSmsCost());
        view.put("wecomCost", config.getWecomCost() == null ? BigDecimal.ZERO : config.getWecomCost());
        view.put("smsReady", smsReady);
        view.put("wecomReady", wecomReady);
        view.put("withinWindow", inWindow(config, LocalDateTime.now()));
        List<Map<String, Object>> list = new ArrayList<>();
        for (String tier : TIERS) {
            MktOutreachStrategy strategy = strategies.get(tier);
            if (strategy == null) {
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("tier", tier);
            row.put("enabled", nvl(strategy.getEnabled(), 1) == 1);
            row.put("channels", splitChannels(strategy.getChannels()));
            row.put("maxAttempts", nvl(strategy.getMaxAttempts(), 3));
            row.put("minIntervalHours", nvl(strategy.getMinIntervalHours(), 48));
            row.put("dailyLimit", nvl(strategy.getDailyLimit(), 1));
            list.add(row);
        }
        view.put("strategies", list);
        return view;
    }

    public Map<String, Object> saveConfig(Long orgId, Map<String, Object> body) {
        MktOutreachConfig config = ensureConfig(orgId);
        String start = normalizeTime(text(body.get("timeWindowStart")), "09:00");
        String end = normalizeTime(text(body.get("timeWindowEnd")), "20:00");
        config.setEnabled(flag(body.get("enabled"), true) ? 1 : 0);
        config.setTimeWindowStart(start);
        config.setTimeWindowEnd(end);
        config.setRequireConsent(flag(body.get("requireConsent"), false) ? 1 : 0);
        config.setSmsCost(money(body.get("smsCost"), "短信单条成本"));
        config.setWecomCost(money(body.get("wecomCost"), "企微单次触达成本"));
        config.setUpdatedAt(LocalDateTime.now());
        configMapper.updateById(config);
        Map<String, MktOutreachStrategy> strategies = strategyMap(orgId);
        Object rawStrategies = body.get("strategies");
        if (rawStrategies instanceof List<?> list) {
            for (Object raw : list) {
                if (!(raw instanceof Map<?, ?> map)) {
                    continue;
                }
                String tier = text(map.get("tier")).toUpperCase();
                if (!TIERS.contains(tier)) {
                    continue;
                }
                MktOutreachStrategy strategy = strategies.get(tier);
                if (strategy == null) {
                    continue;
                }
                strategy.setEnabled(flag(map.get("enabled"), true) ? 1 : 0);
                List<String> channels = parseChannels(map.get("channels"));
                if (channels.isEmpty()) {
                    throw new BizException(tier + " 层至少选择一个触达渠道");
                }
                strategy.setChannels(String.join(",", channels));
                strategy.setMaxAttempts(clampInt(map.get("maxAttempts"), "最大触达次数", 1, 20, 3));
                strategy.setMinIntervalHours(clampInt(map.get("minIntervalHours"), "最短触达间隔", 1, 720, 48));
                strategy.setDailyLimit(clampInt(map.get("dailyLimit"), "每日触达上限", 1, 10, 1));
                strategy.setUpdatedAt(LocalDateTime.now());
                strategyMapper.updateById(strategy);
            }
        }
        return configView(orgId);
    }

    // ==================== 联系人：分层 / 顾虑 / 授权 / 黑名单 ====================

    public MktOutreachContact ensureContact(Long orgId, Lead lead) {
        if (lead == null || lead.getId() == null) {
            return null;
        }
        MktOutreachContact contact = contactMapper.selectOne(new LambdaQueryWrapper<MktOutreachContact>()
                .eq(MktOutreachContact::getOrgId, orgId)
                .eq(MktOutreachContact::getSubjectType, SUBJECT_LEAD)
                .eq(MktOutreachContact::getSubjectId, lead.getId())
                .last("limit 1"));
        String displayName = notBlank(lead.getParentName()) ? lead.getParentName().trim()
                : (notBlank(lead.getChildName()) ? lead.getChildName().trim() + "家长" : "家长");
        String tier = tierOf(lead);
        String concerns = concernsOf(orgId, lead);
        LocalDateTime now = LocalDateTime.now();
        if (contact == null) {
            contact = new MktOutreachContact();
            contact.setOrgId(orgId);
            contact.setSubjectType(SUBJECT_LEAD);
            contact.setSubjectId(lead.getId());
            contact.setLeadId(lead.getId());
            contact.setName(displayName);
            contact.setPhone(safe(lead.getPhone()).trim());
            contact.setExternalUserId(safe(lead.getExternalUserId()).trim());
            contact.setTier(tier);
            contact.setConcerns(concerns);
            contact.setConsentStatus("UNKNOWN");
            contact.setConsentSource("LEAD_SYNC");
            contact.setOptOut(0);
            contact.setBlacklist(0);
            contact.setCreatedAt(now);
            contact.setUpdatedAt(now);
            contactMapper.insert(contact);
            return contact;
        }
        boolean dirty = false;
        if (!Objects.equals(safe(contact.getName()), displayName)) {
            contact.setName(displayName);
            dirty = true;
        }
        String phone = safe(lead.getPhone()).trim();
        if (!Objects.equals(safe(contact.getPhone()), phone)) {
            contact.setPhone(phone);
            dirty = true;
        }
        String external = safe(lead.getExternalUserId()).trim();
        if (!Objects.equals(safe(contact.getExternalUserId()), external)) {
            contact.setExternalUserId(external);
            dirty = true;
        }
        // 自动分层/顾虑只在空值时补齐，保留人工修正结果
        if (!notBlank(contact.getTier())) {
            contact.setTier(tier);
            dirty = true;
        }
        if (!notBlank(contact.getConcerns()) && notBlank(concerns)) {
            contact.setConcerns(concerns);
            dirty = true;
        }
        if (dirty) {
            contact.setUpdatedAt(now);
            contactMapper.updateById(contact);
        }
        return contact;
    }

    private String tierOf(Lead lead) {
        String level = safe(lead.getIntentLevel()).trim().toUpperCase();
        if ("A".equals(level)) {
            return "A";
        }
        if ("B".equals(level)) {
            return "B";
        }
        if ("C".equals(level) || "D".equals(level)) {
            return "C";
        }
        int score = lead.getIntentScore() == null ? 0 : lead.getIntentScore();
        return score >= 70 ? "A" : score >= 45 ? "B" : "C";
    }

    private String concernsOf(Long orgId, Lead lead) {
        StringBuilder sb = new StringBuilder();
        if (notBlank(lead.getRemark())) {
            sb.append(lead.getRemark()).append(' ');
        }
        if (notBlank(lead.getProfileJson())) {
            sb.append(lead.getProfileJson()).append(' ');
        }
        List<CallLog> calls = callLogMapper.selectList(new LambdaQueryWrapper<CallLog>()
                .eq(CallLog::getLeadId, lead.getId())
                .orderByDesc(CallLog::getId)
                .last("limit 20"));
        for (CallLog call : calls) {
            if (notBlank(call.getObjection())) {
                sb.append(call.getObjection()).append(' ');
            }
            if (notBlank(call.getRemarkRaw())) {
                sb.append(call.getRemarkRaw()).append(' ');
            }
        }
        String text = sb.toString();
        List<String> list = new ArrayList<>();
        if (text.matches("(?s).*(价格|太贵|学费|费用|预算|便宜).*")) {
            list.add("价格贵");
        }
        if (text.matches("(?s).*(师资|老师|教学质量|教得|换老师|专业|水平).*")) {
            list.add("师资担心");
        }
        if (text.matches("(?s).*(时间|没空|太忙|接送|排课|周末没).*")) {
            list.add("时间不合适");
        }
        if (text.matches("(?s).*(效果|没用|有效果|成绩|提升|不确定|学不会).*")) {
            list.add("效果不确定");
        }
        return String.join(",", list);
    }

    public List<Map<String, Object>> listContacts(Long orgId, String keyword, String tier, Boolean blacklisted) {
        List<Lead> leads = dormantLeads(orgId, "");
        Map<Long, WecomCustomerContact> relations = wecomRelations(orgId, leads);
        String kw = safe(keyword).trim().toLowerCase();
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Lead lead : leads) {
            MktOutreachContact contact = ensureContact(orgId, lead);
            if (contact == null) {
                continue;
            }
            if (notBlank(tier) && !tier.trim().equalsIgnoreCase(safe(contact.getTier()))) {
                continue;
            }
            if (blacklisted != null) {
                boolean blocked = nvl(contact.getBlacklist(), 0) == 1 || nvl(contact.getOptOut(), 0) == 1;
                if (blacklisted != blocked) {
                    continue;
                }
            }
            if (notBlank(kw)) {
                String hay = (safe(lead.getChildName()) + " " + safe(lead.getParentName()) + " "
                        + safe(lead.getPhone()) + " " + safe(contact.getConcerns())).toLowerCase();
                if (!hay.contains(kw)) {
                    continue;
                }
            }
            rows.add(contactView(contact, lead, relations.get(lead.getId())));
        }
        return rows;
    }

    private Map<String, Object> contactView(MktOutreachContact contact, Lead lead, WecomCustomerContact relation) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", contact.getId());
        row.put("leadId", lead == null ? contact.getLeadId() : lead.getId());
        row.put("childName", lead == null ? "" : safe(lead.getChildName()));
        row.put("parentName", lead == null ? safe(contact.getName()) : safe(lead.getParentName()));
        row.put("name", safe(contact.getName()));
        row.put("phone", safe(contact.getPhone()));
        row.put("tier", safe(contact.getTier()));
        row.put("concerns", safe(contact.getConcerns()));
        row.put("consentStatus", safe(contact.getConsentStatus(), "UNKNOWN"));
        row.put("consentSource", safe(contact.getConsentSource()));
        row.put("optOut", nvl(contact.getOptOut(), 0) == 1);
        row.put("blacklist", nvl(contact.getBlacklist(), 0) == 1);
        row.put("blacklistReason", safe(contact.getBlacklistReason()));
        row.put("wecomFriend", relation != null);
        row.put("wecomContactId", relation == null ? null : relation.getId());
        row.put("wecomExternalUserId", relation == null ? "" : safe(relation.getExternalUserId()));
        row.put("lastContactAt", contact.getLastContactAt());
        row.put("dormantType", lead == null ? "" : safe(lead.getDormantType()));
        row.put("stage", lead == null ? "" : safe(lead.getStage()));
        row.put("intentLevel", lead == null ? "" : safe(lead.getIntentLevel()));
        return row;
    }

    public Map<String, Object> updateContact(Long orgId, Long id, Map<String, Object> body) {
        MktOutreachContact contact = contactMapper.selectOne(new LambdaQueryWrapper<MktOutreachContact>()
                .eq(MktOutreachContact::getOrgId, orgId)
                .eq(MktOutreachContact::getId, id).last("limit 1"));
        if (contact == null) {
            throw new BizException("触达联系人不存在");
        }
        if (body.containsKey("tier")) {
            String tier = text(body.get("tier")).toUpperCase();
            if (!tier.isEmpty() && !TIERS.contains(tier)) {
                throw new BizException("分层只支持 A / B / C");
            }
            contact.setTier(tier);
        }
        if (body.containsKey("concerns")) {
            String concerns = text(body.get("concerns"));
            if (concerns.length() > 200) {
                throw new BizException("顾虑标签最多 200 个字符");
            }
            contact.setConcerns(concerns);
        }
        if (body.containsKey("consentStatus")) {
            String status = text(body.get("consentStatus")).toUpperCase();
            if (!List.of("UNKNOWN", "GRANTED", "DENIED").contains(status)) {
                throw new BizException("授权状态不合法");
            }
            contact.setConsentStatus(status);
            contact.setConsentSource("MANUAL");
        }
        if (body.containsKey("optOut")) {
            contact.setOptOut(flag(body.get("optOut"), false) ? 1 : 0);
        }
        if (body.containsKey("blacklist")) {
            boolean blocked = flag(body.get("blacklist"), false);
            contact.setBlacklist(blocked ? 1 : 0);
            contact.setBlacklistReason(blocked ? text(body.get("blacklistReason")) : "");
        }
        contact.setUpdatedAt(LocalDateTime.now());
        contactMapper.updateById(contact);
        Lead lead = contact.getLeadId() == null ? null : leadMapper.selectById(contact.getLeadId());
        return contactView(contact, lead, null);
    }

    // ==================== 活动预览 / 创建 ====================

    public Map<String, Object> previewCampaign(Long orgId, Map<String, Object> body) {
        MktOutreachConfig config = ensureConfig(orgId);
        Map<String, MktOutreachStrategy> strategies = strategyMap(orgId);
        String tierFilter = normalizeTierFilter(body.get("tier"));
        LocalDateTime now = LocalDateTime.now();
        boolean withinWindow = inWindow(config, now);
        boolean wecomReady = wecomReady(orgId);
        boolean smsReady = smsService.ready(orgId);
        List<Lead> leads = dormantLeads(orgId, tierFilter);
        Map<Long, WecomCustomerContact> relations = wecomRelations(orgId, leads);
        Map<Long, List<MktOutreachAttempt>> attemptsByLead = attemptsByLead(orgId);
        List<Map<String, Object>> rows = new ArrayList<>();
        Map<String, Object> summary = new LinkedHashMap<>();
        Map<String, Integer> byTier = new LinkedHashMap<>();
        int eligible = 0;
        int skipped = 0;
        int wecomCount = 0;
        int smsCount = 0;
        Map<String, Integer> skipReasons = new LinkedHashMap<>();
        for (Lead lead : leads) {
            MktOutreachContact contact = ensureContact(orgId, lead);
            if (contact == null) {
                continue;
            }
            if (notBlank(tierFilter) && !tierFilter.equalsIgnoreCase(safe(contact.getTier()))) {
                continue;
            }
            Evaluation evaluation = evaluate(config, strategies, contact, lead, relations.get(lead.getId()),
                    attemptsByLead.getOrDefault(lead.getId(), List.of()), wecomReady, smsReady, withinWindow, now);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("leadId", lead.getId());
            row.put("contactId", contact.getId());
            row.put("childName", safe(lead.getChildName()));
            row.put("parentName", safe(lead.getParentName()));
            row.put("phone", safe(contact.getPhone()));
            row.put("tier", safe(contact.getTier()));
            row.put("concerns", safe(contact.getConcerns()));
            row.put("eligible", evaluation.eligible());
            row.put("channel", evaluation.channel());
            row.put("reason", evaluation.reason());
            rows.add(row);
            byTier.merge(safe(contact.getTier(), "C"), 1, Integer::sum);
            if (evaluation.eligible()) {
                eligible++;
                if (CHANNEL_WECOM.equals(evaluation.channel())) {
                    wecomCount++;
                } else if (CHANNEL_SMS.equals(evaluation.channel())) {
                    smsCount++;
                }
            } else {
                skipped++;
                skipReasons.merge(evaluation.reason(), 1, Integer::sum);
            }
        }
        summary.put("total", rows.size());
        summary.put("eligible", eligible);
        summary.put("skipped", skipped);
        summary.put("wecomCount", wecomCount);
        summary.put("smsCount", smsCount);
        summary.put("byTier", byTier);
        summary.put("skipReasons", skipReasons);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("summary", summary);
        result.put("items", rows.stream().limit(200).toList());
        result.put("withinWindow", withinWindow);
        result.put("timeWindowStart", safe(config.getTimeWindowStart(), "09:00"));
        result.put("timeWindowEnd", safe(config.getTimeWindowEnd(), "20:00"));
        result.put("wecomReady", wecomReady);
        result.put("smsReady", smsReady);
        result.put("requireConsent", nvl(config.getRequireConsent(), 0) == 1);
        return result;
    }

    public Map<String, Object> createCampaign(Long orgId, Long userId, Map<String, Object> body) {
        MktOutreachConfig config = ensureConfig(orgId);
        if (nvl(config.getEnabled(), 1) != 1) {
            throw new BizException("请先在策略配置中启用主动触达");
        }
        LocalDateTime now = LocalDateTime.now();
        if (!inWindow(config, now)) {
            throw new BizException("当前不在触达时间窗（" + safe(config.getTimeWindowStart(), "09:00")
                    + "-" + safe(config.getTimeWindowEnd(), "20:00") + "）内，请调整时间窗或稍后再发送");
        }
        String name = text(body.get("name"));
        if (name.isEmpty()) {
            name = "沉睡客户主动触达-" + LocalDate.now();
        }
        if (name.length() > 100) {
            name = name.substring(0, 100);
        }
        String tierFilter = normalizeTierFilter(body.get("tier"));
        Map<String, MktOutreachStrategy> strategies = strategyMap(orgId);
        boolean wecomReady = wecomReady(orgId);
        boolean smsReady = smsService.ready(orgId);
        List<Lead> leads = dormantLeads(orgId, tierFilter);
        Map<Long, WecomCustomerContact> relations = wecomRelations(orgId, leads);
        Map<Long, List<MktOutreachAttempt>> attemptsByLead = attemptsByLead(orgId);
        List<Candidate> candidates = new ArrayList<>();
        int skippedEligibility = 0;
        for (Lead lead : leads) {
            MktOutreachContact contact = ensureContact(orgId, lead);
            if (contact == null) {
                continue;
            }
            if (notBlank(tierFilter) && !tierFilter.equalsIgnoreCase(safe(contact.getTier()))) {
                continue;
            }
            Evaluation evaluation = evaluate(config, strategies, contact, lead, relations.get(lead.getId()),
                    attemptsByLead.getOrDefault(lead.getId(), List.of()), wecomReady, smsReady, true, now);
            if (evaluation.eligible()) {
                candidates.add(new Candidate(lead, contact, contact.getTier(), safe(contact.getConcerns()),
                        evaluation.channel(), relations.get(lead.getId())));
            } else {
                skippedEligibility++;
            }
        }
        if (candidates.isEmpty()) {
            throw new BizException("当前没有符合策略的沉睡客户（可能未到间隔、已达最大次数、退订/黑名单或无可用渠道）");
        }
        MktOutreachCampaign campaign = new MktOutreachCampaign();
        campaign.setOrgId(orgId);
        campaign.setName(name);
        campaign.setTierFilter(tierFilter);
        campaign.setStatus("RUNNING");
        campaign.setTotalCount(candidates.size());
        campaign.setSentCount(0);
        campaign.setFailedCount(0);
        campaign.setPendingCount(0);
        campaign.setClickCount(0);
        campaign.setReplyCount(0);
        campaign.setIntentCount(0);
        campaign.setInviteCount(0);
        campaign.setDealCount(0);
        campaign.setSkippedCount(skippedEligibility);
        campaign.setCost(BigDecimal.ZERO);
        campaign.setCreatedBy(userId);
        campaign.setCreatedAt(now);
        campaign.setUpdatedAt(now);
        campaignMapper.insert(campaign);

        List<String> errors = new ArrayList<>();
        int attemptCreated = 0;
        // 1) 企微群发：按 分层 + 顾虑 分群，复用现有客户群发任务（员工确认 + 回执）
        List<Candidate> wecomCandidates = candidates.stream()
                .filter(c -> CHANNEL_WECOM.equals(c.channel())).toList();
        Map<String, List<Candidate>> wecomGroups = wecomCandidates.stream()
                .collect(Collectors.groupingBy(c -> safe(c.tier(), "C") + "|" + concernKey(c.concerns()),
                        LinkedHashMap::new, Collectors.toList()));
        for (Map.Entry<String, List<Candidate>> entry : wecomGroups.entrySet()) {
            List<Candidate> group = entry.getValue();
            if (group.isEmpty()) {
                continue;
            }
            String tier = group.get(0).tier();
            String concerns = group.get(0).concerns();
            String content = generateContent(tier, concerns, CHANNEL_WECOM);
            MktOutreachLink link = createLink(orgId, campaign.getId(), null, null, null, now);
            String linkUrl = trimSlash(publicBaseUrl) + "/o/" + link.getCode();
            List<String> externalIds = group.stream()
                    .map(c -> safe(c.relation() == null ? "" : c.relation().getExternalUserId()).trim())
                    .filter(s -> !s.isEmpty()).distinct().toList();
            if (externalIds.isEmpty()) {
                continue;
            }
            try {
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("title", name);
                payload.put("content", content);
                payload.put("linkUrl", linkUrl);
                payload.put("linkTitle", "查看详情");
                payload.put("externalUserIds", externalIds);
                Map<String, Object> result = wecomCustomerService.createGroupSend(orgId, userId, payload);
                Object rawTasks = result.get("tasks");
                Set<Long> taskIds = new LinkedHashSet<>();
                if (rawTasks instanceof List<?> list) {
                    for (Object rawTask : list) {
                        if (rawTask instanceof Map<?, ?> taskMap && taskMap.get("id") != null) {
                            taskIds.add(Long.valueOf(String.valueOf(taskMap.get("id"))));
                        }
                    }
                }
                for (Long taskId : taskIds) {
                    List<WecomGroupSendResult> results = wecomGroupSendResultMapper.selectList(
                            new LambdaQueryWrapper<WecomGroupSendResult>()
                                    .eq(WecomGroupSendResult::getOrgId, orgId)
                                    .eq(WecomGroupSendResult::getTaskId, taskId));
                    for (WecomGroupSendResult row : results) {
                        Lead lead = row.getLeadId() == null ? null : leadMapper.selectById(row.getLeadId());
                        if (lead == null) {
                            continue;
                        }
                        MktOutreachContact contact = ensureContact(orgId, lead);
                        boolean failed = "FAILED".equalsIgnoreCase(row.getSendStatus());
                        MktOutreachAttempt attempt = new MktOutreachAttempt();
                        attempt.setOrgId(orgId);
                        attempt.setCampaignId(campaign.getId());
                        attempt.setContactId(contact == null ? null : contact.getId());
                        attempt.setLeadId(lead.getId());
                        attempt.setTier(contact == null ? tier : safe(contact.getTier(), tier));
                        attempt.setConcerns(contact == null ? concerns : safe(contact.getConcerns(), concerns));
                        attempt.setChannel(CHANNEL_WECOM);
                        attempt.setStatus(failed ? ATTEMPT_FAILED : ATTEMPT_PENDING);
                        attempt.setContent(content);
                        attempt.setLinkCode(link.getCode());
                        attempt.setExternalTaskId(taskId);
                        attempt.setCost(BigDecimal.ZERO);
                        attempt.setFailReason(failed ? safe(row.getFailReason(), "企业微信创建群发任务失败") : "");
                        attempt.setScheduledAt(now);
                        attempt.setCreatedAt(now);
                        attempt.setUpdatedAt(now);
                        attemptMapper.insert(attempt);
                        attemptCreated++;
                        event(orgId, lead.getId(), campaign.getId(), attempt.getId(), CHANNEL_WECOM,
                                "SEND", BigDecimal.ZERO, "创建企微群发任务 #" + taskId, null);
                        if (failed) {
                            event(orgId, lead.getId(), campaign.getId(), attempt.getId(), CHANNEL_WECOM,
                                    "FAILED", BigDecimal.ZERO, attempt.getFailReason(), null);
                        }
                        touchLeadOutreach(orgId, lead, now);
                    }
                }
            } catch (Exception e) {
                errors.add("企微群发失败：" + e.getMessage());
                log.warn("outreach wecom group create failed org={} campaign={} group={}: {}",
                        orgId, campaign.getId(), entry.getKey(), e.getMessage());
            }
        }
        // 2) 短信：逐条发送，每人唯一短链；AI 文案按 分层 + 顾虑 缓存
        Map<String, String> smsContentCache = new LinkedHashMap<>();
        for (Candidate candidate : candidates) {
            if (!CHANNEL_SMS.equals(candidate.channel())) {
                continue;
            }
            String phone = safe(candidate.contact().getPhone()).trim();
            if (!phone.matches("^1\\d{10}$")) {
                continue;
            }
            String cacheKey = safe(candidate.tier(), "C") + "|" + concernKey(candidate.concerns());
            String baseContent = smsContentCache.computeIfAbsent(cacheKey,
                    k -> generateContent(candidate.tier(), candidate.concerns(), CHANNEL_SMS));
            MktOutreachLink link = createLink(orgId, campaign.getId(), null, candidate.lead().getId(),
                    candidate.contact().getId(), now);
            String linkUrl = trimSlash(publicBaseUrl) + "/o/" + link.getCode();
            String content = baseContent + " " + linkUrl;
            MktOutreachAttempt attempt = new MktOutreachAttempt();
            attempt.setOrgId(orgId);
            attempt.setCampaignId(campaign.getId());
            attempt.setContactId(candidate.contact().getId());
            attempt.setLeadId(candidate.lead().getId());
            attempt.setTier(candidate.tier());
            attempt.setConcerns(candidate.concerns());
            attempt.setChannel(CHANNEL_SMS);
            attempt.setStatus(ATTEMPT_PENDING);
            attempt.setContent(content);
            attempt.setLinkCode(link.getCode());
            attempt.setCost(BigDecimal.ZERO);
            attempt.setScheduledAt(now);
            attempt.setCreatedAt(now);
            attempt.setUpdatedAt(now);
            attemptMapper.insert(attempt);
            attemptCreated++;
            link.setAttemptId(attempt.getId());
            linkMapper.updateById(link);
            event(orgId, candidate.lead().getId(), campaign.getId(), attempt.getId(), CHANNEL_SMS,
                    "SEND", BigDecimal.ZERO, "提交短信发送", null);
            try {
                boolean sent = smsService.sendText(orgId, null, phone, name, content);
                if (sent) {
                    attempt.setStatus(ATTEMPT_SENT);
                    attempt.setSentAt(now);
                    attempt.setCost(nvlMoney(config.getSmsCost()));
                    event(orgId, candidate.lead().getId(), campaign.getId(), attempt.getId(), CHANNEL_SMS,
                            "SENT", attempt.getCost(), "短信已提交", null);
                    touchLeadOutreach(orgId, candidate.lead(), now);
                } else {
                    attempt.setStatus(ATTEMPT_FAILED);
                    attempt.setFailReason("短信未提交：通道未配置或发送失败");
                    event(orgId, candidate.lead().getId(), campaign.getId(), attempt.getId(), CHANNEL_SMS,
                            "FAILED", BigDecimal.ZERO, attempt.getFailReason(), null);
                }
            } catch (Exception e) {
                attempt.setStatus(ATTEMPT_FAILED);
                String reason = e.getMessage() == null ? "短信发送异常" : e.getMessage();
                attempt.setFailReason(reason.length() > 280 ? reason.substring(0, 280) : reason);
                event(orgId, candidate.lead().getId(), campaign.getId(), attempt.getId(), CHANNEL_SMS,
                        "FAILED", BigDecimal.ZERO, attempt.getFailReason(), null);
                errors.add("短信发送失败：" + reason);
            }
            attempt.setUpdatedAt(LocalDateTime.now());
            attemptMapper.updateById(attempt);
        }
        campaign.setTotalCount(attemptCreated + skippedEligibility + Math.max(0, candidates.size() - attemptCreated));
        campaign.setSkippedCount(skippedEligibility + Math.max(0, candidates.size() - attemptCreated));
        campaign.setUpdatedAt(LocalDateTime.now());
        campaignMapper.updateById(campaign);
        recomputeCampaign(orgId, campaign.getId());
        Map<String, Object> detail = campaignDetail(orgId, campaign.getId());
        detail.put("errors", errors);
        detail.put("message", "活动已创建：共 " + attemptCreated + " 条触达尝试"
                + (errors.isEmpty() ? "" : "，部分渠道失败 " + errors.size() + " 项"));
        return detail;
    }

    // ==================== 评估与频控 ====================

    private Evaluation evaluate(MktOutreachConfig config, Map<String, MktOutreachStrategy> strategies,
                                MktOutreachContact contact, Lead lead, WecomCustomerContact relation,
                                List<MktOutreachAttempt> attempts, boolean wecomReady, boolean smsReady,
                                boolean withinWindow, LocalDateTime now) {
        if (nvl(contact.getOptOut(), 0) == 1) {
            return Evaluation.skip("已退订");
        }
        if (nvl(contact.getBlacklist(), 0) == 1) {
            return Evaluation.skip("黑名单");
        }
        String consent = safe(contact.getConsentStatus(), "UNKNOWN").toUpperCase();
        if ("DENIED".equals(consent)) {
            return Evaluation.skip("已拒绝授权");
        }
        if (nvl(config.getRequireConsent(), 0) == 1 && !"GRANTED".equals(consent)) {
            return Evaluation.skip("未获得营销授权");
        }
        String tier = safe(contact.getTier(), tierOf(lead));
        MktOutreachStrategy strategy = strategies.get(tier);
        if (strategy == null || nvl(strategy.getEnabled(), 1) != 1) {
            return Evaluation.skip("该分层策略未启用");
        }
        if (!withinWindow) {
            return Evaluation.skip("不在发送时间窗");
        }
        int maxAttempts = nvl(strategy.getMaxAttempts(), 3);
        if (attempts.size() >= maxAttempts) {
            return Evaluation.skip("已达最大触达次数");
        }
        MktOutreachAttempt last = attempts.stream()
                .max(Comparator.comparing(a -> a.getCreatedAt() == null ? LocalDateTime.MIN : a.getCreatedAt()))
                .orElse(null);
        if (last != null && last.getCreatedAt() != null) {
            int hours = nvl(strategy.getMinIntervalHours(), 48);
            if (last.getCreatedAt().plusHours(hours).isAfter(now)) {
                return Evaluation.skip("未到下次可触达时间");
            }
        }
        LocalDate today = now.toLocalDate();
        long todayCount = attempts.stream()
                .filter(a -> a.getCreatedAt() != null && a.getCreatedAt().toLocalDate().equals(today))
                .count();
        if (todayCount >= nvl(strategy.getDailyLimit(), 1)) {
            return Evaluation.skip("今日已达触达上限");
        }
        List<String> channels = splitChannels(strategy.getChannels());
        boolean hasWecomRelation = relation != null && notBlank(relation.getExternalUserId());
        String phone = safe(contact.getPhone()).trim();
        boolean validPhone = phone.matches("^1\\d{10}$");
        if (channels.contains(CHANNEL_WECOM) && wecomReady && hasWecomRelation) {
            return Evaluation.ok(CHANNEL_WECOM);
        }
        if (channels.contains(CHANNEL_SMS) && smsReady && validPhone) {
            return Evaluation.ok(CHANNEL_SMS);
        }
        if (channels.contains(CHANNEL_WECOM) && wecomReady && !hasWecomRelation
                && !(channels.contains(CHANNEL_SMS) && smsReady && validPhone)) {
            return Evaluation.skip(validPhone ? "未绑定企微好友且无可用短信渠道" : "未绑定企微好友且手机号无效");
        }
        if (channels.contains(CHANNEL_SMS) && !smsReady && !(channels.contains(CHANNEL_WECOM) && wecomReady && hasWecomRelation)) {
            return Evaluation.skip("短信通道未配置");
        }
        return Evaluation.skip("无可用触达渠道");
    }

    private Map<Long, List<MktOutreachAttempt>> attemptsByLead(Long orgId) {
        List<MktOutreachAttempt> attempts = attemptMapper.selectList(new LambdaQueryWrapper<MktOutreachAttempt>()
                .eq(MktOutreachAttempt::getOrgId, orgId)
                .ne(MktOutreachAttempt::getStatus, ATTEMPT_SKIPPED)
                .orderByAsc(MktOutreachAttempt::getId));
        Map<Long, List<MktOutreachAttempt>> map = new LinkedHashMap<>();
        for (MktOutreachAttempt attempt : attempts) {
            if (attempt.getLeadId() == null) {
                continue;
            }
            map.computeIfAbsent(attempt.getLeadId(), k -> new ArrayList<>()).add(attempt);
        }
        return map;
    }

    private List<Lead> dormantLeads(Long orgId, String tierFilter) {
        LambdaQueryWrapper<Lead> query = new LambdaQueryWrapper<Lead>()
                .eq(Lead::getOrgId, orgId)
                .eq(Lead::getDeleted, 0)
                .eq(Lead::getDormantFlag, 1)
                .isNotNull(Lead::getOwnerId)
                .notIn(Lead::getStage, List.of("SIGNED", "LOST"))
                .isNull(Lead::getStudentId)
                .orderByDesc(Lead::getDormantAt)
                .orderByDesc(Lead::getId);
        leadTestDataFilter.exclude(query);
        List<Lead> leads = leadMapper.selectList(query);
        return leads;
    }

    private Map<Long, WecomCustomerContact> wecomRelations(Long orgId, List<Lead> leads) {
        if (leads == null || leads.isEmpty()) {
            return Map.of();
        }
        List<Long> ids = leads.stream().map(Lead::getId).filter(Objects::nonNull).toList();
        List<WecomCustomerContact> rows = wecomCustomerContactMapper.selectList(new LambdaQueryWrapper<WecomCustomerContact>()
                .eq(WecomCustomerContact::getOrgId, orgId)
                .eq(WecomCustomerContact::getStatus, "ACTIVE")
                .in(WecomCustomerContact::getLeadId, ids));
        Map<Long, WecomCustomerContact> byLead = new LinkedHashMap<>();
        rows.stream()
                .sorted(Comparator.comparing((WecomCustomerContact c) ->
                        c.getLastInteractionAt() == null ? LocalDateTime.MIN : c.getLastInteractionAt())
                        .thenComparing(c -> c.getId() == null ? 0L : c.getId()))
                .forEach(c -> byLead.put(c.getLeadId(), c));
        // 兼容早期线索 externalUserId 与客户关系未绑定 leadId 的情况
        Set<Long> missing = new LinkedHashSet<>();
        for (Lead lead : leads) {
            if (!byLead.containsKey(lead.getId()) && notBlank(lead.getExternalUserId())) {
                missing.add(lead.getId());
            }
        }
        if (!missing.isEmpty()) {
            List<String> externalIds = leads.stream().filter(l -> missing.contains(l.getId()))
                    .map(l -> safe(l.getExternalUserId()).trim()).filter(s -> !s.isEmpty()).distinct().toList();
            if (!externalIds.isEmpty()) {
                List<WecomCustomerContact> extra = wecomCustomerContactMapper.selectList(
                        new LambdaQueryWrapper<WecomCustomerContact>()
                                .eq(WecomCustomerContact::getOrgId, orgId)
                                .eq(WecomCustomerContact::getStatus, "ACTIVE")
                                .in(WecomCustomerContact::getExternalUserId, externalIds));
                Map<String, WecomCustomerContact> byExternal = new LinkedHashMap<>();
                extra.stream()
                        .sorted(Comparator.comparing((WecomCustomerContact c) ->
                                c.getLastInteractionAt() == null ? LocalDateTime.MIN : c.getLastInteractionAt()))
                        .forEach(c -> byExternal.put(c.getExternalUserId(), c));
                for (Lead lead : leads) {
                    if (!byLead.containsKey(lead.getId()) && missing.contains(lead.getId())) {
                        WecomCustomerContact found = byExternal.get(safe(lead.getExternalUserId()).trim());
                        if (found != null) {
                            byLead.put(lead.getId(), found);
                        }
                    }
                }
            }
        }
        return byLead;
    }

    private boolean wecomReady(Long orgId) {
        Map<String, Object> view = wecomCustomerService.configView(orgId, "");
        return Boolean.TRUE.equals(view.get("ready")) && "1".equals(String.valueOf(view.get("enabled")));
    }

    // ==================== 手动绑定企微好友（客户联系关系） ====================

    /**
     * 可绑定到线索的企微好友：来自客户联系（WecomCustomerContact，状态 ACTIVE）。
     * 注意：线索详情里「绑定微信客户」绑定的是微信客服会话（wmr...），不能用于企业群发，主动触达必须绑定客户联系好友。
     */
    public List<Map<String, Object>> wecomFriendCandidates(Long orgId, Long leadId, String keyword) {
        String kw = safe(keyword).trim();
        LambdaQueryWrapper<WecomCustomerContact> query = new LambdaQueryWrapper<WecomCustomerContact>()
                .eq(WecomCustomerContact::getOrgId, orgId)
                .eq(WecomCustomerContact::getStatus, "ACTIVE");
        if (!kw.isEmpty()) {
            query.and(w -> w.like(WecomCustomerContact::getName, kw)
                    .or().like(WecomCustomerContact::getPhone, kw)
                    .or().like(WecomCustomerContact::getExternalUserId, kw));
        }
        query.orderByDesc(WecomCustomerContact::getLastInteractionAt)
                .orderByDesc(WecomCustomerContact::getId)
                .last("limit 500");
        List<WecomCustomerContact> rows = wecomCustomerContactMapper.selectList(query);
        Set<Long> leadIds = rows.stream().map(WecomCustomerContact::getLeadId)
                .filter(Objects::nonNull).collect(Collectors.toCollection(LinkedHashSet::new));
        Map<Long, Lead> leads = new LinkedHashMap<>();
        if (!leadIds.isEmpty()) {
            for (Lead lead : leadMapper.selectBatchIds(leadIds)) {
                leads.put(lead.getId(), lead);
            }
        }
        Set<Long> staffIds = rows.stream().map(WecomCustomerContact::getStaffId)
                .filter(Objects::nonNull).collect(Collectors.toCollection(LinkedHashSet::new));
        Map<Long, SysUser> staffs = new LinkedHashMap<>();
        if (!staffIds.isEmpty()) {
            for (SysUser user : userMapper.selectBatchIds(staffIds)) {
                staffs.put(user.getId(), user);
            }
        }
        List<Map<String, Object>> result = new ArrayList<>();
        for (WecomCustomerContact contact : rows) {
            String name = safe(contact.getName()).trim();
            if (name.isEmpty()) {
                name = "微信客户" + tail(contact.getExternalUserId());
            }
            String phone = safe(contact.getPhone()).trim();
            Lead bound = contact.getLeadId() == null ? null : leads.get(contact.getLeadId());
            String leadName = bound == null ? "" : leadLabel(bound);
            SysUser staff = contact.getStaffId() == null ? null : staffs.get(contact.getStaffId());
            String staffName = staff != null ? safe(staff.getName()) : safe(contact.getStaffUserId());
            boolean boundToCurrent = leadId != null && Objects.equals(contact.getLeadId(), leadId);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", contact.getId());
            row.put("externalUserId", safe(contact.getExternalUserId()));
            row.put("name", name);
            row.put("phone", phone);
            row.put("staffName", staffName);
            row.put("leadId", contact.getLeadId());
            row.put("leadName", leadName);
            row.put("boundToCurrent", boundToCurrent);
            row.put("available", contact.getLeadId() == null || boundToCurrent);
            row.put("lastInteractionAt", contact.getLastInteractionAt());
            row.put("addTime", contact.getAddTime());
            result.add(row);
        }
        return result;
    }

    public Map<String, Object> bindWecomFriend(Long orgId, Long leadId, Long contactId, boolean force) {
        Lead lead = leadId == null ? null : leadMapper.selectById(leadId);
        if (lead == null || !Objects.equals(lead.getOrgId(), orgId) || nvl(lead.getDeleted(), 0) == 1) {
            throw new BizException("线索不存在或已删除");
        }
        WecomCustomerContact contact = contactId == null ? null : wecomCustomerContactMapper.selectById(contactId);
        if (contact == null || !Objects.equals(contact.getOrgId(), orgId)) {
            throw new BizException("企微好友不存在");
        }
        if (!"ACTIVE".equalsIgnoreCase(safe(contact.getStatus()))) {
            throw new BizException("该客户当前不是有效企微好友（待验证或已删除），无法用于企微群发");
        }
        Long oldLeadId = contact.getLeadId();
        if (oldLeadId != null && !Objects.equals(oldLeadId, leadId) && !force) {
            Lead bound = leadMapper.selectById(oldLeadId);
            throw new BizException("该企微好友已绑定线索「" + leadLabel(bound) + "」，请确认后转移到当前线索");
        }
        LocalDateTime now = LocalDateTime.now();
        wecomCustomerContactMapper.update(null, new LambdaUpdateWrapper<WecomCustomerContact>()
                .eq(WecomCustomerContact::getId, contact.getId())
                .set(WecomCustomerContact::getLeadId, leadId)
                .set(WecomCustomerContact::getUpdatedAt, now));
        log.info("outreach bind wecom friend org={} lead={} contact={} external={} oldLead={} force={}",
                orgId, leadId, contact.getId(), contact.getExternalUserId(), oldLeadId, force);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("leadId", leadId);
        result.put("contactId", contact.getId());
        result.put("message", (force && oldLeadId != null && !Objects.equals(oldLeadId, leadId) ? "已转移绑定企微好友「" : "已绑定企微好友「")
                + (notBlank(contact.getName()) ? contact.getName() : leadLabel(lead)) + "」");
        return result;
    }

    public Map<String, Object> unbindWecomFriend(Long orgId, Long leadId, Long contactId) {
        WecomCustomerContact contact = contactId == null ? null : wecomCustomerContactMapper.selectById(contactId);
        if (contact == null || !Objects.equals(contact.getOrgId(), orgId)) {
            throw new BizException("企微好友不存在");
        }
        if (!Objects.equals(contact.getLeadId(), leadId)) {
            throw new BizException("该企微好友未绑定到当前线索");
        }
        wecomCustomerContactMapper.update(null, new LambdaUpdateWrapper<WecomCustomerContact>()
                .eq(WecomCustomerContact::getId, contact.getId())
                .set(WecomCustomerContact::getLeadId, null)
                .set(WecomCustomerContact::getUpdatedAt, LocalDateTime.now()));
        log.info("outreach unbind wecom friend org={} lead={} contact={}", orgId, leadId, contact.getId());
        return Map.of("message", "已解绑企微好友");
    }

    private String leadLabel(Lead lead) {
        if (lead == null) {
            return "";
        }
        if (notBlank(lead.getChildName())) {
            return lead.getChildName().trim();
        }
        if (notBlank(lead.getParentName())) {
            return lead.getParentName().trim();
        }
        return "线索#" + lead.getId();
    }

    private String tail(String value) {
        String text = safe(value);
        return text.length() <= 6 ? text : text.substring(text.length() - 6);
    }

    // ==================== 活动查询 / 同步 / 回复 ====================

    public List<Map<String, Object>> listCampaigns(Long orgId) {
        List<MktOutreachCampaign> list = campaignMapper.selectList(new LambdaQueryWrapper<MktOutreachCampaign>()
                .eq(MktOutreachCampaign::getOrgId, orgId)
                .orderByDesc(MktOutreachCampaign::getId)
                .last("limit 50"));
        return list.stream().map(c -> campaignView(orgId, c)).toList();
    }

    public Map<String, Object> campaignDetail(Long orgId, Long id) {
        MktOutreachCampaign campaign = requireCampaign(orgId, id);
        Map<String, Object> view = campaignView(orgId, campaign);
        List<MktOutreachAttempt> attempts = attemptMapper.selectList(new LambdaQueryWrapper<MktOutreachAttempt>()
                .eq(MktOutreachAttempt::getOrgId, orgId)
                .eq(MktOutreachAttempt::getCampaignId, id)
                .orderByDesc(MktOutreachAttempt::getId));
        List<Long> leadIds = attempts.stream().map(MktOutreachAttempt::getLeadId)
                .filter(Objects::nonNull).distinct().toList();
        Map<Long, Lead> leads = new LinkedHashMap<>();
        if (!leadIds.isEmpty()) {
            for (Lead lead : leadMapper.selectBatchIds(leadIds)) {
                leads.put(lead.getId(), lead);
            }
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        for (MktOutreachAttempt attempt : attempts) {
            Lead lead = attempt.getLeadId() == null ? null : leads.get(attempt.getLeadId());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", attempt.getId());
            row.put("leadId", attempt.getLeadId());
            row.put("childName", lead == null ? "" : safe(lead.getChildName()));
            row.put("parentName", lead == null ? "" : safe(lead.getParentName()));
            row.put("phone", lead == null ? "" : safe(lead.getPhone()));
            row.put("tier", safe(attempt.getTier()));
            row.put("concerns", safe(attempt.getConcerns()));
            row.put("channel", safe(attempt.getChannel()));
            row.put("status", safe(attempt.getStatus()));
            row.put("content", safe(attempt.getContent()));
            row.put("linkCode", safe(attempt.getLinkCode()));
            row.put("linkUrl", notBlank(attempt.getLinkCode())
                    ? trimSlash(publicBaseUrl) + "/o/" + attempt.getLinkCode() : "");
            row.put("externalTaskId", attempt.getExternalTaskId());
            row.put("cost", attempt.getCost() == null ? BigDecimal.ZERO : attempt.getCost());
            row.put("failReason", safe(attempt.getFailReason()));
            row.put("sentAt", attempt.getSentAt());
            row.put("repliedAt", attempt.getRepliedAt());
            row.put("createdAt", attempt.getCreatedAt());
            row.put("repliable", List.of(ATTEMPT_PENDING, ATTEMPT_SENT).contains(safe(attempt.getStatus())));
            rows.add(row);
        }
        view.put("attempts", rows);
        return view;
    }

    private Map<String, Object> campaignView(Long orgId, MktOutreachCampaign campaign) {
        int sent = nvl(campaign.getSentCount(), 0);
        int replied = nvl(campaign.getReplyCount(), 0);
        int invited = nvl(campaign.getInviteCount(), 0);
        int deals = nvl(campaign.getDealCount(), 0);
        BigDecimal cost = campaign.getCost() == null ? BigDecimal.ZERO : campaign.getCost();
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", campaign.getId());
        view.put("name", safe(campaign.getName()));
        view.put("tierFilter", safe(campaign.getTierFilter()));
        view.put("status", safe(campaign.getStatus()));
        view.put("totalCount", nvl(campaign.getTotalCount(), 0));
        view.put("sentCount", sent);
        view.put("failedCount", nvl(campaign.getFailedCount(), 0));
        view.put("pendingCount", nvl(campaign.getPendingCount(), 0));
        view.put("skippedCount", nvl(campaign.getSkippedCount(), 0));
        view.put("clickCount", nvl(campaign.getClickCount(), 0));
        view.put("replyCount", replied);
        view.put("intentCount", nvl(campaign.getIntentCount(), 0));
        view.put("inviteCount", invited);
        view.put("dealCount", deals);
        view.put("cost", cost);
        view.put("replyRate", rate(replied, sent));
        view.put("inviteRate", rate(invited, sent));
        view.put("dealRate", rate(deals, sent));
        view.put("createdAt", campaign.getCreatedAt());
        view.put("updatedAt", campaign.getUpdatedAt());
        return view;
    }

    public Map<String, Object> syncCampaign(Long orgId, Long campaignId) {
        MktOutreachCampaign campaign = requireCampaign(orgId, campaignId);
        MktOutreachConfig config = ensureConfig(orgId);
        BigDecimal wecomCost = nvlMoney(config.getWecomCost());
        List<MktOutreachAttempt> attempts = attemptMapper.selectList(new LambdaQueryWrapper<MktOutreachAttempt>()
                .eq(MktOutreachAttempt::getOrgId, orgId)
                .eq(MktOutreachAttempt::getCampaignId, campaignId));
        Set<Long> taskIds = attempts.stream()
                .filter(a -> CHANNEL_WECOM.equals(a.getChannel()) && a.getExternalTaskId() != null)
                .map(MktOutreachAttempt::getExternalTaskId)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        List<String> errors = new ArrayList<>();
        for (Long taskId : taskIds) {
            try {
                wecomCustomerService.syncGroupSendTask(orgId, taskId);
            } catch (Exception e) {
                errors.add("企微任务 #" + taskId + " 同步失败：" + e.getMessage());
                log.warn("outreach sync wecom task failed org={} task={}: {}", orgId, taskId, e.getMessage());
            }
        }
        Map<Long, Map<String, WecomGroupSendResult>> resultByTask = new LinkedHashMap<>();
        if (!taskIds.isEmpty()) {
            List<WecomGroupSendResult> results = wecomGroupSendResultMapper.selectList(
                    new LambdaQueryWrapper<WecomGroupSendResult>()
                            .eq(WecomGroupSendResult::getOrgId, orgId)
                            .in(WecomGroupSendResult::getTaskId, taskIds));
            for (WecomGroupSendResult row : results) {
                resultByTask.computeIfAbsent(row.getTaskId(), k -> new LinkedHashMap<>())
                        .put(row.getExternalUserId(), row);
            }
        }
        LocalDateTime now = LocalDateTime.now();
        for (MktOutreachAttempt attempt : attempts) {
            if (!CHANNEL_WECOM.equals(attempt.getChannel()) || attempt.getExternalTaskId() == null) {
                continue;
            }
            if (List.of(ATTEMPT_REPLIED, "OPT_OUT").contains(safe(attempt.getStatus()))) {
                continue;
            }
            Map<String, WecomGroupSendResult> map = resultByTask.get(attempt.getExternalTaskId());
            if (map == null) {
                continue;
            }
            MktOutreachContact contact = attempt.getContactId() == null ? null : contactMapper.selectById(attempt.getContactId());
            String externalId = contact == null ? "" : safe(contact.getExternalUserId()).trim();
            WecomGroupSendResult result = map.get(externalId);
            if (result == null) {
                continue;
            }
            String resultStatus = safe(result.getSendStatus()).toUpperCase();
            if ("SENT".equals(resultStatus) && !ATTEMPT_SENT.equals(attempt.getStatus())) {
                attempt.setStatus(ATTEMPT_SENT);
                attempt.setSentAt(result.getSentAt() == null ? now : result.getSentAt());
                attempt.setCost(wecomCost);
                attempt.setFailReason("");
                attempt.setUpdatedAt(now);
                attemptMapper.updateById(attempt);
                if (contact != null) {
                    contact.setLastContactAt(now);
                    contact.setUpdatedAt(now);
                    contactMapper.updateById(contact);
                }
                if (!eventExists(orgId, attempt.getId(), "SENT")) {
                    event(orgId, attempt.getLeadId(), campaignId, attempt.getId(), CHANNEL_WECOM,
                            "SENT", wecomCost, "员工已确认并发送成功", null);
                }
            } else if ("FAILED".equals(resultStatus) && !ATTEMPT_FAILED.equals(attempt.getStatus())) {
                attempt.setStatus(ATTEMPT_FAILED);
                attempt.setFailReason(safe(result.getFailReason(), "群发发送失败"));
                attempt.setCost(BigDecimal.ZERO);
                attempt.setUpdatedAt(now);
                attemptMapper.updateById(attempt);
                if (!eventExists(orgId, attempt.getId(), "FAILED")) {
                    event(orgId, attempt.getLeadId(), campaignId, attempt.getId(), CHANNEL_WECOM,
                            "FAILED", BigDecimal.ZERO, attempt.getFailReason(), null);
                }
            }
        }
        syncOutcomeEvents(orgId, campaignId);
        recomputeCampaign(orgId, campaignId);
        Map<String, Object> detail = campaignDetail(orgId, campaignId);
        detail.put("errors", errors);
        return detail;
    }

    public Map<String, Object> markReply(Long orgId, Long attemptId, Long userId, Map<String, Object> body) {
        MktOutreachAttempt attempt = attemptMapper.selectOne(new LambdaQueryWrapper<MktOutreachAttempt>()
                .eq(MktOutreachAttempt::getOrgId, orgId)
                .eq(MktOutreachAttempt::getId, attemptId).last("limit 1"));
        if (attempt == null) {
            throw new BizException("触达记录不存在");
        }
        boolean intent = flag(body == null ? null : body.get("intent"), true);
        boolean optOut = flag(body == null ? null : body.get("optOut"), false);
        String note = body == null ? "" : text(body.get("note"));
        LocalDateTime now = LocalDateTime.now();
        attempt.setStatus(intent ? ATTEMPT_REPLIED : ATTEMPT_REPLIED);
        attempt.setRepliedAt(now);
        attempt.setUpdatedAt(now);
        attemptMapper.updateById(attempt);
        if (!eventExists(orgId, attempt.getId(), "REPLIED")) {
            event(orgId, attempt.getLeadId(), attempt.getCampaignId(), attempt.getId(), attempt.getChannel(),
                    "REPLIED", BigDecimal.ZERO, note.isEmpty() ? "员工标记客户已回复" : note, null);
        }
        Lead lead = attempt.getLeadId() == null ? null : leadMapper.selectById(attempt.getLeadId());
        if (intent) {
            if (!eventExists(orgId, attempt.getId(), "INTENT")) {
                event(orgId, attempt.getLeadId(), attempt.getCampaignId(), attempt.getId(), attempt.getChannel(),
                        "INTENT", BigDecimal.ZERO, note.isEmpty() ? "员工标记客户有意向" : note, null);
            }
            createHandoffTodo(orgId, attempt, lead, note, userId, now);
            if (!eventExists(orgId, attempt.getId(), "HANDOFF")) {
                event(orgId, attempt.getLeadId(), attempt.getCampaignId(), attempt.getId(), attempt.getChannel(),
                        "HANDOFF", BigDecimal.ZERO, "已转人工并生成跟进待办", null);
            }
        }
        if (optOut) {
            MktOutreachContact contact = attempt.getContactId() == null ? null : contactMapper.selectById(attempt.getContactId());
            if (contact != null) {
                contact.setOptOut(1);
                contact.setConsentStatus("DENIED");
                contact.setConsentSource("MANUAL");
                contact.setUpdatedAt(now);
                contactMapper.updateById(contact);
            }
            if (!eventExists(orgId, attempt.getId(), "OPT_OUT")) {
                event(orgId, attempt.getLeadId(), attempt.getCampaignId(), attempt.getId(), attempt.getChannel(),
                        "OPT_OUT", BigDecimal.ZERO, "客户明确拒绝继续触达", null);
            }
        }
        if (attempt.getCampaignId() != null) {
            syncOutcomeEvents(orgId, attempt.getCampaignId());
            recomputeCampaign(orgId, attempt.getCampaignId());
        }
        return Map.of("ok", true, "message", intent ? "已记录回复并生成跟进待办" : "已记录回复");
    }

    // ==================== 统计 ====================

    public Map<String, Object> stats(Long orgId) {
        MktOutreachConfig config = ensureConfig(orgId);
        syncOutcomeEvents(orgId, null);
        List<MktOutreachAttempt> attempts = attemptMapper.selectList(new LambdaQueryWrapper<MktOutreachAttempt>()
                .eq(MktOutreachAttempt::getOrgId, orgId));
        List<MktOutreachEvent> events = eventMapper.selectList(new LambdaQueryWrapper<MktOutreachEvent>()
                .eq(MktOutreachEvent::getOrgId, orgId));
        Set<Long> sentLeads = new LinkedHashSet<>();
        int sent = 0;
        int failed = 0;
        int pending = 0;
        BigDecimal cost = BigDecimal.ZERO;
        for (MktOutreachAttempt attempt : attempts) {
            String status = safe(attempt.getStatus());
            if (ATTEMPT_SENT.equals(status) || ATTEMPT_REPLIED.equals(status)) {
                sent++;
                if (attempt.getLeadId() != null) {
                    sentLeads.add(attempt.getLeadId());
                }
                if (attempt.getCost() != null) {
                    cost = cost.add(attempt.getCost());
                }
            } else if (ATTEMPT_FAILED.equals(status)) {
                failed++;
            } else if (ATTEMPT_PENDING.equals(status)) {
                pending++;
            }
        }
        long clicks = events.stream().filter(e -> "CLICKED".equals(e.getEventType())).count();
        long replies = events.stream().filter(e -> "REPLIED".equals(e.getEventType())).count();
        long intents = events.stream().filter(e -> "INTENT".equals(e.getEventType())).count();
        long invites = events.stream().filter(e -> "INVITED".equals(e.getEventType())).count();
        long deals = events.stream().filter(e -> "DEAL".equals(e.getEventType())).count();
        long opts = events.stream().filter(e -> "OPT_OUT".equals(e.getEventType())).count();
        long campaigns = nvl(campaignMapper.selectCount(new LambdaQueryWrapper<MktOutreachCampaign>()
                .eq(MktOutreachCampaign::getOrgId, orgId)), 0L);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("campaignCount", campaigns);
        result.put("totalAttempts", attempts.size());
        result.put("touchedCount", sentLeads.size());
        result.put("sentCount", sent);
        result.put("failedCount", failed);
        result.put("pendingCount", pending);
        result.put("clickCount", clicks);
        result.put("replyCount", replies);
        result.put("intentCount", intents);
        result.put("inviteCount", invites);
        result.put("dealCount", deals);
        result.put("optOutCount", opts);
        result.put("cost", cost);
        result.put("replyRate", rate((int) replies, sent));
        result.put("inviteRate", rate((int) invites, sent));
        result.put("dealRate", rate((int) deals, sent));
        result.put("costPerReply", divide(cost, replies));
        result.put("costPerInvite", divide(cost, invites));
        result.put("costPerDeal", divide(cost, deals));
        result.put("withinWindow", inWindow(config, LocalDateTime.now()));
        result.put("timeWindowStart", safe(config.getTimeWindowStart(), "09:00"));
        result.put("timeWindowEnd", safe(config.getTimeWindowEnd(), "20:00"));
        result.put("wecomReady", wecomReady(orgId));
        result.put("smsReady", smsService.ready(orgId));
        return result;
    }

    // ==================== 公开 H5：点击 / 留资 / 退订 ====================

    public Map<String, Object> publicView(String code) {
        MktOutreachLink link = requireLink(code);
        MktOutreachCampaign campaign = link.getCampaignId() == null ? null : campaignMapper.selectById(link.getCampaignId());
        if (campaign == null) {
            throw new BizException(404, "活动不存在或已结束");
        }
        Org org = orgMapper.selectById(link.getOrgId());
        Lead lead = link.getLeadId() == null ? null : leadMapper.selectById(link.getLeadId());
        MktOutreachContact contact = link.getContactId() == null ? null : contactMapper.selectById(link.getContactId());
        LocalDateTime now = LocalDateTime.now();
        int clicks = nvl(link.getClickCount(), 0);
        boolean firstClick = clicks == 0;
        link.setClickCount(clicks + 1);
        link.setLastClickAt(now);
        linkMapper.updateById(link);
        if (firstClick) {
            MktOutreachAttempt attempt = link.getAttemptId() == null ? null : attemptMapper.selectById(link.getAttemptId());
            String channel = attempt == null ? "H5" : safe(attempt.getChannel(), "H5");
            event(link.getOrgId(), link.getLeadId(), campaign.getId(), link.getAttemptId(), channel,
                    "CLICKED", BigDecimal.ZERO, "H5 链接被打开", "{\"code\":\"" + link.getCode() + "\"}");
        }
        recomputeCampaign(link.getOrgId(), campaign.getId());
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("orgName", org == null ? "启明教育" : safe(org.getName(), "启明教育"));
        view.put("campaignName", safe(campaign.getName()));
        view.put("parentName", lead != null && notBlank(lead.getParentName()) ? lead.getParentName().trim()
                : (contact != null ? safe(contact.getName()) : ""));
        view.put("optedOut", contact != null && nvl(contact.getOptOut(), 0) == 1);
        view.put("expired", false);
        view.put("code", link.getCode());
        return view;
    }

    public Map<String, Object> publicSubmit(String code, Map<String, Object> body) {
        MktOutreachLink link = requireLink(code);
        MktOutreachCampaign campaign = link.getCampaignId() == null ? null : campaignMapper.selectById(link.getCampaignId());
        if (campaign == null) {
            throw new BizException(404, "活动不存在或已结束");
        }
        String name = text(body.get("name"));
        if (name.isEmpty()) {
            throw new BizException("请填写您的称呼");
        }
        if (name.length() > 32) {
            name = name.substring(0, 32);
        }
        String phone = text(body.get("phone")).replace(" ", "");
        if (!phone.matches("^1\\d{10}$")) {
            throw new BizException("请填写正确的 11 位手机号");
        }
        String note = text(body.get("note"));
        if (note.length() > 200) {
            note = note.substring(0, 200);
        }
        boolean wantTrial = flag(body.get("wantTrial"), true);
        LocalDateTime now = LocalDateTime.now();
        Long orgId = link.getOrgId();
        // 固定群发链接或转发链接留资：一律按本次提交的手机号匹配线索（含历史号码），
        // 匹配不到就新建线索，不再默认挂到链接关联的历史客户
        Lead lead = leadMapper.selectOne(new LambdaQueryWrapper<Lead>()
                .eq(Lead::getOrgId, orgId)
                .eq(Lead::getDeleted, 0)
                .and(w -> w.eq(Lead::getPhone, phone).or().like(Lead::getPhoneHistory, phone))
                .orderByDesc(Lead::getId)
                .last("limit 1"));
        if (lead == null) {
            lead = new Lead();
            lead.setOrgId(orgId);
            SysUser creator = campaign.getCreatedBy() == null ? null : userMapper.selectById(campaign.getCreatedBy());
            lead.setCampusId(creator == null ? null : creator.getCampusId());
            lead.setChildName("微信客户");
            lead.setParentName(name);
            lead.setPhone(phone);
            lead.setSource("主动触达 · " + safe(campaign.getName()));
            lead.setStage("NEW");
            lead.setIntentLevel(wantTrial ? "B" : "C");
            lead.setIntentScore(wantTrial ? 60 : 45);
            lead.setOwnerId(campaign.getCreatedBy());
            lead.setRemark("主动触达 H5 留资：" + (note.isEmpty() ? "家长希望顾问联系" : note));
            lead.setDeleted(0);
            lead.setCreatedAt(now);
            lead.setUpdatedAt(now);
            leadMapper.insert(lead);
        } else {
            String oldPhone = safe(lead.getPhone()).trim();
            if (!notBlank(oldPhone)) {
                lead.setPhone(phone);
            } else if (!oldPhone.equals(phone)) {
                // 通过历史号码找回原线索：本次提交号码成为主号码，旧号码保留到历史号码列表
                lead.setPhoneHistory(phoneHistoryService.recordChange(
                        lead.getPhoneHistory(), oldPhone, phone, "主动触达 H5", now));
                lead.setRemark(phoneHistoryService.appendRemark(lead.getRemark(),
                        phoneHistoryService.phoneChangeRemark(oldPhone, phone, "主动触达 H5", now)));
                lead.setPhone(phone);
            }
            if (!notBlank(lead.getParentName())) {
                lead.setParentName(name);
            }
            String append = "主动触达 H5 留资：" + (note.isEmpty() ? "家长希望顾问联系" : note)
                    + "（" + phoneHistoryService.formatTime(now) + "）";
            lead.setRemark(phoneHistoryService.appendRemark(lead.getRemark(), append));
            lead.setUpdatedAt(now);
            leadMapper.updateById(lead);
        }
        MktOutreachAttempt attempt = null;
        if (link.getAttemptId() != null) {
            attempt = attemptMapper.selectById(link.getAttemptId());
            // 链接被转发/固定群发链接被其他人打开：不能把原客户的触达尝试标记为已回复
            if (attempt != null && attempt.getLeadId() != null && !attempt.getLeadId().equals(lead.getId())) {
                attempt = null;
            }
        }
        if (attempt == null) {
            attempt = attemptMapper.selectOne(new LambdaQueryWrapper<MktOutreachAttempt>()
                    .eq(MktOutreachAttempt::getOrgId, orgId)
                    .eq(MktOutreachAttempt::getCampaignId, campaign.getId())
                    .eq(MktOutreachAttempt::getLeadId, lead.getId())
                    .orderByDesc(MktOutreachAttempt::getId)
                    .last("limit 1"));
        }
        if (attempt != null) {
            attempt.setStatus(ATTEMPT_REPLIED);
            attempt.setRepliedAt(now);
            attempt.setUpdatedAt(now);
            attemptMapper.updateById(attempt);
        }
        MktOutreachContact contact = link.getContactId() == null ? null : contactMapper.selectById(link.getContactId());
        if (contact == null || (contact.getLeadId() != null && !contact.getLeadId().equals(lead.getId()))) {
            contact = ensureContact(orgId, lead);
        }
        if (contact != null) {
            if (!notBlank(contact.getPhone())) {
                contact.setPhone(phone);
            }
            contact.setConsentStatus("GRANTED");
            contact.setConsentSource("H5_FORM");
            contact.setLastContactAt(now);
            contact.setUpdatedAt(now);
            contactMapper.updateById(contact);
        }
        Long attemptId = attempt == null ? null : attempt.getId();
        if (!eventExists(orgId, attemptId, "REPLIED")) {
            event(orgId, lead.getId(), campaign.getId(), attemptId, "H5", "REPLIED", BigDecimal.ZERO,
                    "H5 表单提交回复", "{\"phone\":\"" + phone + "\"}");
        }
        if (wantTrial) {
            if (!eventExists(orgId, attemptId, "INTENT")) {
                event(orgId, lead.getId(), campaign.getId(), attemptId, "H5", "INTENT", BigDecimal.ZERO,
                        "H5 表单勾选想预约试听", null);
            }
            createHandoffTodo(orgId, attempt, lead, note, campaign.getCreatedBy(), now);
            if (!eventExists(orgId, attemptId, "HANDOFF")) {
                event(orgId, lead.getId(), campaign.getId(), attemptId, "H5", "HANDOFF", BigDecimal.ZERO,
                        "H5 意向自动转人工并生成待办", null);
            }
        }
        recomputeCampaign(orgId, campaign.getId());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("leadId", lead.getId());
        result.put("message", "提交成功，顾问会尽快与您联系");
        return result;
    }

    public Map<String, Object> publicOptOut(String code) {
        MktOutreachLink link = requireLink(code);
        LocalDateTime now = LocalDateTime.now();
        MktOutreachContact contact = link.getContactId() == null ? null : contactMapper.selectById(link.getContactId());
        if (contact == null && link.getLeadId() != null) {
            Lead lead = leadMapper.selectById(link.getLeadId());
            if (lead != null) {
                contact = ensureContact(link.getOrgId(), lead);
            }
        }
        if (contact != null) {
            contact.setOptOut(1);
            contact.setConsentStatus("DENIED");
            contact.setConsentSource("H5_UNSUBSCRIBE");
            contact.setUpdatedAt(now);
            contactMapper.updateById(contact);
        }
        MktOutreachAttempt attempt = link.getAttemptId() == null ? null : attemptMapper.selectById(link.getAttemptId());
        event(link.getOrgId(), link.getLeadId(), link.getCampaignId(), link.getAttemptId(),
                attempt == null ? "H5" : safe(attempt.getChannel(), "H5"), "OPT_OUT", BigDecimal.ZERO,
                "客户通过 H5 退订", "{\"code\":\"" + link.getCode() + "\"}");
        if (link.getCampaignId() != null) {
            recomputeCampaign(link.getOrgId(), link.getCampaignId());
        }
        return Map.of("optedOut", true, "message", "已退订，不再接收此类消息");
    }

    // ==================== 内部：事件 / 归因 / 重算 ====================

    private void syncOutcomeEvents(Long orgId, Long campaignId) {
        LambdaQueryWrapper<MktOutreachAttempt> query = new LambdaQueryWrapper<MktOutreachAttempt>()
                .eq(MktOutreachAttempt::getOrgId, orgId)
                .in(MktOutreachAttempt::getStatus, List.of(ATTEMPT_SENT, ATTEMPT_REPLIED))
                .isNotNull(MktOutreachAttempt::getLeadId)
                .ge(MktOutreachAttempt::getSentAt, LocalDateTime.now().minusDays(ATTRIBUTION_DAYS))
                .orderByDesc(MktOutreachAttempt::getId)
                .last("limit 500");
        if (campaignId != null) {
            query.eq(MktOutreachAttempt::getCampaignId, campaignId);
        }
        List<MktOutreachAttempt> attempts = attemptMapper.selectList(query);
        if (attempts.isEmpty()) {
            return;
        }
        List<Long> leadIds = attempts.stream().map(MktOutreachAttempt::getLeadId).distinct().toList();
        Map<Long, Lead> leads = new LinkedHashMap<>();
        for (Lead lead : leadMapper.selectBatchIds(leadIds)) {
            leads.put(lead.getId(), lead);
        }
        Set<String> existing = eventMapper.selectList(new LambdaQueryWrapper<MktOutreachEvent>()
                        .eq(MktOutreachEvent::getOrgId, orgId)
                        .in(MktOutreachEvent::getEventType, List.of("INVITED", "DEAL")))
                .stream()
                .map(e -> e.getAttemptId() + ":" + e.getEventType())
                .collect(Collectors.toSet());
        LocalDateTime now = LocalDateTime.now();
        for (MktOutreachAttempt attempt : attempts) {
            Lead lead = leads.get(attempt.getLeadId());
            if (lead == null) {
                continue;
            }
            String stage = safe(lead.getStage()).toUpperCase();
            boolean invited = List.of("BOOKED", "ARRIVED", "TRIAL", "SIGNED").contains(stage);
            boolean deal = "SIGNED".equals(stage) || lead.getStudentId() != null;
            if (invited && existing.add(attempt.getId() + ":INVITED")) {
                event(orgId, lead.getId(), attempt.getCampaignId(), attempt.getId(), attempt.getChannel(),
                        "INVITED", BigDecimal.ZERO, "线索已进入邀约/试听阶段", null);
            }
            if (deal && existing.add(attempt.getId() + ":DEAL")) {
                event(orgId, lead.getId(), attempt.getCampaignId(), attempt.getId(), attempt.getChannel(),
                        "DEAL", BigDecimal.ZERO,
                        "线索已成交（" + ("SIGNED".equals(stage) ? "已报名" : "已转学员") + "）", null);
            }
        }
    }

    private void recomputeCampaign(Long orgId, Long campaignId) {
        MktOutreachCampaign campaign = campaignMapper.selectById(campaignId);
        if (campaign == null || !Objects.equals(campaign.getOrgId(), orgId)) {
            return;
        }
        List<MktOutreachAttempt> attempts = attemptMapper.selectList(new LambdaQueryWrapper<MktOutreachAttempt>()
                .eq(MktOutreachAttempt::getOrgId, orgId)
                .eq(MktOutreachAttempt::getCampaignId, campaignId));
        int sent = 0;
        int failed = 0;
        int pending = 0;
        BigDecimal cost = BigDecimal.ZERO;
        for (MktOutreachAttempt attempt : attempts) {
            String status = safe(attempt.getStatus());
            if (ATTEMPT_SENT.equals(status) || ATTEMPT_REPLIED.equals(status)) {
                sent++;
                if (attempt.getCost() != null) {
                    cost = cost.add(attempt.getCost());
                }
            } else if (ATTEMPT_FAILED.equals(status)) {
                failed++;
            } else if (ATTEMPT_PENDING.equals(status)) {
                pending++;
            }
        }
        List<MktOutreachEvent> events = eventMapper.selectList(new LambdaQueryWrapper<MktOutreachEvent>()
                .eq(MktOutreachEvent::getOrgId, orgId)
                .eq(MktOutreachEvent::getCampaignId, campaignId));
        campaign.setSentCount(sent);
        campaign.setFailedCount(failed);
        campaign.setPendingCount(pending);
        campaign.setCost(cost);
        campaign.setClickCount((int) events.stream().filter(e -> "CLICKED".equals(e.getEventType())).count());
        campaign.setReplyCount((int) events.stream().filter(e -> "REPLIED".equals(e.getEventType())).count());
        campaign.setIntentCount((int) events.stream().filter(e -> "INTENT".equals(e.getEventType())).count());
        campaign.setInviteCount((int) events.stream().filter(e -> "INVITED".equals(e.getEventType())).count());
        campaign.setDealCount((int) events.stream().filter(e -> "DEAL".equals(e.getEventType())).count());
        campaign.setStatus(pending > 0 ? "RUNNING" : "FINISHED");
        campaign.setUpdatedAt(LocalDateTime.now());
        campaignMapper.updateById(campaign);
    }

    private void createHandoffTodo(Long orgId, MktOutreachAttempt attempt, Lead lead, String note,
                                   Long fallbackUserId, LocalDateTime now) {
        if (lead == null) {
            return;
        }
        Long assignee = lead.getOwnerId() != null ? lead.getOwnerId() : fallbackUserId;
        Long campusId = lead.getCampusId();
        String title = "主动触达意向客户待跟进：" + safe(lead.getChildName(), "客户");
        String content = "客户 " + safe(lead.getParentName(), "家长") + "（" + safe(lead.getPhone(), "未留电话")
                + "）通过主动触达产生意向，请尽快人工跟进。"
                + (notBlank(note) ? "留言：" + note : "");
        try {
            todoService.upsertPending(orgId, campusId, "OUTREACH_HANDOFF", title, content,
                    "LEAD", lead.getId(), assignee, now.plusHours(2));
        } catch (Exception e) {
            log.warn("outreach handoff todo create failed org={} lead={}: {}", orgId, lead.getId(), e.getMessage());
        }
    }

    private void touchLeadOutreach(Long orgId, Lead lead, LocalDateTime now) {
        if (lead == null || lead.getId() == null) {
            return;
        }
        leadMapper.update(null, new LambdaUpdateWrapper<Lead>()
                .eq(Lead::getOrgId, orgId)
                .eq(Lead::getId, lead.getId())
                .set(Lead::getWakeAt, now)
                .set(Lead::getWakeCount, (lead.getWakeCount() == null ? 0 : lead.getWakeCount()) + 1)
                .set(Lead::getWakeChannel, "OUTREACH"));
    }

    private void event(Long orgId, Long leadId, Long campaignId, Long attemptId, String channel,
                       String eventType, BigDecimal amount, String note, String payload) {
        try {
            MktOutreachEvent event = new MktOutreachEvent();
            event.setOrgId(orgId);
            event.setSubjectType(SUBJECT_LEAD);
            event.setSubjectId(leadId);
            event.setLeadId(leadId);
            event.setCampaignId(campaignId);
            event.setAttemptId(attemptId);
            event.setChannel(channel);
            event.setEventType(eventType);
            event.setAmount(amount == null ? BigDecimal.ZERO : amount);
            event.setNote(note == null ? null : note.substring(0, Math.min(note.length(), 280)));
            event.setPayload(payload);
            event.setOccurredAt(LocalDateTime.now());
            event.setCreatedAt(LocalDateTime.now());
            eventMapper.insert(event);
        } catch (Exception e) {
            log.debug("outreach event write failed type={}: {}", eventType, e.getMessage());
        }
    }

    private boolean eventExists(Long orgId, Long attemptId, String eventType) {
        if (attemptId == null) {
            return false;
        }
        Long count = eventMapper.selectCount(new LambdaQueryWrapper<MktOutreachEvent>()
                .eq(MktOutreachEvent::getOrgId, orgId)
                .eq(MktOutreachEvent::getAttemptId, attemptId)
                .eq(MktOutreachEvent::getEventType, eventType));
        return count != null && count > 0;
    }

    private MktOutreachLink createLink(Long orgId, Long campaignId, Long attemptId, Long leadId,
                                       Long contactId, LocalDateTime now) {
        MktOutreachLink link = new MktOutreachLink();
        link.setOrgId(orgId);
        link.setCode(uniqueLinkCode());
        link.setCampaignId(campaignId);
        link.setAttemptId(attemptId);
        link.setLeadId(leadId);
        link.setContactId(contactId);
        link.setExpiresAt(now.plusDays(ATTRIBUTION_DAYS));
        link.setClickCount(0);
        link.setCreatedAt(now);
        linkMapper.insert(link);
        return link;
    }

    private String uniqueLinkCode() {
        for (int i = 0; i < 5; i++) {
            String code = UUID.randomUUID().toString().replace("-", "").substring(0, 12).toUpperCase();
            Long exists = linkMapper.selectCount(new LambdaQueryWrapper<MktOutreachLink>()
                    .eq(MktOutreachLink::getCode, code));
            if (exists == null || exists == 0) {
                return code;
            }
        }
        return UUID.randomUUID().toString().replace("-", "").substring(0, 20).toUpperCase();
    }

    private MktOutreachLink requireLink(String code) {
        MktOutreachLink link = linkMapper.selectOne(new LambdaQueryWrapper<MktOutreachLink>()
                .eq(MktOutreachLink::getCode, safe(code).trim().toUpperCase())
                .last("limit 1"));
        if (link == null) {
            throw new BizException(404, "链接不存在或已失效");
        }
        if (link.getExpiresAt() != null && link.getExpiresAt().isBefore(LocalDateTime.now())) {
            throw new BizException(404, "链接已过期");
        }
        return link;
    }

    private MktOutreachCampaign requireCampaign(Long orgId, Long id) {
        MktOutreachCampaign campaign = campaignMapper.selectOne(new LambdaQueryWrapper<MktOutreachCampaign>()
                .eq(MktOutreachCampaign::getOrgId, orgId)
                .eq(MktOutreachCampaign::getId, id).last("limit 1"));
        if (campaign == null) {
            throw new BizException("触达活动不存在");
        }
        return campaign;
    }

    private String generateContent(String tier, String concerns, String channel) {
        try {
            Map<String, Object> result = aiService.outreachContent(tier, concerns, channel, "");
            String content = result == null ? "" : safe(String.valueOf(result.get("content"))).trim();
            if (!content.isEmpty()) {
                return content;
            }
        } catch (Exception e) {
            log.warn("outreach AI content failed tier={} channel={}: {}", tier, channel, e.getMessage());
        }
        String body;
        if (safe(concerns).contains("价格贵")) {
            body = "理解您对费用的考虑，建议先给孩子安排一次学习测评或试听，看到真实课堂反馈后再决定是否报名，不急着做决定。";
        } else if (safe(concerns).contains("师资担心")) {
            body = "很理解您对老师授课的在意，可以先安排一节试听，让孩子直接感受老师的上课方式和课堂互动，再判断是否合适。";
        } else if (safe(concerns).contains("时间不合适")) {
            body = "理解您最近时间安排比较紧，我们周中晚上和周末都有班次，也可以先了解课程安排，再挑一个适合孩子的时间。";
        } else if (safe(concerns).contains("效果不确定")) {
            body = "很理解您对学习效果的关注，可以先给孩子做一次学习测评，我们按孩子目前的情况给出一份学习建议，不急着报名。";
        } else {
            body = "之前了解过孩子的情况，最近整理了适合孩子的课程安排和试听安排，想问问您是否方便抽空了解一下？";
        }
        return body + ("SMS".equals(channel) ? "回复1帮您预留名额或点链接留言。" : "您可以点下方链接留下方便联系的时间，或直接回复我。");
    }

    // ==================== 工具 ====================

    private boolean inWindow(MktOutreachConfig config, LocalDateTime now) {
        try {
            LocalTime start = LocalTime.parse(normalizeTime(safe(config.getTimeWindowStart(), "09:00"), "09:00"), HHMM);
            LocalTime end = LocalTime.parse(normalizeTime(safe(config.getTimeWindowEnd(), "20:00"), "20:00"), HHMM);
            LocalTime time = now.toLocalTime();
            if (start.equals(end)) {
                return true;
            }
            if (start.isBefore(end)) {
                return !time.isBefore(start) && !time.isAfter(end);
            }
            return !time.isBefore(start) || !time.isAfter(end);
        } catch (Exception e) {
            return true;
        }
    }

    private String normalizeTime(String value, String fallback) {
        if (!notBlank(value)) {
            return fallback;
        }
        try {
            return LocalTime.parse(value.trim(), HHMM).format(HHMM);
        } catch (Exception e) {
            throw new BizException("时间格式需为 HH:mm，例如 09:00");
        }
    }

    private BigDecimal money(Object raw, String label) {
        if (raw == null || String.valueOf(raw).isBlank()) {
            return BigDecimal.ZERO;
        }
        try {
            BigDecimal value = new BigDecimal(String.valueOf(raw).trim());
            if (value.compareTo(BigDecimal.ZERO) < 0 || value.compareTo(new BigDecimal("100000")) > 0) {
                throw new BizException(label + "需在 0~100000 之间");
            }
            return value.setScale(2, RoundingMode.HALF_UP);
        } catch (NumberFormatException e) {
            throw new BizException(label + "请填写数字");
        }
    }

    private BigDecimal nvlMoney(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    private int clampInt(Object raw, String label, int min, int max, int fallback) {
        int value;
        try {
            value = raw == null || String.valueOf(raw).isBlank() ? fallback : Integer.parseInt(String.valueOf(raw).trim());
        } catch (NumberFormatException e) {
            throw new BizException(label + "请填写数字");
        }
        if (value < min || value > max) {
            throw new BizException(label + "需在 " + min + "~" + max + " 之间");
        }
        return value;
    }

    private List<String> splitChannels(String raw) {
        List<String> list = new ArrayList<>();
        for (String item : safe(raw).split(",")) {
            String value = item.trim().toUpperCase();
            if (List.of(CHANNEL_WECOM, CHANNEL_SMS).contains(value) && !list.contains(value)) {
                list.add(value);
            }
        }
        return list;
    }

    private List<String> parseChannels(Object raw) {
        List<String> list = new ArrayList<>();
        if (raw instanceof List<?> items) {
            for (Object item : items) {
                String value = text(item).toUpperCase();
                if (List.of(CHANNEL_WECOM, CHANNEL_SMS).contains(value) && !list.contains(value)) {
                    list.add(value);
                }
            }
        } else if (raw instanceof String text) {
            return splitChannels(text);
        }
        return list;
    }

    private String normalizeTierFilter(Object raw) {
        String tier = text(raw).toUpperCase();
        return TIERS.contains(tier) ? tier : "";
    }

    private String concernKey(String concerns) {
        String value = safe(concerns).trim();
        if (value.isEmpty()) {
            return "NONE";
        }
        String first = value.split(",")[0].trim();
        return first.isEmpty() ? "NONE" : first;
    }

    private String safe(String value) {
        return value == null ? "" : value;
    }

    private String safe(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    private String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private boolean flag(Object value, boolean fallback) {
        if (value == null) {
            return fallback;
        }
        if (value instanceof Boolean b) {
            return b;
        }
        String raw = String.valueOf(value).trim();
        if (raw.isEmpty()) {
            return fallback;
        }
        return "true".equalsIgnoreCase(raw) || "1".equals(raw) || "on".equalsIgnoreCase(raw) || "yes".equalsIgnoreCase(raw);
    }

    private int nvl(Integer value, int fallback) {
        return value == null ? fallback : value;
    }

    private long nvl(Long value, long fallback) {
        return value == null ? fallback : value;
    }

    private String trimSlash(String value) {
        String result = safe(value).trim();
        while (result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }

    private double rate(int numerator, int denominator) {
        if (denominator <= 0) {
            return 0;
        }
        return BigDecimal.valueOf(numerator * 100.0 / denominator).setScale(1, RoundingMode.HALF_UP).doubleValue();
    }

    private BigDecimal divide(BigDecimal cost, long count) {
        if (count <= 0) {
            return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        }
        return nvlMoney(cost).divide(BigDecimal.valueOf(count), 2, RoundingMode.HALF_UP);
    }

    private record Candidate(Lead lead, MktOutreachContact contact, String tier, String concerns,
                             String channel, WecomCustomerContact relation) {
    }

    private record Evaluation(boolean eligible, String channel, String reason) {
        static Evaluation ok(String channel) {
            return new Evaluation(true, channel, "");
        }

        static Evaluation skip(String reason) {
            return new Evaluation(false, "", reason);
        }
    }
}
