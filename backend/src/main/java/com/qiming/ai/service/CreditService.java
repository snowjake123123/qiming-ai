package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.entity.AiCreditLog;
import com.qiming.ai.entity.AiCreditRecharge;
import com.qiming.ai.entity.AiCreditRule;
import com.qiming.ai.entity.AiQuota;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.AiCreditLogMapper;
import com.qiming.ai.mapper.AiCreditRechargeMapper;
import com.qiming.ai.mapper.AiCreditRuleMapper;
import com.qiming.ai.mapper.AiQuotaMapper;
import com.qiming.ai.mapper.SysUserMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * AI 积分：按动作扣分、充值赠送、余额预警与月度重置
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CreditService {

    public record RuleDef(String action, String name, int credits, String description) {
    }

    public static final List<RuleDef> DEFAULT_RULES = List.of(
            new RuleDef("wecom_auto_reply", "AI 接待一条", 5, "企微客服自动接待家长消息"),
            new RuleDef("lead_insight", "线索画像分析", 3, "意向评分、判断与下一步建议"),
            new RuleDef("lesson_plan", "备课生成", 10, "生成教学目标、流程与分层任务"),
            new RuleDef("courseware_revision", "课件改版", 15, "基于基线课件生成改版内容"),
            new RuleDef("homework_review", "作业批改", 6, "识别作业照片并给出批改意见"),
            new RuleDef("quiz_generate", "动态出题", 5, "按教材与学生薄弱点生成测评题"),
            new RuleDef("quiz_voice", "语音评测", 2, "语音问答逐题识别与评分"),
            new RuleDef("checkin_comment", "打卡点评", 2, "打卡朗读评分与老师点评"),
            new RuleDef("wecom_analysis", "会话分析", 4, "企微会话诉求、异议与回复建议"),
            new RuleDef("quality_check", "会话质检", 4, "企微会话合规与服务质量检查"),
            new RuleDef("script_generate", "话术生成", 3, "按场景生成销售话术"),
            new RuleDef("feedback_draft", "课后反馈", 3, "生成家长可读的课后反馈"),
            new RuleDef("material_analyze", "教材识别", 8, "识别教材照片并结构化"),
            new RuleDef("content_pack", "图文课生成", 8, "把教材转成家长可读的图文课"),
            new RuleDef("business_ask", "经营问数", 6, "自然语言查询经营数据"),
            new RuleDef("student_report", "学情报告", 5, "生成学员阶段学情报告"),
            new RuleDef("renewal_plan", "续费方案", 4, "生成续费沟通方案"),
            new RuleDef("marketing_script", "营销文案", 3, "生成口播脚本与营销内容")
    );

    private final AiQuotaMapper quotaMapper;
    private final AiCreditRuleMapper ruleMapper;
    private final AiCreditLogMapper creditLogMapper;
    private final AiCreditRechargeMapper rechargeMapper;
    private final SysUserMapper userMapper;
    private final FeatureService featureService;
    private final TodoService todoService;

    // ---------------- 规则 ----------------

    public List<AiCreditRule> rules(Long orgId) {
        ensureRules(orgId);
        return ruleMapper.selectList(new LambdaQueryWrapper<AiCreditRule>()
                .eq(AiCreditRule::getOrgId, orgId)
                .orderByAsc(AiCreditRule::getId));
    }

    private void ensureRules(Long orgId) {
        Long count = ruleMapper.selectCount(new LambdaQueryWrapper<AiCreditRule>()
                .eq(AiCreditRule::getOrgId, orgId));
        if (count != null && count > 0) {
            return;
        }
        for (RuleDef def : DEFAULT_RULES) {
            AiCreditRule rule = new AiCreditRule();
            rule.setOrgId(orgId);
            rule.setAction(def.action());
            rule.setName(def.name());
            rule.setCredits(def.credits());
            rule.setDescription(def.description());
            rule.setEnabled(1);
            rule.setUpdatedAt(LocalDateTime.now());
            try {
                ruleMapper.insert(rule);
            } catch (Exception e) {
                // 并发初始化时唯一索引冲突，忽略即可
                log.debug("credit rule init skipped: {}", e.getMessage());
            }
        }
    }

    public int creditsFor(Long orgId, String action) {
        List<AiCreditRule> rules = rules(orgId);
        for (AiCreditRule rule : rules) {
            if (rule.getAction().equalsIgnoreCase(action)) {
                if (rule.getEnabled() != null && rule.getEnabled() == 0) {
                    return 0;
                }
                return rule.getCredits() == null ? 1 : Math.max(0, rule.getCredits());
            }
        }
        return 1;
    }

    public Map<String, Object> updateRule(Long orgId, String action, String name, Integer credits,
                                          Boolean enabled, String description) {
        AiCreditRule rule = ruleMapper.selectOne(new LambdaQueryWrapper<AiCreditRule>()
                .eq(AiCreditRule::getOrgId, orgId)
                .eq(AiCreditRule::getAction, action)
                .last("limit 1"));
        if (rule == null) {
            rule = new AiCreditRule();
            rule.setOrgId(orgId);
            rule.setAction(action);
            rule.setName(name == null ? action : name);
            rule.setCredits(credits == null ? 1 : credits);
            rule.setEnabled(1);
        }
        if (name != null && !name.isBlank()) {
            rule.setName(name);
        }
        if (credits != null) {
            if (credits < 0) {
                throw new BizException("扣分不能为负数");
            }
            rule.setCredits(credits);
        }
        if (enabled != null) {
            rule.setEnabled(enabled ? 1 : 0);
        }
        if (description != null) {
            rule.setDescription(description);
        }
        rule.setUpdatedAt(LocalDateTime.now());
        if (rule.getId() == null) {
            ruleMapper.insert(rule);
        } else {
            ruleMapper.updateById(rule);
        }
        return ruleView(rule);
    }

    private Map<String, Object> ruleView(AiCreditRule rule) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("action", rule.getAction());
        view.put("name", rule.getName());
        view.put("credits", rule.getCredits());
        view.put("description", rule.getDescription());
        view.put("enabled", rule.getEnabled() == null || rule.getEnabled() == 1);
        return view;
    }

    // ---------------- 额度 ----------------

    public AiQuota quota(Long orgId) {
        AiQuota quota = quotaMapper.selectOne(new LambdaQueryWrapper<AiQuota>()
                .eq(AiQuota::getOrgId, orgId).last("limit 1"));
        FeatureService.Plan plan = featureService.planOf(orgId);
        if (quota == null) {
            quota = new AiQuota();
            quota.setOrgId(orgId);
            quota.setTotal(plan.monthlyCredits());
            quota.setUsed(0);
            quota.setBonus(0);
            quota.setAlertStage(0);
            quota.setResetDate(LocalDate.now().plusDays(30));
            quota.setUpdatedAt(LocalDateTime.now());
            quotaMapper.insert(quota);
        } else {
            alignPlanTotal(quota, plan);
        }
        return quota;
    }

    /**
     * 套餐月额度是唯一口径：存量额度与当前套餐配置不一致时按套餐纠正，
     * 避免左侧栏、积分页与套餐卡片出现两个不同的月额度
     */
    private void alignPlanTotal(AiQuota quota, FeatureService.Plan plan) {
        int planTotal = plan.monthlyCredits();
        int current = quota.getTotal() == null ? 0 : quota.getTotal();
        if (current == planTotal) {
            return;
        }
        quota.setTotal(planTotal);
        quota.setUpdatedAt(LocalDateTime.now());
        quotaMapper.updateById(quota);
        log.info("ai quota total aligned with package: orgId={}, {} -> {}", quota.getOrgId(), current, planTotal);
    }

    /** 余额口径：套餐月额度 total + 充值赠送 bonus - 已用 used，两个接口共用这一个计算 */
    public int balance(AiQuota quota) {
        return Math.max(0, capacity(quota) - usedOf(quota));
    }

    /** 容量口径：套餐月额度 + 充值赠送 */
    public int capacity(AiQuota quota) {
        int total = quota.getTotal() == null ? 0 : quota.getTotal();
        int bonus = quota.getBonus() == null ? 0 : quota.getBonus();
        return total + bonus;
    }

    private int usedOf(AiQuota quota) {
        return quota.getUsed() == null ? 0 : quota.getUsed();
    }

    public Map<String, Object> overview(Long orgId) {
        AiQuota quota = quota(orgId);
        FeatureService.Plan plan = featureService.planOf(orgId);
        int total = quota.getTotal() == null ? 0 : quota.getTotal();
        int bonus = quota.getBonus() == null ? 0 : quota.getBonus();
        int used = usedOf(quota);
        int capacity = capacity(quota);
        int remaining = balance(quota);
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("orgId", orgId);
        view.put("packageCode", plan.code());
        view.put("packageName", plan.label());
        view.put("monthlyCredits", plan.monthlyCredits());
        view.put("total", total);
        view.put("bonus", bonus);
        view.put("used", used);
        view.put("capacity", capacity);
        view.put("remaining", remaining);
        view.put("usedPercent", capacity <= 0 ? 0 : Math.min(100, Math.round(used * 100f / capacity)));
        view.put("resetDate", quota.getResetDate());
        view.put("alertStage", quota.getAlertStage() == null ? 0 : quota.getAlertStage());
        view.put("alertLevel", alertLevel(remaining, capacity));
        view.put("rules", rules(orgId).stream().map(this::ruleView).toList());
        view.put("logs", logs(orgId, 20).stream().map(this::logView).toList());
        view.put("recharges", recharges(orgId, 10).stream().map(this::rechargeView).toList());
        return view;
    }

    private String alertLevel(int remaining, int capacity) {
        if (remaining <= 0) {
            return "EMPTY";
        }
        if (capacity <= 0) {
            return "EMPTY";
        }
        double ratio = remaining * 1.0 / capacity;
        if (ratio <= 0.1) {
            return "CRITICAL";
        }
        if (ratio <= 0.2) {
            return "WARN";
        }
        return "NORMAL";
    }

    // ---------------- 扣分 ----------------

    @Transactional
    public void consume(Long orgId, Long userId, String action, String model, int promptTokens,
                        int completionTokens, boolean success, String bizType, Long bizId) {
        AiQuota quota = quota(orgId);
        boolean billable = success || promptTokens + completionTokens > 0;
        int credits = billable && !"template".equalsIgnoreCase(model == null ? "" : model)
                ? creditsFor(orgId, action) : 0;
        quota.setUsed((quota.getUsed() == null ? 0 : quota.getUsed()) + credits);
        quota.setUpdatedAt(LocalDateTime.now());
        quotaMapper.updateById(quota);

        AiCreditLog row = new AiCreditLog();
        row.setOrgId(orgId);
        row.setUserId(userId);
        row.setAction(action);
        row.setModel(model);
        row.setPromptTokens(promptTokens);
        row.setCompletionTokens(completionTokens);
        row.setCredits(credits);
        row.setBalanceAfter(balance(quota));
        row.setBizType(bizType);
        row.setBizId(bizId);
        row.setNote(success ? "AI 调用成功" : "AI 调用失败或模板兜底");
        row.setCreatedAt(LocalDateTime.now());
        creditLogMapper.insert(row);

        checkAlert(orgId, quota);
    }

    private void checkAlert(Long orgId, AiQuota quota) {
        try {
            int capacity = capacity(quota);
            int remaining = balance(quota);
            int stage = capacity <= 0 || remaining <= 0 ? 2
                    : remaining * 1.0 / capacity <= 0.1 ? 2
                    : remaining * 1.0 / capacity <= 0.2 ? 1 : 0;
            int current = quota.getAlertStage() == null ? 0 : quota.getAlertStage();
            if (stage <= current) {
                return;
            }
            quota.setAlertStage(stage);
            quotaMapper.updateById(quota);

            SysUser boss = userMapper.selectOne(new LambdaQueryWrapper<SysUser>()
                    .eq(SysUser::getOrgId, orgId)
                    .eq(SysUser::getRole, "BOSS")
                    .eq(SysUser::getStatus, "ACTIVE")
                    .orderByAsc(SysUser::getId)
                    .last("limit 1"));
            String title = remaining <= 0 ? "AI 积分已用完" : "AI 积分余额不足";
            String content = remaining <= 0
                    ? "本月 AI 积分已用完，AI 接待、质检、备课、测评等 AI 功能已暂停，教务功能不受影响。请到「积分与套餐」充值或升级套餐。"
                    : "AI 积分剩余 " + remaining + "（" + Math.round(remaining * 100.0 / Math.max(1, capacity))
                    + "%），即将用完。建议提前充值，避免 AI 接待与质检中断。";
            content = content + "请到「商业化-积分」页充值或调整套餐。";
            todoService.createIfAbsent(orgId, null, "AI_CREDIT_ALERT", title, content,
                    "AI_QUOTA", quota.getId(), boss == null ? null : boss.getId(),
                    LocalDateTime.now().plusDays(1));
        } catch (Exception e) {
            log.warn("ai credit alert failed: {}", e.getMessage());
        }
    }

    // ---------------- 充值 / 赠送 ----------------

    @Transactional
    public Map<String, Object> recharge(Long orgId, String type, Integer credits, BigDecimal amount,
                                        String note, Long operatorId) {
        if (credits == null || credits <= 0) {
            throw new BizException("充值或赠送积分必须大于 0");
        }
        String normalized = type == null ? "RECHARGE" : type.trim().toUpperCase();
        if (!List.of("RECHARGE", "GIFT", "ADJUST").contains(normalized)) {
            throw new BizException("充值类型不合法");
        }
        AiQuota quota = quota(orgId);
        quota.setBonus((quota.getBonus() == null ? 0 : quota.getBonus()) + credits);
        quota.setAlertStage(0);
        quota.setUpdatedAt(LocalDateTime.now());
        quotaMapper.updateById(quota);

        AiCreditRecharge row = new AiCreditRecharge();
        row.setOrgId(orgId);
        row.setType(normalized);
        row.setCredits(credits);
        row.setAmount(amount == null ? BigDecimal.ZERO : amount);
        row.setNote(note);
        row.setBalanceAfter(balance(quota));
        row.setOperatorId(operatorId);
        row.setCreatedAt(LocalDateTime.now());
        rechargeMapper.insert(row);

        // 充值/赠送到账，之前挂着的积分预警待办自动关闭，避免老板继续看到已经解决的提醒
        int closed = todoService.closePending(orgId, "AI_CREDIT_ALERT", operatorId);
        if (closed > 0) {
            log.info("ai credit alert todo closed count={}, orgId={}", closed, orgId);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", row.getId());
        result.put("balance", balance(quota));
        result.put("bonus", quota.getBonus());
        result.put("remaining", balance(quota));
        return result;
    }

    public List<AiCreditLog> logs(Long orgId, int limit) {
        int size = Math.max(1, Math.min(limit, 200));
        return creditLogMapper.selectList(new LambdaQueryWrapper<AiCreditLog>()
                .eq(AiCreditLog::getOrgId, orgId)
                .orderByDesc(AiCreditLog::getId)
                .last("limit " + size));
    }

    public List<AiCreditRecharge> recharges(Long orgId, int limit) {
        int size = Math.max(1, Math.min(limit, 100));
        return rechargeMapper.selectList(new LambdaQueryWrapper<AiCreditRecharge>()
                .eq(AiCreditRecharge::getOrgId, orgId)
                .orderByDesc(AiCreditRecharge::getId)
                .last("limit " + size));
    }

    private Map<String, Object> logView(AiCreditLog row) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", row.getId());
        view.put("action", row.getAction());
        view.put("model", row.getModel());
        view.put("tokens", (row.getPromptTokens() == null ? 0 : row.getPromptTokens())
                + (row.getCompletionTokens() == null ? 0 : row.getCompletionTokens()));
        view.put("credits", row.getCredits());
        view.put("balanceAfter", row.getBalanceAfter());
        view.put("bizType", row.getBizType());
        view.put("bizId", row.getBizId());
        view.put("note", row.getNote());
        view.put("createdAt", row.getCreatedAt());
        return view;
    }

    private Map<String, Object> rechargeView(AiCreditRecharge row) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", row.getId());
        view.put("type", row.getType());
        view.put("credits", row.getCredits());
        view.put("amount", row.getAmount());
        view.put("note", row.getNote());
        view.put("balanceAfter", row.getBalanceAfter());
        view.put("createdAt", row.getCreatedAt());
        return view;
    }

    // ---------------- 月度重置 ----------------

    /** 更换套餐后同步新的月额度，充值赠送余额保留 */
    public void applyPlanQuota(Long orgId) {
        AiQuota quota = quota(orgId);
        quota.setTotal(featureService.monthlyCredits(orgId));
        quota.setAlertStage(0);
        quota.setUpdatedAt(LocalDateTime.now());
        quotaMapper.updateById(quota);
    }

    public AiQuota reset(AiQuota quota) {
        quota.setUsed(0);
        quota.setTotal(featureService.monthlyCredits(quota.getOrgId()));
        quota.setAlertStage(0);
        quota.setResetDate(LocalDate.now().plusDays(30));
        quota.setUpdatedAt(LocalDateTime.now());
        quotaMapper.updateById(quota);
        return quota;
    }
}
