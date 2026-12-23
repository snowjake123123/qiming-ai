package com.qiming.ai.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.LoginUser;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.config.OperationLogInterceptor;
import com.qiming.ai.entity.AiCreditLog;
import com.qiming.ai.entity.AiCreditRecharge;
import com.qiming.ai.entity.AiQuota;
import com.qiming.ai.entity.EduAssessmentTask;
import com.qiming.ai.entity.LeadSourceConfig;
import com.qiming.ai.entity.Org;
import com.qiming.ai.entity.Renewal;
import com.qiming.ai.entity.SysScript;
import com.qiming.ai.entity.WecomQualityCheck;
import com.qiming.ai.mapper.EduAssessmentTaskMapper;
import com.qiming.ai.mapper.LeadSourceConfigMapper;
import com.qiming.ai.mapper.RenewalMapper;
import com.qiming.ai.mapper.SysScriptMapper;
import com.qiming.ai.mapper.WecomQualityCheckMapper;
import com.qiming.ai.service.CreditService;
import com.qiming.ai.service.FeatureService;
import com.qiming.ai.service.OrgTargetService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 商业化：AI 积分、扣分规则、充值赠送、套餐与功能开关
 *
 * <p>查看：校长看本企业，平台管理员按目标 orgId 查看；
 * 调整：仅平台管理员，且必须显式携带目标 orgId，服务层校验企业存在并把读写限定在该企业。</p>
 */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class CreditController {

    private final CreditService creditService;
    private final FeatureService featureService;
    private final ScopeService scopeService;
    private final OrgTargetService orgTargetService;
    private final WecomQualityCheckMapper qualityCheckMapper;
    private final SysScriptMapper scriptMapper;
    private final EduAssessmentTaskMapper assessmentTaskMapper;
    private final RenewalMapper renewalMapper;
    private final LeadSourceConfigMapper leadSourceConfigMapper;

    @GetMapping("/credits/overview")
    public Result<Map<String, Object>> overview(@RequestParam(required = false) Long orgId) {
        requireManage();
        Long target = readableOrgId(orgId);
        return Result.ok(creditService.overview(target));
    }

    @GetMapping("/credits/logs")
    public Result<List<Map<String, Object>>> logs(@RequestParam(defaultValue = "50") int limit,
                                                  @RequestParam(required = false) Long orgId) {
        requireManage();
        List<AiCreditLog> rows = creditService.logs(readableOrgId(orgId), limit);
        return Result.ok(rows.stream().map(row -> {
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
        }).toList());
    }

    @GetMapping("/credits/recharges")
    public Result<List<AiCreditRecharge>> recharges(@RequestParam(defaultValue = "30") int limit,
                                                    @RequestParam(required = false) Long orgId) {
        requireManage();
        return Result.ok(creditService.recharges(readableOrgId(orgId), limit));
    }

    public record RuleRequest(String name, Integer credits, Boolean enabled, String description, Long orgId,
                              String billingMode, Boolean highCost, List<String> authorizedRoles) {
    }

    @PutMapping("/credits/rules/{action}")
    public Result<Map<String, Object>> updateRule(@PathVariable String action,
                                                  @RequestBody RuleRequest request,
                                                  HttpServletRequest http) {
        Org org = orgTargetService.resolveWritable(request == null ? null : request.orgId());
        http.setAttribute(OperationLogInterceptor.AUDIT_ORG_ATTR, org.getId());
        Map<String, Object> before = ruleSnapshot(org.getId(), action);
        Map<String, Object> result = creditService.updateRule(org.getId(), action, request.name(),
                request.credits(), request.enabled(), request.description(), request.billingMode(),
                request.highCost(), request.authorizedRoles());
        http.setAttribute(OperationLogInterceptor.AUDIT_DETAIL_ATTR,
                "目标企业：" + orgLabel(org) + "；功能计费规则「" + action + "」"
                        + snapshotText(before) + " → " + ruleText(result)
                        + "；操作人：" + operatorLabel());
        return Result.ok(result);
    }

    public record RechargeRequest(String type, Integer credits, BigDecimal amount, String note, Long orgId) {
    }

    @PostMapping("/credits/recharge")
    public Result<Map<String, Object>> recharge(@RequestBody RechargeRequest request, HttpServletRequest http) {
        Org org = orgTargetService.resolveWritable(request == null ? null : request.orgId());
        http.setAttribute(OperationLogInterceptor.AUDIT_ORG_ATTR, org.getId());
        AiQuota before = creditService.quota(org.getId());
        int bonusBefore = before.getBonus() == null ? 0 : before.getBonus();
        int balanceBefore = creditService.balance(before);
        Map<String, Object> result = creditService.recharge(org.getId(), request.type(), request.credits(),
                request.amount(), request.note(), UserContext.userId());
        http.setAttribute(OperationLogInterceptor.AUDIT_DETAIL_ATTR,
                "目标企业：" + orgLabel(org) + "；" + rechargeTypeLabel(request.type()) + " "
                        + (request.credits() == null ? 0 : request.credits()) + " 分，赠送余额 "
                        + bonusBefore + " → " + result.get("bonus") + "，可用余额 "
                        + balanceBefore + " → " + result.get("balance")
                        + "；操作人：" + operatorLabel());
        return Result.ok(result);
    }

    @GetMapping("/packages")
    public Result<Map<String, Object>> packages(@RequestParam(required = false) Long orgId) {
        requireManage();
        Long target = readableOrgId(orgId);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", featureService.catalog());
        result.put("current", creditService.overview(target));
        return Result.ok(result);
    }

    public record ActivateRequest(String code, Long orgId) {
    }

    @PostMapping("/packages/activate")
    public Result<Map<String, Object>> activate(@RequestBody ActivateRequest request, HttpServletRequest http) {
        Org org = orgTargetService.resolveWritable(request == null ? null : request.orgId());
        http.setAttribute(OperationLogInterceptor.AUDIT_ORG_ATTR, org.getId());
        FeatureService.Plan beforePlan = featureService.planOf(org.getId());
        AiQuota beforeQuota = creditService.quota(org.getId());
        int beforeTotal = beforeQuota.getTotal() == null ? 0 : beforeQuota.getTotal();
        Map<String, Object> result = featureService.activate(org.getId(), request.code());
        // 升级 / 更换套餐时同步新的月额度，充值余额保持不变
        creditService.applyPlanQuota(org.getId());
        result.put("overview", creditService.overview(org.getId()));
        Map<String, Object> impactView = impact(org.getId(), result.get("disabledFeatures"));
        result.put("impact", impactView);
        result.put("message", impactView.get("message"));
        http.setAttribute(OperationLogInterceptor.AUDIT_DETAIL_ATTR,
                "目标企业：" + orgLabel(org) + "；套餐 " + beforePlan.label() + "(" + beforePlan.code()
                        + ") → " + result.get("packageName") + "(" + result.get("packageCode")
                        + ")，月额度 " + beforeTotal + " → " + result.get("monthlyCredits")
                        + "；操作人：" + operatorLabel());
        return Result.ok(result);
    }

    /**
     * 降级影响提示：被关闭功能的存量数据量，数据照常保留，恢复套餐即可继续使用
     */
    private Map<String, Object> impact(Long orgId, Object disabledFeatures) {
        List<Map<String, Object>> items = new ArrayList<>();
        if (disabledFeatures instanceof List<?> list) {
            for (Object node : list) {
                if (!(node instanceof Map<?, ?> raw)) {
                    continue;
                }
                String code = String.valueOf(raw.get("code"));
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("code", code);
                item.put("name", String.valueOf(raw.get("name")));
                item.put("dataLabel", dataLabel(code));
                item.put("dataCount", countData(orgId, code));
                items.add(item);
            }
        }
        Map<String, Object> impact = new LinkedHashMap<>();
        impact.put("disabledFeatures", items);
        impact.put("dataRetained", true);
        impact.put("message", "历史数据保留，恢复套餐即可继续使用");
        return impact;
    }

    private String dataLabel(String code) {
        return switch (code) {
            case "ai_quality" -> "质检记录数";
            case "script_library" -> "话术数";
            case "post_assessment" -> "测评任务数";
            case "renewal_support" -> "续费工单数";
            case "multi_intake" -> "线索接入规则数";
            default -> "存量数据数";
        };
    }

    /** 计数失败不影响切换套餐 */
    private long countData(Long orgId, String code) {
        try {
            return switch (code) {
                case "ai_quality" -> qualityCheckMapper.selectCount(new LambdaQueryWrapper<WecomQualityCheck>()
                        .eq(WecomQualityCheck::getOrgId, orgId));
                case "script_library" -> scriptMapper.selectCount(new LambdaQueryWrapper<SysScript>()
                        .eq(SysScript::getOrgId, orgId));
                case "post_assessment" -> assessmentTaskMapper.selectCount(new LambdaQueryWrapper<EduAssessmentTask>()
                        .eq(EduAssessmentTask::getOrgId, orgId));
                case "renewal_support" -> renewalMapper.selectCount(new LambdaQueryWrapper<Renewal>()
                        .eq(Renewal::getOrgId, orgId));
                case "multi_intake" -> leadSourceConfigMapper.selectCount(new LambdaQueryWrapper<LeadSourceConfig>()
                        .eq(LeadSourceConfig::getOrgId, orgId));
                default -> 0L;
            };
        } catch (Exception e) {
            return 0L;
        }
    }

    @GetMapping("/features")
    public Result<Map<String, Object>> features(@RequestParam(required = false) Long orgId) {
        Long target = readableOrgId(orgId);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("flags", featureService.flags(target));
        result.put("catalog", FeatureService.FEATURES.entrySet().stream().map(entry -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("code", entry.getKey());
            item.put("name", entry.getValue());
            return item;
        }).toList());
        result.put("packageCode", featureService.planOf(target).code());
        result.put("packageName", featureService.planOf(target).label());
        return Result.ok(result);
    }

    public record FlagRequest(Boolean enabled, Long orgId) {
    }

    @PutMapping("/features/{code}")
    public Result<Map<String, Object>> setFlag(@PathVariable String code, @RequestBody FlagRequest request,
                                               HttpServletRequest http) {
        Org org = orgTargetService.resolveWritable(request == null ? null : request.orgId());
        http.setAttribute(OperationLogInterceptor.AUDIT_ORG_ATTR, org.getId());
        boolean before = Boolean.TRUE.equals(featureService.flags(org.getId()).get(code));
        boolean enabled = request.enabled() == null || request.enabled();
        featureService.setFlag(org.getId(), code, enabled);
        http.setAttribute(OperationLogInterceptor.AUDIT_DETAIL_ATTR,
                "目标企业：" + orgLabel(org) + "；功能「"
                        + FeatureService.FEATURES.getOrDefault(code, code) + "」"
                        + enabledText(before) + " → " + enabledText(enabled)
                        + "；操作人：" + operatorLabel());
        return features(org.getId());
    }

    private Long readableOrgId(Long requestedOrgId) {
        return orgTargetService.resolveReadable(requestedOrgId).getId();
    }

    private Map<String, Object> ruleSnapshot(Long orgId, String action) {
        return creditService.rules(orgId).stream()
                .filter(rule -> rule.getAction() != null && rule.getAction().equalsIgnoreCase(action))
                .findFirst()
                .map(rule -> {
                    Map<String, Object> view = new LinkedHashMap<>();
                    view.put("credits", rule.getCredits());
                    view.put("enabled", rule.getEnabled() == null || rule.getEnabled() == 1);
                    view.put("billingMode", CreditService.normalizeMode(rule.getBillingMode()));
                    return view;
                })
                .orElse(null);
    }

    private String snapshotText(Map<String, Object> before) {
        if (before == null) {
            return "新建规则";
        }
        return "单价 " + before.get("credits") + " 积分/" + CreditService.billingUnitName(String.valueOf(before.get("billingMode")))
                + "、" + enabledText(Boolean.TRUE.equals(before.get("enabled")));
    }

    private String ruleText(Map<String, Object> rule) {
        return "单价 " + rule.get("credits") + " 积分/" + rule.get("unitName")
                + "、" + enabledText(Boolean.TRUE.equals(rule.get("enabled")));
    }

    private String orgLabel(Org org) {
        return org.getName() + "（#" + org.getId() + "）";
    }

    private String operatorLabel() {
        LoginUser user = UserContext.get();
        String name = user.name() == null || user.name().isBlank() ? "未知账号" : user.name();
        return name + "（#" + user.id() + "）";
    }

    private String rechargeTypeLabel(String type) {
        String normalized = type == null ? "RECHARGE" : type.trim().toUpperCase();
        return switch (normalized) {
            case "GIFT" -> "赠送";
            case "ADJUST" -> "调整";
            default -> "充值";
        };
    }

    private String enabledText(boolean enabled) {
        return enabled ? "启用" : "关闭";
    }

    private void requireManage() {
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin() && !scopeService.hasMenu("/pc/credits")) {
            throw new BizException(403, "当前角色未开通 AI 积分与套餐菜单权限，请联系校长在「系统设置 · 角色与权限」中开启");
        }
    }
}
