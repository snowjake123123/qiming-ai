package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.entity.AiCreditLog;
import com.qiming.ai.entity.AiCreditRule;
import com.qiming.ai.entity.AiQuota;
import com.qiming.ai.entity.AiQuotaGrant;
import com.qiming.ai.entity.AiQuotaLedger;
import com.qiming.ai.entity.AiQuotaRule;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.AiCreditLogMapper;
import com.qiming.ai.mapper.AiQuotaGrantMapper;
import com.qiming.ai.mapper.AiQuotaLedgerMapper;
import com.qiming.ai.mapper.AiQuotaRuleMapper;
import com.qiming.ai.mapper.SysUserMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * AI 额度管控运行时：功能授权校验 → 生成前按预估用量冻结 → 成功后按实际结算 → 失败/超时退回。
 * 四级额度：机构总额（ai_quota）、校区/部门、岗位/角色、个人（ai_quota_rule + 临时提额）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AiQuotaService {

    public record Hold(Long id, String action, String name, String billingMode,
                       double units, int unitPrice, int estimatedCredits) {
    }

    private record Actor(Long userId, String role, String userName, Long campusId) {
    }

    private final CreditService creditService;
    private final PermissionService permissionService;
    private final AiQuotaRuleMapper ruleMapper;
    private final AiQuotaGrantMapper grantMapper;
    private final AiQuotaLedgerMapper ledgerMapper;
    private final AiCreditLogMapper creditLogMapper;
    private final SysUserMapper userMapper;
    private final TodoService todoService;

    /**
     * 生成前校验并冻结预估额度。任何一步不通过都会写一条 DENIED 流水并抛出中文业务异常，
     * 让调用方立即拦截（不创建任务 / 不调用外部付费服务）。
     */
    public synchronized Hold begin(Long orgId, Long userId, String action, double rawQuantity,
                                   String bizType, Long bizId) {
        String act = action == null ? "" : action.trim();
        Actor actor = resolveActor(orgId, userId);
        AiCreditRule rule = creditService.ruleFor(orgId, act);
        String mode = CreditService.normalizeMode(rule.getBillingMode());
        String name = rule.getName() == null || rule.getName().isBlank() ? act : rule.getName();
        int unitPrice = rule.getCredits() == null ? 1 : Math.max(0, rule.getCredits());
        double units = unitsFor(mode, rawQuantity);
        int estimated = (int) Math.ceil(units * unitPrice - 1e-9);

        // 1. 功能开关与岗位授权
        if (rule.getEnabled() != null && rule.getEnabled() == 0) {
            String reason = "「" + name + "」已被管理员关闭，请联系校长在「积分与套餐 · 额度管控」中开启";
            deny(orgId, actor, act, mode, units, unitPrice, estimated, bizType, bizId, reason);
            throw new BizException(403, reason);
        }
        List<String> allowedRoles = CreditService.splitRoles(rule.getAuthorizedRoles());
        if (!allowedRoles.isEmpty() && !"SYSTEM".equals(actor.role()) && !allowedRoles.contains(actor.role())) {
            String roleLabel = permissionService.labelFor(orgId, actor.role());
            String reason = "当前角色「" + (roleLabel == null || roleLabel.isBlank() ? actor.role() : roleLabel)
                    + "」未开通「" + name + "」功能，请联系管理员在「积分与套餐 · 额度管控」中授权";
            deny(orgId, actor, act, mode, units, unitPrice, estimated, bizType, bizId, reason);
            throw new BizException(403, reason);
        }

        // 2. 机构总额度（套餐 + 充值赠送 - 已用 - 冻结）
        AiQuota quota = creditService.quota(orgId);
        int available = creditService.capacity(quota) - creditService.usedOf(quota) - creditService.frozenOf(quota);
        if (estimated > available) {
            String reason = "机构 AI 额度不足（可用 " + Math.max(0, available) + " 分，本次需冻结 " + estimated
                    + " 分），请联系管理员充值或临时提额";
            deny(orgId, actor, act, mode, units, unitPrice, estimated, bizType, bizId, reason);
            throw new BizException(429, reason);
        }

        // 3. 四级额度规则：机构总 / 校区部门 / 岗位角色 / 个人（含临时提额）
        List<AiQuotaRule> rules = ruleMapper.selectList(new LambdaQueryWrapper<AiQuotaRule>()
                .eq(AiQuotaRule::getOrgId, orgId)
                .eq(AiQuotaRule::getEnabled, 1));
        boolean hasPersonalRule = false;
        for (AiQuotaRule qr : rules) {
            if (!matchesScope(qr, orgId, actor)) {
                continue;
            }
            String scopeType = normalizeScopeType(qr.getScopeType());
            if ("USER".equals(scopeType) || "ROLE".equals(scopeType)) {
                hasPersonalRule = true;
            }
            int limit = limitOf(qr, orgId);
            LocalDateTime since = periodStart(qr.getPeriod());
            long usage = usageSince(orgId, qr.getScopeType(), qr.getScopeKey(), actor.role(), actor.campusId(), since);
            if (usage + estimated > limit) {
                long remain = Math.max(0, limit - usage);
                String periodLabel = "DAY".equalsIgnoreCase(qr.getPeriod()) ? "日" : "月";
                String reason = scopeLabel(qr, actor) + periodLabel + "额度不足（已用/冻结 " + usage + " 分，上限 "
                        + limit + " 分，剩余 " + remain + " 分，本次需 " + estimated + " 分），已立即拦截；"
                        + "请联系校长在「积分与套餐 · 额度管控」中调整额度或临时提额";
                deny(orgId, actor, act, mode, units, unitPrice, estimated, bizType, bizId, reason);
                throw new BizException(429, reason);
            }
        }
        // 默认保护：未给个人/岗位配置规则时，单个非管理员员工月度最多使用机构可用额度的 50%，
        // 避免一个账号悄悄耗尽全机构额度；配置显式规则 / 临时提额后以配置为准
        if (!hasPersonalRule && actor.userId() != null
                && !"BOSS".equals(actor.role()) && !"PLATFORM_ADMIN".equals(actor.role())
                && !"SYSTEM".equals(actor.role())) {
            int fallbackLimit = (int) Math.floor(creditService.capacity(quota) * 0.5);
            if (fallbackLimit > 0) {
                long usage = usageSince(orgId, "USER", String.valueOf(actor.userId()), actor.role(),
                        actor.campusId(), periodStart("MONTH"));
                if (usage + estimated > fallbackLimit) {
                    String reason = "个人「" + (actor.userName() == null || actor.userName().isBlank()
                            ? "员工" : actor.userName()) + "」月额度不足：未配置个人/岗位额度时，默认单员工月度上限为机构额度的 50%（已用/冻结 "
                            + usage + " 分，上限 " + fallbackLimit + " 分，本次需 " + estimated
                            + " 分），已立即拦截；请联系校长在「积分与套餐 · 额度管控」中配置个人/岗位额度或临时提额";
                    deny(orgId, actor, act, mode, units, unitPrice, estimated, bizType, bizId, reason);
                    throw new BizException(429, reason);
                }
            }
        }

        // 4. 写入冻结流水并占用机构额度
        AiQuotaLedger ledger = new AiQuotaLedger();
        ledger.setOrgId(orgId);
        ledger.setUserId(actor.userId());
        ledger.setUserName(actor.userName());
        ledger.setRole(actor.role());
        ledger.setCampusId(actor.campusId());
        ledger.setAction(act);
        ledger.setBillingMode(mode);
        ledger.setQuantity(BigDecimal.valueOf(units));
        ledger.setUnitPrice(unitPrice);
        ledger.setEstimatedCredits(estimated);
        ledger.setFinalCredits(0);
        ledger.setStatus("FROZEN");
        ledger.setBizType(bizType);
        ledger.setBizId(bizId);
        ledger.setNote("生成前按预估用量冻结");
        ledger.setCreatedAt(LocalDateTime.now());
        ledger.setUpdatedAt(LocalDateTime.now());
        ledgerMapper.insert(ledger);
        if (estimated > 0) {
            creditService.addFrozen(orgId, estimated);
        }
        return new Hold(ledger.getId(), act, name, mode, units, unitPrice, estimated);
    }

    /**
     * 成功后按实际用量结算：释放冻结并按最终积分计入已用，同时写积分明细与明细预警
     */
    public synchronized int settle(Long holdId, double rawQuantity, String model,
                                   int promptTokens, int completionTokens, String note) {
        if (holdId == null) {
            return 0;
        }
        AiQuotaLedger row = ledgerMapper.selectById(holdId);
        if (row == null || !"FROZEN".equals(row.getStatus())) {
            return 0;
        }
        String mode = CreditService.normalizeMode(row.getBillingMode());
        double units = unitsFor(mode, rawQuantity);
        int unitPrice = row.getUnitPrice() == null ? 0 : Math.max(0, row.getUnitPrice());
        int finalCredits = (int) Math.ceil(units * unitPrice - 1e-9);
        if (finalCredits < 0) {
            finalCredits = 0;
        }
        int estimated = row.getEstimatedCredits() == null ? 0 : row.getEstimatedCredits();
        LocalDateTime now = LocalDateTime.now();
        row.setStatus("SETTLED");
        row.setActualQuantity(BigDecimal.valueOf(units));
        row.setFinalCredits(finalCredits);
        row.setModel(model);
        row.setPromptTokens(Math.max(0, promptTokens));
        row.setCompletionTokens(Math.max(0, completionTokens));
        row.setSettledAt(now);
        row.setUpdatedAt(now);
        row.setNote(note == null || note.isBlank() ? "按实际用量结算" : note);
        ledgerMapper.updateById(row);

        AiQuota quota = creditService.settleFrozen(row.getOrgId(), estimated, finalCredits);

        AiCreditLog logRow = new AiCreditLog();
        logRow.setOrgId(row.getOrgId());
        logRow.setUserId(row.getUserId());
        logRow.setAction(row.getAction());
        logRow.setModel(model);
        logRow.setPromptTokens(Math.max(0, promptTokens));
        logRow.setCompletionTokens(Math.max(0, completionTokens));
        logRow.setCredits(finalCredits);
        logRow.setBalanceAfter(creditService.balance(quota));
        logRow.setBizType(row.getBizType());
        logRow.setBizId(row.getBizId());
        String detail = "额度结算：" + row.getAction() + " " + formatNumber(units) + " "
                + CreditService.billingUnitName(mode) + " × " + unitPrice + " = " + finalCredits + " 分";
        if (note != null && !note.isBlank()) {
            detail += "（" + note + "）";
        }
        logRow.setNote(trim(detail, 280));
        logRow.setCreatedAt(now);
        try {
            creditLogMapper.insert(logRow);
        } catch (Exception e) {
            log.warn("ai credit log insert failed: {}", e.getMessage());
        }
        checkScopeAlerts(row, estimated, finalCredits);
        return finalCredits;
    }

    /**
     * 失败 / 超时 / 取消：退回冻结额度，不计入已用（流水留痕 RELEASED）
     */
    public synchronized void release(Long holdId, String reason) {
        if (holdId == null) {
            return;
        }
        AiQuotaLedger row = ledgerMapper.selectById(holdId);
        if (row == null || !"FROZEN".equals(row.getStatus())) {
            return;
        }
        int estimated = row.getEstimatedCredits() == null ? 0 : row.getEstimatedCredits();
        LocalDateTime now = LocalDateTime.now();
        row.setStatus("RELEASED");
        row.setActualQuantity(BigDecimal.ZERO);
        row.setFinalCredits(0);
        row.setReason(trim(reason, 280));
        row.setNote("冻结已退回" + (reason == null || reason.isBlank() ? "" : "：" + reason));
        row.setNote(trim(row.getNote(), 300));
        row.setSettledAt(now);
        row.setUpdatedAt(now);
        ledgerMapper.updateById(row);
        if (estimated > 0) {
            creditService.releaseFrozen(row.getOrgId(), estimated);
        }
    }

    /** 补写业务 id，方便从任务 / 打卡记录反查额度流水 */
    public void bindBiz(Long holdId, Long bizId) {
        if (holdId == null || bizId == null) {
            return;
        }
        try {
            AiQuotaLedger row = ledgerMapper.selectById(holdId);
            if (row != null && row.getBizId() == null) {
                row.setBizId(bizId);
                row.setUpdatedAt(LocalDateTime.now());
                ledgerMapper.updateById(row);
            }
        } catch (Exception e) {
            log.debug("bind quota ledger biz skipped: {}", e.getMessage());
        }
    }

    /**
     * 超时冻结自动退回：服务重启、异步任务丢失等场景兜底，避免额度长期被占用
     */
    public synchronized int expireStaleHolds(int minutes) {
        LocalDateTime cutoff = LocalDateTime.now().minusMinutes(Math.max(5, minutes));
        List<AiQuotaLedger> stale = ledgerMapper.selectList(new LambdaQueryWrapper<AiQuotaLedger>()
                .eq(AiQuotaLedger::getStatus, "FROZEN")
                .lt(AiQuotaLedger::getCreatedAt, cutoff));
        int count = 0;
        for (AiQuotaLedger row : stale) {
            release(row.getId(), "冻结超过 " + minutes + " 分钟自动退回");
            count++;
        }
        return count;
    }

    // ---------------- 规则 / 额度计算 ----------------

    /** 计算某条额度规则的周期起始时间（自然日 / 自然月） */
    public static LocalDateTime periodStart(String period) {
        LocalDate today = LocalDate.now();
        if ("DAY".equalsIgnoreCase(period)) {
            return today.atStartOfDay();
        }
        return today.withDayOfMonth(1).atStartOfDay();
    }

    /** 规则上限 + 有效期内未撤销的临时提额 */
    public int limitOf(AiQuotaRule rule, Long orgId) {
        int base = rule.getLimitCredits() == null ? 0 : Math.max(0, rule.getLimitCredits());
        return base + activeGrantCredits(orgId, rule.getScopeType(), rule.getScopeKey());
    }

    public int activeGrantCredits(Long orgId, String scopeType, String scopeKey) {
        List<AiQuotaGrant> grants = grantMapper.selectList(new LambdaQueryWrapper<AiQuotaGrant>()
                .eq(AiQuotaGrant::getOrgId, orgId)
                .eq(AiQuotaGrant::getScopeType, normalizeScopeType(scopeType))
                .eq(AiQuotaGrant::getScopeKey, normalizeScopeKey(scopeType, scopeKey))
                .eq(AiQuotaGrant::getRevoked, 0)
                .gt(AiQuotaGrant::getExpiresAt, LocalDateTime.now()));
        int total = 0;
        for (AiQuotaGrant grant : grants) {
            total += grant.getCredits() == null ? 0 : Math.max(0, grant.getCredits());
        }
        return total;
    }

    /** 范围内当前周期已用（已结算 + 冻结中）的积分：按 scopeType 聚合流水 */
    public long usageSince(Long orgId, String scopeType, String scopeKey, String role, Long campusId,
                           LocalDateTime since) {
        try {
            QueryWrapper<AiQuotaLedger> query = new QueryWrapper<>();
            query.select("COALESCE(SUM(CASE WHEN status = 'SETTLED' THEN final_credits ELSE estimated_credits END), 0)");
            query.eq("org_id", orgId);
            query.in("status", List.of("SETTLED", "FROZEN"));
            query.ge("created_at", since);
            String type = normalizeScopeType(scopeType);
            switch (type) {
                case "USER" -> query.eq("user_id", Long.valueOf(scopeKey.trim()));
                case "ROLE" -> query.eq("role", scopeKey.trim().toUpperCase(Locale.ROOT));
                case "CAMPUS" -> query.eq("campus_id", Long.valueOf(scopeKey.trim()));
                default -> {
                    // ORG 级：整个机构
                }
            }
            List<Object> values = ledgerMapper.selectObjs(query);
            if (values == null || values.isEmpty() || values.get(0) == null) {
                return 0L;
            }
            Object value = values.get(0);
            if (value instanceof Number number) {
                return number.longValue();
            }
            return new BigDecimal(String.valueOf(value)).longValue();
        } catch (Exception e) {
            log.debug("quota usage sum skipped: {}", e.getMessage());
            return 0L;
        }
    }

    public static String normalizeScopeType(String scopeType) {
        String type = scopeType == null ? "" : scopeType.trim().toUpperCase(Locale.ROOT);
        return switch (type) {
            case "ORG", "CAMPUS", "ROLE", "USER" -> type;
            default -> "";
        };
    }

    public static String normalizeScopeKey(String scopeType, String scopeKey) {
        String type = normalizeScopeType(scopeType);
        String key = scopeKey == null ? "" : scopeKey.trim();
        return switch (type) {
            case "ORG" -> "ORG";
            case "ROLE", "CAMPUS", "USER" -> type.equals("ROLE") ? key.toUpperCase(Locale.ROOT) : key;
            default -> key;
        };
    }

    public static double unitsForMode(String mode, double rawQuantity) {
        String normalized = CreditService.normalizeMode(mode);
        if (CreditService.BILLING_PER_CALL.equals(normalized)) {
            return 1;
        }
        double raw = Math.max(0, rawQuantity);
        if (raw <= 0) {
            return 0;
        }
        return switch (normalized) {
            case CreditService.BILLING_PER_SECOND -> Math.ceil(raw);
            case CreditService.BILLING_PER_MINUTE -> Math.ceil(raw / 60.0);
            case CreditService.BILLING_PER_TOKEN -> Math.ceil(raw / 1000.0);
            default -> 1;
        };
    }

    private double unitsFor(String mode, double rawQuantity) {
        return unitsForMode(mode, rawQuantity);
    }

    private boolean matchesScope(AiQuotaRule rule, Long orgId, Actor actor) {
        String type = normalizeScopeType(rule.getScopeType());
        String key = normalizeScopeKey(rule.getScopeType(), rule.getScopeKey());
        if (type.isEmpty() || key.isEmpty()) {
            return false;
        }
        return switch (type) {
            case "ORG" -> true;
            case "CAMPUS" -> actor.campusId() != null && key.equals(String.valueOf(actor.campusId()));
            case "ROLE" -> actor.role() != null && key.equalsIgnoreCase(actor.role());
            case "USER" -> actor.userId() != null && key.equals(String.valueOf(actor.userId()));
            default -> false;
        };
    }

    private String scopeLabel(AiQuotaRule rule, Actor actor) {
        return switch (normalizeScopeType(rule.getScopeType())) {
            case "ORG" -> "机构总";
            case "CAMPUS" -> "校区「#" + rule.getScopeKey() + "」";
            case "ROLE" -> "岗位「" + rule.getScopeKey() + "」";
            case "USER" -> "个人「" + (actor.userName() == null || actor.userName().isBlank()
                    ? rule.getScopeKey() : actor.userName()) + "」";
            default -> "当前";
        };
    }

    private Actor resolveActor(Long orgId, Long userId) {
        if (userId == null) {
            return new Actor(null, "SYSTEM", "系统任务", null);
        }
        SysUser user = userMapper.selectById(userId);
        if (user == null || !Objects.equals(user.getOrgId(), orgId)) {
            throw new BizException(401, "账号信息异常，请重新登录");
        }
        String role = user.getRole() == null ? "" : user.getRole().trim().toUpperCase(Locale.ROOT);
        return new Actor(user.getId(), role, user.getName(), user.getCampusId());
    }

    private void deny(Long orgId, Actor actor, String action, String mode, double units, int unitPrice,
                      int estimated, String bizType, Long bizId, String reason) {
        try {
            AiQuotaLedger row = new AiQuotaLedger();
            row.setOrgId(orgId);
            row.setUserId(actor.userId());
            row.setUserName(actor.userName());
            row.setRole(actor.role());
            row.setCampusId(actor.campusId());
            row.setAction(action);
            row.setBillingMode(mode);
            row.setQuantity(BigDecimal.valueOf(units));
            row.setUnitPrice(unitPrice);
            row.setEstimatedCredits(estimated);
            row.setActualQuantity(BigDecimal.ZERO);
            row.setFinalCredits(0);
            row.setStatus("DENIED");
            row.setBizType(bizType);
            row.setBizId(bizId);
            row.setReason(trim(reason, 280));
            row.setNote("超出额度或未授权，已拦截");
            row.setCreatedAt(LocalDateTime.now());
            row.setSettledAt(LocalDateTime.now());
            row.setUpdatedAt(LocalDateTime.now());
            ledgerMapper.insert(row);
        } catch (Exception e) {
            log.warn("quota deny ledger insert failed: {}", e.getMessage());
        }
    }

    /**
     * 规则额度达到 80% / 100% 时给校长生成一次预警待办，按周期内首次越过阈值触发
     */
    private void checkScopeAlerts(AiQuotaLedger row, int estimatedFrozen, int finalCredits) {
        try {
            Actor actor = new Actor(row.getUserId(), row.getRole(), row.getUserName(), row.getCampusId());
            List<AiQuotaRule> rules = ruleMapper.selectList(new LambdaQueryWrapper<AiQuotaRule>()
                    .eq(AiQuotaRule::getOrgId, row.getOrgId())
                    .eq(AiQuotaRule::getEnabled, 1));
            Long bossId = null;
            for (AiQuotaRule qr : rules) {
                if (!matchesScope(qr, row.getOrgId(), actor)) {
                    continue;
                }
                int limit = limitOf(qr, row.getOrgId());
                if (limit <= 0) {
                    continue;
                }
                long usage = usageSince(row.getOrgId(), qr.getScopeType(), qr.getScopeKey(),
                        row.getRole(), row.getCampusId(), periodStart(qr.getPeriod()));
                long before = Math.max(0, usage - finalCredits);
                if (usage * 100L >= limit * 80L && before * 100L < limit * 80L) {
                    if (bossId == null) {
                        bossId = bossId(row.getOrgId());
                    }
                    String periodLabel = "DAY".equalsIgnoreCase(qr.getPeriod()) ? "日" : "月";
                    String target = scopeLabel(qr, actor);
                    String title = "AI 额度预警：" + target + periodLabel + "额度已用 80%";
                    String content = target + "的" + periodLabel + "额度已用/冻结 " + usage + " / " + limit
                            + " 分（含临时提额），剩余 " + Math.max(0, limit - usage)
                            + " 分。请到「积分与套餐 · 额度管控」查看明细，必要时调整额度或临时提额。";
                    todoService.createIfAbsent(row.getOrgId(), null, "AI_QUOTA_ALERT", title, content,
                            "AI_QUOTA_RULE_80", qr.getId(), bossId, LocalDateTime.now().plusDays(1));
                }
                if (usage * 100L >= limit * 100L && before * 100L < limit * 100L) {
                    if (bossId == null) {
                        bossId = bossId(row.getOrgId());
                    }
                    String periodLabel = "DAY".equalsIgnoreCase(qr.getPeriod()) ? "日" : "月";
                    String target = scopeLabel(qr, actor);
                    String title = "AI 额度已用尽：" + target + periodLabel + "额度";
                    String content = target + "的" + periodLabel + "额度已全部用完（" + usage + " / " + limit
                            + " 分），该范围内继续使用 AI 或高消耗功能会被立即拦截。请到「积分与套餐 · 额度管控」调整额度或临时提额。";
                    todoService.createIfAbsent(row.getOrgId(), null, "AI_QUOTA_ALERT", title, content,
                            "AI_QUOTA_RULE_100", qr.getId(), bossId, LocalDateTime.now().plusDays(1));
                }
            }
        } catch (Exception e) {
            log.warn("quota scope alert failed: {}", e.getMessage());
        }
    }

    private Long bossId(Long orgId) {
        SysUser boss = userMapper.selectOne(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getOrgId, orgId)
                .eq(SysUser::getRole, "BOSS")
                .eq(SysUser::getStatus, "ACTIVE")
                .orderByAsc(SysUser::getId)
                .last("limit 1"));
        return boss == null ? null : boss.getId();
    }

    private String formatNumber(double value) {
        if (Math.abs(value - Math.rint(value)) < 0.0001) {
            return String.valueOf((long) Math.rint(value));
        }
        return String.format(Locale.ROOT, "%.2f", value);
    }

    private String trim(String text, int max) {
        if (text == null) {
            return null;
        }
        return text.length() <= max ? text : text.substring(0, max);
    }
}
