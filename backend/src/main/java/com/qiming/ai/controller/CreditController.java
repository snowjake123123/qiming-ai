package com.qiming.ai.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.AiCreditLog;
import com.qiming.ai.entity.AiCreditRecharge;
import com.qiming.ai.entity.EduAssessmentTask;
import com.qiming.ai.entity.LeadSourceConfig;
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
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 商业化：AI 积分、扣分规则、充值赠送、套餐与功能开关
 */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class CreditController {

    private final CreditService creditService;
    private final FeatureService featureService;
    private final ScopeService scopeService;
    private final WecomQualityCheckMapper qualityCheckMapper;
    private final SysScriptMapper scriptMapper;
    private final EduAssessmentTaskMapper assessmentTaskMapper;
    private final RenewalMapper renewalMapper;
    private final LeadSourceConfigMapper leadSourceConfigMapper;

    @GetMapping("/credits/overview")
    public Result<Map<String, Object>> overview() {
        requireManage();
        return Result.ok(creditService.overview(UserContext.orgId()));
    }

    @GetMapping("/credits/logs")
    public Result<List<Map<String, Object>>> logs(@RequestParam(defaultValue = "50") int limit) {
        requireManage();
        List<AiCreditLog> rows = creditService.logs(UserContext.orgId(), limit);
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
    public Result<List<AiCreditRecharge>> recharges(@RequestParam(defaultValue = "30") int limit) {
        requireManage();
        return Result.ok(creditService.recharges(UserContext.orgId(), limit));
    }

    public record RuleRequest(String name, Integer credits, Boolean enabled, String description) {
    }

    @PutMapping("/credits/rules/{action}")
    public Result<Map<String, Object>> updateRule(@PathVariable String action,
                                                  @RequestBody RuleRequest request) {
        requireManage();
        return Result.ok(creditService.updateRule(UserContext.orgId(), action, request.name(),
                request.credits(), request.enabled(), request.description()));
    }

    public record RechargeRequest(String type, Integer credits, BigDecimal amount, String note) {
    }

    @PostMapping("/credits/recharge")
    public Result<Map<String, Object>> recharge(@RequestBody RechargeRequest request) {
        requireManage();
        return Result.ok(creditService.recharge(UserContext.orgId(), request.type(), request.credits(),
                request.amount(), request.note(), UserContext.userId()));
    }

    @GetMapping("/packages")
    public Result<Map<String, Object>> packages() {
        requireManage();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", featureService.catalog());
        result.put("current", creditService.overview(UserContext.orgId()));
        return Result.ok(result);
    }

    public record ActivateRequest(String code, Long orgId) {
    }

    @PostMapping("/packages/activate")
    public Result<Map<String, Object>> activate(@RequestBody ActivateRequest request) {
        requireManage();
        Long orgId = request.orgId() != null && scopeService.isPlatformAdmin()
                ? request.orgId() : UserContext.orgId();
        Map<String, Object> result = featureService.activate(orgId, request.code());
        // 升级 / 更换套餐时同步新的月额度，充值余额保持不变
        creditService.applyPlanQuota(orgId);
        result.put("overview", creditService.overview(orgId));
        Map<String, Object> impactView = impact(orgId, result.get("disabledFeatures"));
        result.put("impact", impactView);
        result.put("message", impactView.get("message"));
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
    public Result<Map<String, Object>> features() {
        Long orgId = UserContext.orgId();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("flags", featureService.flags(orgId));
        result.put("catalog", FeatureService.FEATURES.entrySet().stream().map(entry -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("code", entry.getKey());
            item.put("name", entry.getValue());
            return item;
        }).toList());
        result.put("packageCode", featureService.planOf(orgId).code());
        result.put("packageName", featureService.planOf(orgId).label());
        return Result.ok(result);
    }

    public record FlagRequest(Boolean enabled) {
    }

    @PutMapping("/features/{code}")
    public Result<Map<String, Object>> setFlag(@PathVariable String code, @RequestBody FlagRequest request) {
        requireManage();
        featureService.setFlag(UserContext.orgId(), code, request.enabled() == null || request.enabled());
        return features();
    }

    private void requireManage() {
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin()) {
            throw new BizException(403, "仅校长或平台管理员可管理积分与套餐");
        }
    }
}
