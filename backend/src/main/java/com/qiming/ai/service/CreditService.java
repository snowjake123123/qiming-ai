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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * AI 积分与额度账户：功能计费规则、冻结 / 结算 / 退回、充值赠送、余额预警与月度重置
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CreditService {

    public static final String BILLING_PER_CALL = "PER_CALL";
    public static final String BILLING_PER_SECOND = "PER_SECOND";
    public static final String BILLING_PER_MINUTE = "PER_MINUTE";
    public static final String BILLING_PER_TOKEN = "PER_TOKEN";
    public static final List<String> BILLING_MODES =
            List.of(BILLING_PER_CALL, BILLING_PER_SECOND, BILLING_PER_MINUTE, BILLING_PER_TOKEN);

    public record RuleDef(String action, String name, int credits, String description,
                          String billingMode, boolean highCost, String authorizedRoles) {
        public RuleDef(String action, String name, int credits, String description) {
            this(action, name, credits, description, BILLING_PER_CALL, false, "");
        }
    }

    public static final List<RuleDef> DEFAULT_RULES = List.of(
            new RuleDef("wecom_auto_reply", "AI 接待一条", 5, "企微客服自动接待家长消息"),
            new RuleDef("wecom_suggest_reply", "AI 建议回复", 2, "在自有聊天界面为客服生成 2~3 条回复建议"),
            new RuleDef("wecom_image_understand", "企微图片理解", 3, "识别家长发来的图片或表情包内容"),
            new RuleDef("lead_insight", "线索画像分析", 3, "意向评分、判断与下一步建议"),
            new RuleDef("lesson_plan", "备课生成", 10, "生成教学目标、流程与分层任务"),
            new RuleDef("courseware_revision", "课件改版", 15, "基于基线课件生成改版内容"),
            new RuleDef("homework_review", "作业批改", 6, "识别作业照片并给出批改意见"),
            new RuleDef("quiz_generate", "动态出题", 5, "按教材与学生薄弱点生成测评题"),
            new RuleDef("quiz_voice", "语音评测", 2, "语音问答逐题识别与评分"),
            new RuleDef("quiz_comment", "测验点评", 2, "根据测验得分与错题生成点评建议"),
            new RuleDef("checkin_comment", "打卡点评", 2, "打卡朗读评分与老师点评"),
            new RuleDef("checkin_comment_image", "打卡图片点评", 4, "识别打卡照片或作品并生成家长点评"),
            new RuleDef("checkin_audio", "打卡语音点评", 3, "根据跟读语音转写自动评分并生成点评"),
            new RuleDef("wecom_analysis", "会话分析", 4, "企微会话诉求、异议与回复建议"),
            new RuleDef("wecom_memory", "客户记忆", 2, "从企微会话沉淀客户阶段、标签与下一步动作"),
            new RuleDef("quality_check", "会话质检", 4, "企微会话合规与服务质量检查"),
            new RuleDef("quality_reply", "质检推荐话术", 3, "结合质检问题与会话生成可直接发送的挽回话术"),
            new RuleDef("script_generate", "话术生成", 3, "按场景生成销售话术"),
            new RuleDef("sales_opening", "首响话术", 2, "按线索资料生成电话或微信第一条开场话术"),
            new RuleDef("lead_reply", "线索回复建议", 2, "结合近期沟通记录生成回复建议与沟通提醒"),
            new RuleDef("parent_reply", "家长回复建议", 2, "根据家长原话与学员情况生成可直接发送的回复"),
            new RuleDef("note_structure", "通话备注整理", 1, "把销售备注整理成异议、意向等级与下一步动作"),
            new RuleDef("minutes", "沟通纪要", 3, "把沟通记录整理成结构化纪要、待办与风险"),
            new RuleDef("assessment_review", "测评解读", 3, "根据六维测评得分生成解读与练习建议"),
            new RuleDef("feedback_draft", "课后反馈", 3, "生成家长可读的课后反馈"),
            new RuleDef("material_analyze", "教材识别", 8, "识别教材文字并结构化"),
            new RuleDef("material_ocr", "教材图片识别", 8, "OCR 识别教材、字帖照片并结构化分析"),
            new RuleDef("content_pack", "图文课生成", 8, "把教材转成家长可读的图文课"),
            new RuleDef("business_ask", "经营问数", 6, "自然语言查询经营数据"),
            new RuleDef("wecom_bot_chat", "企微 AI 助理", 2, "在企业微信内与启明小助对话（每次回答）"),
            new RuleDef("morning_brief", "校长早报", 4, "汇总今日经营、续费与点评数据生成手机早报"),
            new RuleDef("announcement", "通知公告生成", 2, "生成正式公告、群短版与朋友圈文案"),
            new RuleDef("student_report", "学情报告", 5, "生成学员阶段学情报告"),
            new RuleDef("renewal_plan", "续费方案", 4, "生成续费沟通方案"),
            new RuleDef("parent_profile", "家长画像", 4, "根据跟进记录生成家长六维画像与推课建议"),
            new RuleDef("marketing_script", "营销文案", 3, "生成口播脚本与营销内容"),
            new RuleDef("outreach_content", "主动触达文案", 1, "按客户分层与顾虑生成企微/短信触达文案"),
            // 高消耗功能：按秒 / 按分钟计费，默认按岗位授权而非全角色开放
            new RuleDef("clone_video", "克隆人视频·口型同步", 100,
                    "OmniHuman 口型同步按成片秒数计费，默认 100 积分/秒（成本参考 1 元/秒）；默认仅校长、招生顾问与平台管理员可用",
                    BILLING_PER_SECOND, true, "BOSS,SALES,PLATFORM_ADMIN"),
            new RuleDef("clone_video_local", "克隆人视频·极速模板", 10,
                    "本地极速模板按成片秒数计费，默认 10 积分/秒，作为口型同步的低价替代",
                    BILLING_PER_SECOND, false, "BOSS,SALES,PLATFORM_ADMIN"),
            new RuleDef("asr_transcribe", "录音识别", 10,
                    "按录音分钟数计费，默认 10 积分/分钟；默认仅校长、老师、家长与平台管理员可用",
                    BILLING_PER_MINUTE, true, "BOSS,TEACHER,PARENT,PLATFORM_ADMIN")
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

    /**
     * 按默认规则补齐缺失动作：存量机构原本已有 18 条规则，新增的克隆人视频 / 录音识别等也要自动补上
     */
    private void ensureRules(Long orgId) {
        List<AiCreditRule> existing = ruleMapper.selectList(new LambdaQueryWrapper<AiCreditRule>()
                .eq(AiCreditRule::getOrgId, orgId));
        Set<String> present = new LinkedHashSet<>();
        for (AiCreditRule rule : existing) {
            if (rule.getAction() != null) {
                present.add(rule.getAction().toLowerCase(Locale.ROOT));
            }
        }
        for (RuleDef def : DEFAULT_RULES) {
            if (present.contains(def.action().toLowerCase(Locale.ROOT))) {
                continue;
            }
            AiCreditRule rule = new AiCreditRule();
            rule.setOrgId(orgId);
            rule.setAction(def.action());
            rule.setName(def.name());
            rule.setCredits(def.credits());
            rule.setDescription(def.description());
            rule.setEnabled(1);
            rule.setBillingMode(def.billingMode());
            rule.setHighCost(def.highCost() ? 1 : 0);
            rule.setAuthorizedRoles(def.authorizedRoles());
            rule.setUpdatedAt(LocalDateTime.now());
            try {
                ruleMapper.insert(rule);
            } catch (Exception e) {
                // 并发初始化时唯一索引冲突，忽略即可
                log.debug("credit rule init skipped: {}", e.getMessage());
            }
        }
    }

    public AiCreditRule ruleFor(Long orgId, String action) {
        ensureRules(orgId);
        String key = action == null ? "" : action.trim();
        List<AiCreditRule> rules = ruleMapper.selectList(new LambdaQueryWrapper<AiCreditRule>()
                .eq(AiCreditRule::getOrgId, orgId));
        for (AiCreditRule rule : rules) {
            if (rule.getAction() != null && rule.getAction().equalsIgnoreCase(key)) {
                return normalizeRule(rule);
            }
        }
        // 未登记的动作按 1 积分/次兜底，避免新场景直接不可用
        AiCreditRule virtual = new AiCreditRule();
        virtual.setOrgId(orgId);
        virtual.setAction(key);
        virtual.setName(key.isBlank() ? "AI 功能" : key);
        virtual.setCredits(1);
        virtual.setDescription("");
        virtual.setEnabled(1);
        virtual.setBillingMode(BILLING_PER_CALL);
        virtual.setHighCost(0);
        virtual.setAuthorizedRoles("");
        return virtual;
    }

    private AiCreditRule normalizeRule(AiCreditRule rule) {
        if (rule.getBillingMode() == null || rule.getBillingMode().isBlank()) {
            rule.setBillingMode(BILLING_PER_CALL);
        } else {
            rule.setBillingMode(rule.getBillingMode().trim().toUpperCase(Locale.ROOT));
        }
        // 克隆人视频（口型同步 / 极速模板）必须按成片秒数计费
        if (isCloneVideoAction(rule.getAction())) {
            rule.setBillingMode(BILLING_PER_SECOND);
        }
        if (rule.getHighCost() == null) {
            rule.setHighCost(0);
        }
        if (rule.getAuthorizedRoles() == null) {
            rule.setAuthorizedRoles("");
        }
        return rule;
    }

    public int creditsFor(Long orgId, String action) {
        AiCreditRule rule = ruleFor(orgId, action);
        if (rule.getEnabled() != null && rule.getEnabled() == 0) {
            return 0;
        }
        return rule.getCredits() == null ? 1 : Math.max(0, rule.getCredits());
    }

    public Map<String, Object> updateRule(Long orgId, String action, String name, Integer credits,
                                          Boolean enabled, String description, String billingMode,
                                          Boolean highCost, List<String> authorizedRoles) {
        if (action == null || action.isBlank()) {
            throw new BizException("缺少功能标识");
        }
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
            rule.setBillingMode(BILLING_PER_CALL);
            rule.setHighCost(0);
            rule.setAuthorizedRoles("");
        }
        if (name != null && !name.isBlank()) {
            rule.setName(name.length() > 20 ? name.substring(0, 20) : name);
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
            rule.setDescription(description.length() > 200 ? description.substring(0, 200) : description);
        }
        if (billingMode != null && !billingMode.isBlank()) {
            String mode = billingMode.trim().toUpperCase(Locale.ROOT);
            if (!BILLING_MODES.contains(mode)) {
                throw new BizException("计费方式只能是按次 / 按秒 / 按分钟 / 按 Token");
            }
            rule.setBillingMode(mode);
        }
        if (highCost != null) {
            rule.setHighCost(highCost ? 1 : 0);
        }
        if (authorizedRoles != null) {
            rule.setAuthorizedRoles(joinRoles(authorizedRoles));
        }
        if (isCloneVideoAction(action)) {
            rule.setBillingMode(BILLING_PER_SECOND);
        }
        rule.setUpdatedAt(LocalDateTime.now());
        if (rule.getId() == null) {
            ruleMapper.insert(rule);
        } else {
            ruleMapper.updateById(rule);
        }
        return ruleView(rule);
    }

    /**
     * 角色授权列表清洗：只保留大写角色标识，逗号分隔；空串表示全部角色
     */
    public static boolean isCloneVideoAction(String action) {
        return action != null && ("clone_video".equalsIgnoreCase(action.trim())
                || "clone_video_local".equalsIgnoreCase(action.trim()));
    }

    public static String joinRoles(List<String> roles) {
        if (roles == null) {
            return "";
        }
        Set<String> cleaned = new LinkedHashSet<>();
        for (String role : roles) {
            if (role == null) {
                continue;
            }
            String value = role.trim().toUpperCase(Locale.ROOT);
            if (value.matches("[A-Z][A-Z0-9_]{0,39}")) {
                cleaned.add(value);
            }
        }
        return String.join(",", cleaned);
    }

    public static List<String> splitRoles(String csv) {
        List<String> result = new ArrayList<>();
        if (csv == null || csv.isBlank()) {
            return result;
        }
        for (String part : csv.split(",")) {
            String value = part.trim().toUpperCase(Locale.ROOT);
            if (!value.isEmpty()) {
                result.add(value);
            }
        }
        return result;
    }

    public static String billingModeLabel(String mode) {
        return switch (normalizeMode(mode)) {
            case BILLING_PER_SECOND -> "按秒";
            case BILLING_PER_MINUTE -> "按分钟";
            case BILLING_PER_TOKEN -> "按千 Token";
            default -> "按次";
        };
    }

    public static String billingUnitName(String mode) {
        return switch (normalizeMode(mode)) {
            case BILLING_PER_SECOND -> "秒";
            case BILLING_PER_MINUTE -> "分钟";
            case BILLING_PER_TOKEN -> "千 Token";
            default -> "次";
        };
    }

    public static String normalizeMode(String mode) {
        if (mode == null || mode.isBlank()) {
            return BILLING_PER_CALL;
        }
        String value = mode.trim().toUpperCase(Locale.ROOT);
        return BILLING_MODES.contains(value) ? value : BILLING_PER_CALL;
    }

    private Map<String, Object> ruleView(AiCreditRule rule) {
        AiCreditRule normalized = normalizeRule(rule);
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("action", normalized.getAction());
        view.put("name", normalized.getName());
        view.put("credits", normalized.getCredits());
        view.put("description", normalized.getDescription());
        view.put("enabled", normalized.getEnabled() == null || normalized.getEnabled() == 1);
        view.put("billingMode", normalized.getBillingMode());
        view.put("billingModeLabel", billingModeLabel(normalized.getBillingMode()));
        view.put("unitName", billingUnitName(normalized.getBillingMode()));
        view.put("highCost", normalized.getHighCost() != null && normalized.getHighCost() == 1);
        List<String> roles = splitRoles(normalized.getAuthorizedRoles());
        view.put("authorizedRoles", roles);
        view.put("allRoles", roles.isEmpty());
        return view;
    }

    public List<Map<String, Object>> ruleViews(Long orgId) {
        return rules(orgId).stream().map(this::ruleView).toList();
    }

    // ---------------- 额度账户 ----------------

    public AiQuota quota(Long orgId) {
        AiQuota quota = quotaMapper.selectOne(new LambdaQueryWrapper<AiQuota>()
                .eq(AiQuota::getOrgId, orgId).last("limit 1"));
        FeatureService.Plan plan = featureService.planOf(orgId);
        if (quota == null) {
            quota = new AiQuota();
            quota.setOrgId(orgId);
            quota.setTotal(plan.monthlyCredits());
            quota.setUsed(0);
            quota.setFrozen(0);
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

    /** 余额口径：套餐月额度 total + 充值赠送 bonus - 已用 used - 冻结中 frozen */
    public int balance(AiQuota quota) {
        return Math.max(0, capacity(quota) - usedOf(quota) - frozenOf(quota));
    }

    /** 容量口径：套餐月额度 + 充值赠送 */
    public int capacity(AiQuota quota) {
        int total = quota.getTotal() == null ? 0 : quota.getTotal();
        int bonus = quota.getBonus() == null ? 0 : quota.getBonus();
        return total + bonus;
    }

    public int usedOf(AiQuota quota) {
        return quota.getUsed() == null ? 0 : quota.getUsed();
    }

    public int frozenOf(AiQuota quota) {
        return quota.getFrozen() == null ? 0 : quota.getFrozen();
    }

    public Map<String, Object> overview(Long orgId) {
        AiQuota quota = quota(orgId);
        FeatureService.Plan plan = featureService.planOf(orgId);
        int total = quota.getTotal() == null ? 0 : quota.getTotal();
        int bonus = quota.getBonus() == null ? 0 : quota.getBonus();
        int used = usedOf(quota);
        int frozen = frozenOf(quota);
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
        view.put("frozen", frozen);
        view.put("capacity", capacity);
        view.put("remaining", remaining);
        view.put("usedPercent", capacity <= 0 ? 0 : Math.min(100, Math.round((used + frozen) * 100f / capacity)));
        view.put("resetDate", quota.getResetDate());
        view.put("alertStage", quota.getAlertStage() == null ? 0 : quota.getAlertStage());
        view.put("alertLevel", alertLevel(remaining, capacity));
        view.put("rules", rules(orgId).stream().map(this::ruleView).toList());
        view.put("logs", logs(orgId, 20).stream().map(this::logView).toList());
        view.put("recharges", recharges(orgId, 10).stream().map(this::rechargeView).toList());
        return view;
    }

    /**
     * 额度告警级别：已占用（已用 + 冻结）达到 80% 预警，达到 100% 用尽
     */
    private String alertLevel(int remaining, int capacity) {
        if (remaining <= 0 || capacity <= 0) {
            return "EMPTY";
        }
        double ratio = remaining * 1.0 / capacity;
        if (ratio <= 0.2) {
            return "WARN";
        }
        return "NORMAL";
    }

    // ---------------- 冻结 / 结算 / 退回 ----------------

    /** 生成前冻结：失败或超时后通过 releaseFrozen 退回 */
    public synchronized AiQuota addFrozen(Long orgId, int credits) {
        AiQuota quota = quota(orgId);
        int delta = Math.max(0, credits);
        quota.setFrozen(frozenOf(quota) + delta);
        quota.setUpdatedAt(LocalDateTime.now());
        quotaMapper.updateById(quota);
        syncAlertStage(orgId, quota);
        return quota;
    }

    /** 失败 / 超时 / 取消：释放冻结积分，不计入已用 */
    public synchronized AiQuota releaseFrozen(Long orgId, int credits) {
        AiQuota quota = quota(orgId);
        int next = Math.max(0, frozenOf(quota) - Math.max(0, credits));
        quota.setFrozen(next);
        quota.setUpdatedAt(LocalDateTime.now());
        quotaMapper.updateById(quota);
        syncAlertStage(orgId, quota);
        return quota;
    }

    /** 成功后按实际用量结算：释放冻结并按最终积分计入已用 */
    public synchronized AiQuota settleFrozen(Long orgId, int frozenCredits, int actualCredits) {
        AiQuota quota = quota(orgId);
        int nextFrozen = Math.max(0, frozenOf(quota) - Math.max(0, frozenCredits));
        int nextUsed = usedOf(quota) + Math.max(0, actualCredits);
        quota.setFrozen(nextFrozen);
        quota.setUsed(nextUsed);
        quota.setUpdatedAt(LocalDateTime.now());
        quotaMapper.updateById(quota);
        syncAlertStage(orgId, quota);
        return quota;
    }

    /**
     * 兼容旧调用：直接按动作扣分（不走冻结）。新链路统一走 AiQuotaService 的冻结结算。
     */
    @Transactional
    public void consume(Long orgId, Long userId, String action, String model, int promptTokens,
                        int completionTokens, boolean success, String bizType, Long bizId) {
        AiQuota quota = quota(orgId);
        boolean billable = success || promptTokens + completionTokens > 0;
        int credits = billable && !"template".equalsIgnoreCase(model == null ? "" : model)
                ? creditsFor(orgId, action) : 0;
        quota.setUsed(usedOf(quota) + credits);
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

    /**
     * 占用比例变化后同步预警阶段：升档发预警；退回 / 结算回落时降档，避免一次临时冻结把后续预警永久顶掉
     */
    private void syncAlertStage(Long orgId, AiQuota quota) {
        try {
            int capacity = capacity(quota);
            int occupied = usedOf(quota) + frozenOf(quota);
            double ratio = capacity <= 0 ? 1.0 : occupied * 1.0 / capacity;
            int stage = ratio >= 1.0 ? 2 : ratio >= 0.8 ? 1 : 0;
            int current = quota.getAlertStage() == null ? 0 : quota.getAlertStage();
            if (stage < current) {
                quota.setAlertStage(stage);
                quota.setUpdatedAt(LocalDateTime.now());
                quotaMapper.updateById(quota);
                if (stage == 0) {
                    todoService.closePending(orgId, "AI_CREDIT_ALERT", null);
                }
            } else if (stage > current) {
                checkAlert(orgId, quota);
            }
        } catch (Exception e) {
            log.warn("ai quota alert stage sync failed: {}", e.getMessage());
        }
    }

    /**
     * 机构总额度预警：已用 + 冻结达到 80% 提醒一次，达到 100% 再提醒一次
     */
    public void checkAlert(Long orgId, AiQuota quota) {
        try {
            int capacity = capacity(quota);
            int occupied = usedOf(quota) + frozenOf(quota);
            double ratio = capacity <= 0 ? 1.0 : occupied * 1.0 / capacity;
            int stage = ratio >= 1.0 ? 2 : ratio >= 0.8 ? 1 : 0;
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
            int remaining = balance(quota);
            int percent = capacity <= 0 ? 100 : Math.min(100, (int) Math.round(occupied * 100.0 / capacity));
            String title = stage >= 2 ? "AI 额度已用完" : "AI 额度已使用 80%";
            String content = stage >= 2
                    ? "本月 AI 额度已用尽（已用/冻结 " + occupied + " / " + capacity
                    + "），AI 接待、质检、备课、测评等已暂停，教务功能不受影响。请到「积分与套餐」充值、升级套餐或给员工临时提额。"
                    : "AI 额度已使用 " + percent + "%（已用/冻结 " + occupied + " / " + capacity
                    + "，剩余 " + remaining + " 分）。为避免 AI 接待与质检中断，请提前充值或调整额度上限。";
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

    public Map<String, Object> logView(AiCreditLog row) {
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
