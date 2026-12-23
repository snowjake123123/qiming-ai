package com.qiming.ai.controller;

import com.qiming.ai.common.BizException;
import com.qiming.ai.common.LoginUser;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.config.OperationLogInterceptor;
import com.qiming.ai.entity.Org;
import com.qiming.ai.service.OrgTargetService;
import com.qiming.ai.service.QuotaControlService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * AI 额度与成本管控：四级额度规则、临时提额、功能开关与岗位授权、流水导出、异常预警。
 * 校长管理本机构；平台管理员按所选企业（显式传 orgId）管理。
 */
@RestController
@RequestMapping("/api/quota")
@RequiredArgsConstructor
public class QuotaControlController {

    private final QuotaControlService quotaControlService;
    private final OrgTargetService orgTargetService;

    @GetMapping("/overview")
    public Result<Map<String, Object>> overview(@RequestParam(required = false) Long orgId) {
        Org org = targetOrg(orgId, false);
        return Result.ok(quotaControlService.overview(org.getId()));
    }

    @GetMapping("/alerts")
    public Result<List<Object>> alerts(@RequestParam(required = false) Long orgId) {
        Org org = targetOrg(orgId, false);
        Map<String, Object> overview = quotaControlService.overview(org.getId());
        Object alerts = overview.get("alerts");
        @SuppressWarnings("unchecked")
        List<Object> list = alerts instanceof List<?> value ? (List<Object>) value : List.of();
        return Result.ok(list);
    }

    public record QuotaRuleRequest(String scopeType, String scopeKey, String period, Integer limitCredits,
                                   Boolean enabled, String note) {
    }

    @PutMapping("/rules")
    public Result<Map<String, Object>> saveRule(@RequestBody QuotaRuleRequest request,
                                                @RequestParam(required = false) Long orgId,
                                                HttpServletRequest http) {
        Org org = targetOrg(orgId, true);
        auditOrg(http, org);
        Map<String, Object> result = quotaControlService.upsertQuotaRule(org.getId(),
                request == null ? null : request.scopeType(),
                request == null ? null : request.scopeKey(),
                request == null ? null : request.period(),
                request == null ? null : request.limitCredits(),
                request == null ? null : request.enabled(),
                request == null ? null : request.note(),
                UserContext.userId());
        http.setAttribute(OperationLogInterceptor.AUDIT_DETAIL_ATTR,
                "目标企业：" + org.getName() + "（#" + org.getId() + "）；保存额度规则："
                        + result.get("scopeTypeLabel") + " · " + result.get("targetName")
                        + " · " + result.get("periodLabel") + " " + result.get("limitCredits") + " 分"
                        + "；操作人：" + operatorLabel());
        return Result.ok(result);
    }

    @DeleteMapping("/rules/{id}")
    public Result<Map<String, Object>> deleteRule(@PathVariable Long id,
                                                  @RequestParam(required = false) Long orgId,
                                                  HttpServletRequest http) {
        Org org = targetOrg(orgId, true);
        auditOrg(http, org);
        quotaControlService.deleteQuotaRule(org.getId(), id);
        http.setAttribute(OperationLogInterceptor.AUDIT_DETAIL_ATTR,
                "目标企业：" + org.getName() + "（#" + org.getId() + "）；删除额度规则 #" + id
                        + "；操作人：" + operatorLabel());
        return Result.ok(Map.of("deleted", true));
    }

    public record GrantRequest(String scopeType, String scopeKey, Integer credits, String reason,
                               LocalDateTime expiresAt) {
    }

    @PostMapping("/grants")
    public Result<Map<String, Object>> createGrant(@RequestBody GrantRequest request,
                                                   @RequestParam(required = false) Long orgId,
                                                   HttpServletRequest http) {
        Org org = targetOrg(orgId, true);
        auditOrg(http, org);
        Map<String, Object> result = quotaControlService.createGrant(org.getId(),
                request == null ? null : request.scopeType(),
                request == null ? null : request.scopeKey(),
                request == null ? null : request.credits(),
                request == null ? null : request.reason(),
                request == null ? null : request.expiresAt(),
                UserContext.userId());
        http.setAttribute(OperationLogInterceptor.AUDIT_DETAIL_ATTR,
                "目标企业：" + org.getName() + "（#" + org.getId() + "）；临时提额："
                        + result.get("scopeTypeLabel") + " · " + result.get("targetName")
                        + " +" + result.get("credits") + " 分，有效期至 " + result.get("expiresAt")
                        + "，原因：" + result.get("reason") + "；操作人：" + operatorLabel());
        return Result.ok(result);
    }

    @DeleteMapping("/grants/{id}")
    public Result<Map<String, Object>> revokeGrant(@PathVariable Long id,
                                                   @RequestParam(required = false) Long orgId,
                                                   HttpServletRequest http) {
        Org org = targetOrg(orgId, true);
        auditOrg(http, org);
        quotaControlService.revokeGrant(org.getId(), id);
        http.setAttribute(OperationLogInterceptor.AUDIT_DETAIL_ATTR,
                "目标企业：" + org.getName() + "（#" + org.getId() + "）；撤销临时提额 #" + id
                        + "；操作人：" + operatorLabel());
        return Result.ok(Map.of("revoked", true));
    }

    public record FeatureRequest(Boolean enabled, List<String> authorizedRoles) {
    }

    @PutMapping("/features/{action}")
    public Result<Map<String, Object>> updateFeature(@PathVariable String action,
                                                     @RequestBody FeatureRequest request,
                                                     @RequestParam(required = false) Long orgId,
                                                     HttpServletRequest http) {
        Org org = targetOrg(orgId, true);
        auditOrg(http, org);
        Map<String, Object> result = quotaControlService.updateFeatureRule(org.getId(), action,
                request == null ? null : request.enabled(),
                request == null ? null : request.authorizedRoles());
        http.setAttribute(OperationLogInterceptor.AUDIT_DETAIL_ATTR,
                "目标企业：" + org.getName() + "（#" + org.getId() + "）；功能授权「" + result.get("name")
                        + "」" + (Boolean.TRUE.equals(result.get("enabled")) ? "启用" : "关闭")
                        + "，授权角色：" + result.get("authorizedRoles") + "；操作人：" + operatorLabel());
        return Result.ok(result);
    }

    @GetMapping("/ledger")
    public Result<Map<String, Object>> ledger(@RequestParam(required = false) Long orgId,
                                              @RequestParam(required = false) String status,
                                              @RequestParam(required = false) String action,
                                              @RequestParam(required = false) String keyword,
                                              @RequestParam(defaultValue = "1") long page,
                                              @RequestParam(defaultValue = "20") long size) {
        Org org = targetOrg(orgId, false);
        return Result.ok(quotaControlService.ledger(org.getId(), status, action, keyword, page, size));
    }

    @GetMapping("/ledger/export")
    public ResponseEntity<byte[]> exportLedger(@RequestParam(required = false) Long orgId,
                                               @RequestParam(required = false) String status,
                                               @RequestParam(required = false) String action,
                                               @RequestParam(required = false) String keyword) {
        Org target = targetOrg(orgId, false);
        byte[] body = quotaControlService.exportLedger(target.getId(), status, action, keyword);
        String fileName = "ai-quota-ledger-" + LocalDate.now() + ".csv";
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"" + fileName + "\"")
                .contentType(MediaType.parseMediaType("text/csv;charset=UTF-8"))
                .body(body);
    }

    private Org targetOrg(Long requestedOrgId, boolean write) {
        LoginUser user = UserContext.get();
        boolean platform = "PLATFORM_ADMIN".equals(user.role());
        boolean boss = "BOSS".equals(user.role());
        if (!platform && !boss) {
            throw new BizException(403, "仅校长或平台管理员可管理 AI 额度与成本管控");
        }
        if (platform) {
            if (write && requestedOrgId == null) {
                throw new BizException(4001, "请先选择企业，再调整该企业的 AI 额度");
            }
            return orgTargetService.requireOrg(requestedOrgId == null ? user.orgId() : requestedOrgId);
        }
        if (requestedOrgId != null && !Objects.equals(requestedOrgId, user.orgId())) {
            throw new BizException(403, "无权管理其他企业的 AI 额度");
        }
        return orgTargetService.requireOrg(user.orgId());
    }

    private void auditOrg(HttpServletRequest http, Org org) {
        http.setAttribute(OperationLogInterceptor.AUDIT_ORG_ATTR, org.getId());
    }

    private String operatorLabel() {
        LoginUser user = UserContext.get();
        String name = user.name() == null || user.name().isBlank() ? "未知账号" : user.name();
        return name + "（#" + user.id() + "）";
    }
}
