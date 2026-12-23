package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.entity.AiCreditRule;
import com.qiming.ai.entity.AiQuota;
import com.qiming.ai.entity.AiQuotaGrant;
import com.qiming.ai.entity.AiQuotaLedger;
import com.qiming.ai.entity.AiQuotaRule;
import com.qiming.ai.entity.Campus;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.AiQuotaGrantMapper;
import com.qiming.ai.mapper.AiQuotaLedgerMapper;
import com.qiming.ai.mapper.AiQuotaRuleMapper;
import com.qiming.ai.mapper.CampusMapper;
import com.qiming.ai.mapper.SysUserMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * AI 额度与成本管控管理端：四级额度规则、临时提额、功能授权、冻结结算流水与异常预警
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class QuotaControlService {

    private static final List<String> BUILTIN_ROLE_CODES = List.of("BOSS", "SALES", "TEACHER", "FINANCE");
    private static final List<String> FEATURE_ROLE_CODES =
            List.of("BOSS", "SALES", "TEACHER", "FINANCE", "PARENT", "PLATFORM_ADMIN");
    private static final List<String> PERIODS = List.of("DAY", "MONTH");
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final CreditService creditService;
    private final AiQuotaService quotaService;
    private final PermissionService permissionService;
    private final AiQuotaRuleMapper ruleMapper;
    private final AiQuotaGrantMapper grantMapper;
    private final AiQuotaLedgerMapper ledgerMapper;
    private final SysUserMapper userMapper;
    private final CampusMapper campusMapper;
    private final TodoService todoService;

    // ---------------- 总览 ----------------

    public Map<String, Object> overview(Long orgId) {
        Map<String, Object> base = creditService.overview(orgId);
        Map<String, Object> view = new LinkedHashMap<>();
        for (String key : List.of("orgId", "packageCode", "packageName", "monthlyCredits", "total", "bonus",
                "used", "frozen", "capacity", "remaining", "usedPercent", "resetDate", "alertStage", "alertLevel")) {
            view.put(key, base.get(key));
        }
        List<Map<String, Object>> quotaRules = quotaRuleViews(orgId);
        view.put("quotaRules", quotaRules);
        view.put("grants", grantViews(orgId));
        view.put("alerts", buildAlerts(orgId, quotaRules));
        view.put("features", creditService.ruleViews(orgId));
        view.put("options", options(orgId));
        return view;
    }

    public Map<String, Object> options(Long orgId) {
        Map<String, Object> result = new LinkedHashMap<>();
        Map<Long, String> campusNames = campusNames(orgId);
        Map<Long, SysUser> users = userMap(orgId);

        List<Map<String, Object>> roles = new ArrayList<>();
        for (String code : BUILTIN_ROLE_CODES) {
            roles.add(roleOption(orgId, code, false));
        }
        List<Map<String, Object>> featureRoles = new ArrayList<>();
        for (String code : FEATURE_ROLE_CODES) {
            featureRoles.add(roleOption(orgId, code, false));
        }
        for (Map<String, Object> custom : permissionService.customRoles(orgId)) {
            Map<String, Object> option = roleOption(orgId, String.valueOf(custom.get("code")), true);
            roles.add(option);
            featureRoles.add(option);
        }
        result.put("roles", roles);
        result.put("featureRoles", featureRoles);

        List<Map<String, Object>> userOptions = new ArrayList<>();
        users.values().stream()
                .filter(user -> user.getRole() != null && !"PARENT".equalsIgnoreCase(user.getRole())
                        && !"PLATFORM_ADMIN".equalsIgnoreCase(user.getRole()))
                .sorted(Comparator.comparing(SysUser::getId))
                .forEach(user -> {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("id", user.getId());
                    item.put("name", user.getName());
                    item.put("username", user.getUsername());
                    item.put("role", user.getRole());
                    item.put("roleName", permissionService.labelFor(orgId, user.getRole()));
                    item.put("campusName", user.getCampusId() == null ? "总部"
                            : campusNames.getOrDefault(user.getCampusId(), "校区#" + user.getCampusId()));
                    userOptions.add(item);
                });
        result.put("users", userOptions);

        List<Map<String, Object>> campuses = new ArrayList<>();
        for (Map.Entry<Long, String> entry : campusNames.entrySet()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", entry.getKey());
            item.put("name", entry.getValue());
            campuses.add(item);
        }
        result.put("campuses", campuses);
        return result;
    }

    private Map<String, Object> roleOption(Long orgId, String code, boolean custom) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("code", code);
        item.put("name", permissionService.labelFor(orgId, code));
        item.put("custom", custom);
        return item;
    }

    // ---------------- 四级额度规则 ----------------

    public List<Map<String, Object>> quotaRuleViews(Long orgId) {
        Map<Long, String> campusNames = campusNames(orgId);
        Map<Long, SysUser> users = userMap(orgId);
        List<AiQuotaRule> rules = ruleMapper.selectList(new LambdaQueryWrapper<AiQuotaRule>()
                .eq(AiQuotaRule::getOrgId, orgId)
                .orderByAsc(AiQuotaRule::getScopeType)
                .orderByAsc(AiQuotaRule::getPeriod)
                .orderByAsc(AiQuotaRule::getId));
        List<Map<String, Object>> views = new ArrayList<>();
        for (AiQuotaRule rule : rules) {
            views.add(quotaRuleView(orgId, rule, campusNames, users));
        }
        return views;
    }

    private Map<String, Object> quotaRuleView(Long orgId, AiQuotaRule rule, Map<Long, String> campusNames,
                                              Map<Long, SysUser> users) {
        String type = AiQuotaService.normalizeScopeType(rule.getScopeType());
        String key = AiQuotaService.normalizeScopeKey(rule.getScopeType(), rule.getScopeKey());
        int baseLimit = rule.getLimitCredits() == null ? 0 : Math.max(0, rule.getLimitCredits());
        int grant = quotaService.activeGrantCredits(orgId, type, key);
        int effectiveLimit = baseLimit + grant;
        LocalDateTime since = AiQuotaService.periodStart(rule.getPeriod());
        long usage = quotaService.usageSince(orgId, type, key, null, null, since);
        int percent = effectiveLimit <= 0 ? (usage > 0 ? 100 : 0)
                : (int) Math.min(100, Math.round(usage * 100.0 / effectiveLimit));
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", rule.getId());
        view.put("scopeType", type);
        view.put("scopeTypeLabel", scopeTypeLabel(type));
        view.put("scopeKey", key);
        view.put("targetName", targetName(orgId, type, key, campusNames, users));
        view.put("period", rule.getPeriod());
        view.put("periodLabel", "DAY".equalsIgnoreCase(rule.getPeriod()) ? "日额度" : "月额度");
        view.put("limitCredits", baseLimit);
        view.put("grantCredits", grant);
        view.put("effectiveLimit", effectiveLimit);
        view.put("used", usage);
        view.put("remaining", Math.max(0, effectiveLimit - usage));
        view.put("usagePercent", percent);
        view.put("enabled", rule.getEnabled() == null || rule.getEnabled() == 1);
        view.put("note", rule.getNote());
        view.put("updatedAt", rule.getUpdatedAt());
        view.put("updatedBy", rule.getUpdatedBy());
        return view;
    }

    public Map<String, Object> upsertQuotaRule(Long orgId, String scopeType, String scopeKey, String period,
                                               Integer limitCredits, Boolean enabled, String note, Long operatorId) {
        String type = AiQuotaService.normalizeScopeType(scopeType);
        if (type.isEmpty()) {
            throw new BizException("额度范围只能是机构总、校区、岗位角色或个人");
        }
        String key = validateAndNormalizeKey(orgId, type, scopeKey);
        String normalizedPeriod = period == null ? "" : period.trim().toUpperCase(Locale.ROOT);
        if (!PERIODS.contains(normalizedPeriod)) {
            throw new BizException("额度周期只能是日额度或月额度");
        }
        if (limitCredits == null || limitCredits < 0) {
            throw new BizException("额度上限不能为负数");
        }
        if (limitCredits > 100_000_000) {
            throw new BizException("额度上限过大，请检查输入");
        }
        String cleanNote = note == null ? null : note.trim();
        if (cleanNote != null && cleanNote.length() > 200) {
            throw new BizException("备注最多 200 个字");
        }
        AiQuotaRule existing = ruleMapper.selectOne(new LambdaQueryWrapper<AiQuotaRule>()
                .eq(AiQuotaRule::getOrgId, orgId)
                .eq(AiQuotaRule::getScopeType, type)
                .eq(AiQuotaRule::getScopeKey, key)
                .eq(AiQuotaRule::getPeriod, normalizedPeriod)
                .last("limit 1"));
        if (existing == null) {
            existing = new AiQuotaRule();
            existing.setOrgId(orgId);
            existing.setScopeType(type);
            existing.setScopeKey(key);
            existing.setPeriod(normalizedPeriod);
        }
        existing.setLimitCredits(limitCredits);
        existing.setEnabled(enabled == null || enabled ? 1 : 0);
        existing.setNote(cleanNote == null || cleanNote.isEmpty() ? null : cleanNote);
        existing.setUpdatedBy(operatorId);
        existing.setUpdatedAt(LocalDateTime.now());
        if (existing.getId() == null) {
            ruleMapper.insert(existing);
        } else {
            ruleMapper.updateById(existing);
        }
        // 调高额度或重新启用后，之前挂着的规则预警待办自动关闭，避免老板继续看到已解决的提醒
        closeRuleAlerts(orgId, existing.getId(), operatorId);
        return quotaRuleView(orgId, existing, campusNames(orgId), userMap(orgId));
    }

    public boolean deleteQuotaRule(Long orgId, Long id) {
        AiQuotaRule rule = id == null ? null : ruleMapper.selectById(id);
        if (rule == null || !Objects.equals(rule.getOrgId(), orgId)) {
            throw new BizException(404, "额度规则不存在");
        }
        ruleMapper.deleteById(id);
        return true;
    }

    // ---------------- 临时提额 ----------------

    public List<Map<String, Object>> grantViews(Long orgId) {
        Map<Long, String> campusNames = campusNames(orgId);
        Map<Long, SysUser> users = userMap(orgId);
        List<AiQuotaGrant> grants = grantMapper.selectList(new LambdaQueryWrapper<AiQuotaGrant>()
                .eq(AiQuotaGrant::getOrgId, orgId)
                .orderByDesc(AiQuotaGrant::getId)
                .last("limit 100"));
        List<Map<String, Object>> views = new ArrayList<>();
        LocalDateTime now = LocalDateTime.now();
        for (AiQuotaGrant grant : grants) {
            String type = AiQuotaService.normalizeScopeType(grant.getScopeType());
            String key = AiQuotaService.normalizeScopeKey(grant.getScopeType(), grant.getScopeKey());
            boolean revoked = grant.getRevoked() != null && grant.getRevoked() == 1;
            boolean expired = grant.getExpiresAt() != null && !grant.getExpiresAt().isAfter(now);
            boolean active = !revoked && !expired;
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("id", grant.getId());
            view.put("scopeType", type);
            view.put("scopeTypeLabel", scopeTypeLabel(type));
            view.put("scopeKey", key);
            view.put("targetName", targetName(orgId, type, key, campusNames, users));
            view.put("credits", grant.getCredits());
            view.put("reason", grant.getReason());
            view.put("expiresAt", grant.getExpiresAt());
            view.put("createdAt", grant.getCreatedAt());
            view.put("createdBy", grant.getCreatedBy());
            SysUser operator = grant.getCreatedBy() == null ? null : users.get(grant.getCreatedBy());
            view.put("createdByName", operator == null ? "管理员" : operator.getName());
            view.put("revoked", revoked);
            view.put("active", active);
            view.put("statusLabel", revoked ? "已撤销" : expired ? "已过期" : "生效中");
            views.add(view);
        }
        return views;
    }

    public Map<String, Object> createGrant(Long orgId, String scopeType, String scopeKey, Integer credits,
                                           String reason, LocalDateTime expiresAt, Long operatorId) {
        String type = AiQuotaService.normalizeScopeType(scopeType);
        if (type.isEmpty()) {
            throw new BizException("提额范围只能是机构总、校区、岗位角色或个人");
        }
        String key = validateAndNormalizeKey(orgId, type, scopeKey);
        if (credits == null || credits <= 0) {
            throw new BizException("临时提额积分必须大于 0");
        }
        if (credits > 10_000_000) {
            throw new BizException("单次临时提额不能超过 1000 万分");
        }
        String cleanReason = reason == null ? "" : reason.trim();
        if (cleanReason.length() < 2) {
            throw new BizException("请填写提额原因（不少于 2 个字）");
        }
        if (cleanReason.length() > 200) {
            cleanReason = cleanReason.substring(0, 200);
        }
        if (expiresAt == null || !expiresAt.isAfter(LocalDateTime.now())) {
            throw new BizException("请选择晚于当前时间的有效期");
        }
        AiQuotaGrant grant = new AiQuotaGrant();
        grant.setOrgId(orgId);
        grant.setScopeType(type);
        grant.setScopeKey(key);
        grant.setCredits(credits);
        grant.setReason(cleanReason);
        grant.setExpiresAt(expiresAt);
        grant.setCreatedBy(operatorId);
        grant.setCreatedAt(LocalDateTime.now());
        grant.setRevoked(0);
        grantMapper.insert(grant);
        // 临时提额生效后，对应范围规则的历史预警自动完成
        List<AiQuotaRule> matched = ruleMapper.selectList(new LambdaQueryWrapper<AiQuotaRule>()
                .eq(AiQuotaRule::getOrgId, orgId)
                .eq(AiQuotaRule::getScopeType, type)
                .eq(AiQuotaRule::getScopeKey, key));
        for (AiQuotaRule rule : matched) {
            closeRuleAlerts(orgId, rule.getId(), operatorId);
        }
        return grantViews(orgId).stream().filter(item -> Objects.equals(item.get("id"), grant.getId()))
                .findFirst().orElseGet(() -> Map.of("id", grant.getId()));
    }

    private void closeRuleAlerts(Long orgId, Long ruleId, Long operatorId) {
        if (orgId == null || ruleId == null) {
            return;
        }
        try {
            todoService.closePendingByRef(orgId, "AI_QUOTA_ALERT", "AI_QUOTA_RULE_80", ruleId, operatorId);
            todoService.closePendingByRef(orgId, "AI_QUOTA_ALERT", "AI_QUOTA_RULE_100", ruleId, operatorId);
        } catch (Exception e) {
            log.debug("close rule alert skipped: {}", e.getMessage());
        }
    }

    public boolean revokeGrant(Long orgId, Long id) {
        AiQuotaGrant grant = id == null ? null : grantMapper.selectById(id);
        if (grant == null || !Objects.equals(grant.getOrgId(), orgId)) {
            throw new BizException(404, "提额记录不存在");
        }
        if (grant.getRevoked() == null || grant.getRevoked() == 0) {
            grant.setRevoked(1);
            grant.setRevokedAt(LocalDateTime.now());
            grantMapper.updateById(grant);
        }
        return true;
    }

    // ---------------- 功能开关 / 岗位授权 ----------------

    public Map<String, Object> updateFeatureRule(Long orgId, String action, Boolean enabled,
                                                 List<String> authorizedRoles) {
        AiCreditRule target = creditService.rules(orgId).stream()
                .filter(rule -> rule.getAction() != null && rule.getAction().equalsIgnoreCase(action))
                .findFirst().orElse(null);
        if (target == null) {
            throw new BizException(404, "功能规则不存在：" + action);
        }
        if (authorizedRoles != null) {
            Set<String> allowed = new LinkedHashSet<>(FEATURE_ROLE_CODES);
            for (Map<String, Object> custom : permissionService.customRoles(orgId)) {
                allowed.add(String.valueOf(custom.get("code")).toUpperCase(Locale.ROOT));
            }
            for (String role : authorizedRoles) {
                String code = role == null ? "" : role.trim().toUpperCase(Locale.ROOT);
                if (!code.isEmpty() && !allowed.contains(code)) {
                    throw new BizException("角色不存在：" + role);
                }
            }
        }
        return creditService.updateRule(orgId, target.getAction(), null, null, enabled, null,
                null, null, authorizedRoles);
    }

    // ---------------- 冻结 / 结算流水 ----------------

    public Map<String, Object> ledger(Long orgId, String status, String action, String keyword,
                                      long page, long size) {
        long current = Math.max(1, page);
        long pageSize = Math.min(100, Math.max(1, size));
        LambdaQueryWrapper<AiQuotaLedger> query = ledgerQuery(orgId, status, action, keyword);
        long total = ledgerMapper.selectCount(query);
        List<AiQuotaLedger> rows = ledgerMapper.selectList(ledgerQuery(orgId, status, action, keyword)
                .orderByDesc(AiQuotaLedger::getId)
                .last("limit " + pageSize + " offset " + ((current - 1) * pageSize)));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", ledgerViews(orgId, rows));
        result.put("total", total);
        result.put("page", current);
        result.put("size", pageSize);
        return result;
    }

    public byte[] exportLedger(Long orgId, String status, String action, String keyword) {
        List<AiQuotaLedger> rows = ledgerMapper.selectList(ledgerQuery(orgId, status, action, keyword)
                .orderByDesc(AiQuotaLedger::getId)
                .last("limit 5000"));
        List<Map<String, Object>> views = ledgerViews(orgId, rows);
        StringBuilder builder = new StringBuilder("\uFEFF");
        builder.append("流水ID,创建时间,结算时间,使用人,角色,功能,计费方式,预估数量,单位,单价(积分),预估冻结积分,实际数量,实际结算积分,状态,业务类型,业务ID,模型,Token,说明,原因\r\n");
        for (Map<String, Object> item : views) {
            appendCsvRow(builder,
                    value(item.get("id")) + "", time(item.get("createdAt")), time(item.get("settledAt")),
                    value(item.get("userName")), value(item.get("roleLabel")),
                    value(item.get("actionName")) + "(" + value(item.get("action")) + ")",
                    value(item.get("billingModeLabel")), number(item.get("quantity")),
                    value(item.get("unitName")), value(item.get("unitPrice")),
                    value(item.get("estimatedCredits")), number(item.get("actualQuantity")),
                    value(item.get("finalCredits")), value(item.get("statusLabel")),
                    value(item.get("bizType")), value(item.get("bizId")),
                    value(item.get("model")), value(item.get("tokens")),
                    value(item.get("note")), value(item.get("reason")));
        }
        return builder.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    private LambdaQueryWrapper<AiQuotaLedger> ledgerQuery(Long orgId, String status, String action, String keyword) {
        LambdaQueryWrapper<AiQuotaLedger> query = new LambdaQueryWrapper<AiQuotaLedger>()
                .eq(AiQuotaLedger::getOrgId, orgId);
        if (status != null && !status.isBlank() && !"ALL".equalsIgnoreCase(status)) {
            query.eq(AiQuotaLedger::getStatus, status.trim().toUpperCase(Locale.ROOT));
        }
        if (action != null && !action.isBlank() && !"ALL".equalsIgnoreCase(action)) {
            query.eq(AiQuotaLedger::getAction, action.trim());
        }
        String kw = keyword == null ? "" : keyword.trim();
        if (!kw.isEmpty()) {
            if (kw.length() > 60) {
                throw new BizException("搜索关键词最多 60 个字");
            }
            query.and(w -> w.like(AiQuotaLedger::getUserName, kw)
                    .or().like(AiQuotaLedger::getAction, kw)
                    .or().like(AiQuotaLedger::getNote, kw)
                    .or().like(AiQuotaLedger::getReason, kw));
        }
        return query;
    }

    private List<Map<String, Object>> ledgerViews(Long orgId, List<AiQuotaLedger> rows) {
        Map<String, String> actionNames = new LinkedHashMap<>();
        for (AiCreditRule rule : creditService.rules(orgId)) {
            actionNames.put(rule.getAction(), rule.getName());
        }
        List<Map<String, Object>> views = new ArrayList<>();
        for (AiQuotaLedger row : rows) {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("id", row.getId());
            view.put("userId", row.getUserId());
            view.put("userName", row.getUserName() == null || row.getUserName().isBlank()
                    ? "系统/AI 自动任务" : row.getUserName());
            view.put("role", row.getRole());
            view.put("roleLabel", row.getRole() == null ? "" : permissionService.labelFor(orgId, row.getRole()));
            view.put("action", row.getAction());
            view.put("actionName", actionNames.getOrDefault(row.getAction(), row.getAction()));
            view.put("billingMode", CreditService.normalizeMode(row.getBillingMode()));
            view.put("billingModeLabel", CreditService.billingModeLabel(row.getBillingMode()));
            view.put("unitName", CreditService.billingUnitName(row.getBillingMode()));
            view.put("quantity", row.getQuantity());
            view.put("unitPrice", row.getUnitPrice());
            view.put("estimatedCredits", row.getEstimatedCredits());
            view.put("actualQuantity", row.getActualQuantity());
            view.put("finalCredits", row.getFinalCredits());
            view.put("status", row.getStatus());
            view.put("statusLabel", statusLabel(row.getStatus()));
            view.put("bizType", row.getBizType());
            view.put("bizId", row.getBizId());
            view.put("model", row.getModel());
            view.put("tokens", (row.getPromptTokens() == null ? 0 : row.getPromptTokens())
                    + (row.getCompletionTokens() == null ? 0 : row.getCompletionTokens()));
            view.put("note", row.getNote());
            view.put("reason", row.getReason());
            view.put("createdAt", row.getCreatedAt());
            view.put("settledAt", row.getSettledAt());
            views.add(view);
        }
        return views;
    }

    private String statusLabel(String status) {
        return switch (status == null ? "" : status) {
            case "FROZEN" -> "冻结中";
            case "SETTLED" -> "已结算";
            case "RELEASED" -> "已退回";
            case "DENIED" -> "已拦截";
            default -> status;
        };
    }

    // ---------------- 异常预警 ----------------

    private List<Map<String, Object>> buildAlerts(Long orgId, List<Map<String, Object>> quotaRules) {
        List<Map<String, Object>> alerts = new ArrayList<>();
        AiQuota quota = creditService.quota(orgId);
        int capacity = creditService.capacity(quota);
        int occupied = creditService.usedOf(quota) + creditService.frozenOf(quota);
        if (capacity > 0 && occupied * 100L >= capacity * 80L) {
            boolean empty = occupied >= capacity;
            int percent = (int) Math.min(100, Math.round(occupied * 100.0 / capacity));
            alerts.add(alert(empty ? "DANGER" : "WARN", "ORG_QUOTA",
                    empty ? "机构 AI 额度已用尽" : "机构 AI 额度已使用 " + percent + "%",
                    "已用/冻结 " + occupied + " / " + capacity + " 分，剩余 " + Math.max(0, capacity - occupied)
                            + " 分；达到 80% 已预警，达到 100% 后所有 AI 与高消耗功能将被拦截。", null));
        }
        for (Map<String, Object> rule : quotaRules) {
            if (!Boolean.TRUE.equals(rule.get("enabled"))) {
                continue;
            }
            int limit = ((Number) rule.get("effectiveLimit")).intValue();
            long usage = ((Number) rule.get("used")).longValue();
            if (limit <= 0 || usage * 100L < limit * 80L) {
                continue;
            }
            boolean empty = usage >= limit;
            alerts.add(alert(empty ? "DANGER" : "WARN", "RULE",
                    value(rule.get("targetName")) + value(rule.get("periodLabel"))
                            + (empty ? "已用尽" : "已使用 " + rule.get("usagePercent") + "%"),
                    "已用/冻结 " + usage + " / " + limit + " 分（含临时提额 "
                            + rule.get("grantCredits") + " 分），剩余 " + rule.get("remaining") + " 分。",
                    rule.get("id")));
        }
        LocalDateTime weekAgo = LocalDateTime.now().minusDays(7);
        List<AiQuotaLedger> denied = ledgerMapper.selectList(new LambdaQueryWrapper<AiQuotaLedger>()
                .eq(AiQuotaLedger::getOrgId, orgId)
                .eq(AiQuotaLedger::getStatus, "DENIED")
                .ge(AiQuotaLedger::getCreatedAt, weekAgo)
                .orderByDesc(AiQuotaLedger::getId)
                .last("limit 50"));
        if (!denied.isEmpty()) {
            List<String> samples = denied.stream().limit(5)
                    .map(row -> (row.getUserName() == null ? "未知" : row.getUserName())
                            + "·" + row.getAction() + "：" + (row.getReason() == null ? "已拦截" : row.getReason()))
                    .toList();
            alerts.add(alert("WARN", "DENIED", "近 7 天有 " + denied.size() + " 次额度/授权拦截",
                    String.join("；", samples), null));
        }
        LocalDateTime staleBefore = LocalDateTime.now().minusMinutes(30);
        long stale = ledgerMapper.selectCount(new LambdaQueryWrapper<AiQuotaLedger>()
                .eq(AiQuotaLedger::getOrgId, orgId)
                .eq(AiQuotaLedger::getStatus, "FROZEN")
                .lt(AiQuotaLedger::getCreatedAt, staleBefore));
        if (stale > 0) {
            alerts.add(alert("WARN", "FROZEN_STALE", "存在 " + stale + " 笔超过 30 分钟未结算的冻结",
                    "定时任务会自动退回超时冻结；如频繁出现请检查生成任务是否异常中断。", null));
        }
        alerts.sort(Comparator.comparingInt(item -> switch (String.valueOf(item.get("level"))) {
            case "DANGER" -> 0;
            case "WARN" -> 1;
            default -> 2;
        }));
        return alerts;
    }

    private Map<String, Object> alert(String level, String type, String title, String detail, Object refId) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("level", level);
        item.put("type", type);
        item.put("title", title);
        item.put("detail", detail);
        item.put("refId", refId);
        item.put("createdAt", LocalDateTime.now());
        return item;
    }

    // ---------------- 基础辅助 ----------------

    private String validateAndNormalizeKey(Long orgId, String type, String rawKey) {
        switch (type) {
            case "ORG" -> {
                return "ORG";
            }
            case "ROLE" -> {
                String key = rawKey == null ? "" : rawKey.trim().toUpperCase(Locale.ROOT);
                if (key.isEmpty() || !permissionService.roleExists(orgId, key)) {
                    throw new BizException("角色不存在：" + rawKey);
                }
                return key;
            }
            case "CAMPUS" -> {
                Long campusId = parseId(rawKey, "请选择校区");
                Campus campus = campusMapper.selectById(campusId);
                if (campus == null || !Objects.equals(campus.getOrgId(), orgId)) {
                    throw new BizException("校区不存在");
                }
                return String.valueOf(campusId);
            }
            case "USER" -> {
                Long userId = parseId(rawKey, "请选择员工");
                SysUser user = userMapper.selectById(userId);
                if (user == null || !Objects.equals(user.getOrgId(), orgId)
                        || "PARENT".equalsIgnoreCase(user.getRole())) {
                    throw new BizException("员工不存在");
                }
                return String.valueOf(userId);
            }
            default -> throw new BizException("额度范围不合法");
        }
    }

    private Long parseId(String raw, String message) {
        try {
            return Long.valueOf(raw == null ? "" : raw.trim());
        } catch (Exception e) {
            throw new BizException(message);
        }
    }

    private Map<Long, String> campusNames(Long orgId) {
        Map<Long, String> names = new LinkedHashMap<>();
        List<Campus> campuses = campusMapper.selectList(new LambdaQueryWrapper<Campus>()
                .eq(Campus::getOrgId, orgId)
                .orderByAsc(Campus::getSortNo)
                .orderByAsc(Campus::getId));
        for (Campus campus : campuses) {
            names.put(campus.getId(), campus.getName());
        }
        return names;
    }

    private Map<Long, SysUser> userMap(Long orgId) {
        Map<Long, SysUser> users = new LinkedHashMap<>();
        List<SysUser> rows = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getOrgId, orgId)
                .orderByAsc(SysUser::getId));
        for (SysUser user : rows) {
            users.put(user.getId(), user);
        }
        return users;
    }

    private String targetName(Long orgId, String type, String key, Map<Long, String> campusNames,
                              Map<Long, SysUser> users) {
        return switch (type) {
            case "ORG" -> "机构总";
            case "CAMPUS" -> campusNames.getOrDefault(parseLongQuiet(key), "校区#" + key);
            case "ROLE" -> permissionService.labelFor(orgId, key) + "（" + key + "）";
            case "USER" -> {
                SysUser user = users.get(parseLongQuiet(key));
                yield user == null ? "员工#" + key : user.getName() + "（" + user.getUsername() + "）";
            }
            default -> key;
        };
    }

    private Long parseLongQuiet(String value) {
        try {
            return Long.valueOf(value);
        } catch (Exception e) {
            return null;
        }
    }

    private String scopeTypeLabel(String type) {
        return switch (type == null ? "" : type) {
            case "ORG" -> "机构总";
            case "CAMPUS" -> "校区/部门";
            case "ROLE" -> "岗位/角色";
            case "USER" -> "个人";
            default -> type;
        };
    }

    private void appendCsvRow(StringBuilder builder, String... cells) {
        for (int i = 0; i < cells.length; i++) {
            if (i > 0) {
                builder.append(',');
            }
            String text = cells[i] == null ? "" : cells[i];
            if (text.contains(",") || text.contains("\"") || text.contains("\n")) {
                builder.append('"').append(text.replace("\"", "\"\"")).append('"');
            } else {
                builder.append(text);
            }
        }
        builder.append("\r\n");
    }

    private String time(Object value) {
        if (value instanceof LocalDateTime time) {
            return time.format(DATE_TIME);
        }
        return value == null ? "" : value.toString().replace('T', ' ');
    }

    private String number(Object value) {
        if (value instanceof BigDecimal decimal) {
            return decimal.stripTrailingZeros().toPlainString();
        }
        return value == null ? "" : String.valueOf(value);
    }

    private String value(Object value) {
        return value == null ? "" : String.valueOf(value);
    }
}
