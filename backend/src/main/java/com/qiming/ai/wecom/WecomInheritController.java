package com.qiming.ai.wecom;

import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 企业微信客户 / 客户群继承：离职继承、在职继承、结果同步（仅校长 / 平台管理员）
 */
@RestController
@RequestMapping("/api/wecom/inherit")
@RequiredArgsConstructor
public class WecomInheritController {

    private final WecomCustomerService service;
    private final ScopeService scopeService;
    private final WecomAccessCenterService accessCenterService;

    @PostMapping("/preview")
    public Result<Map<String, Object>> preview(@RequestBody Map<String, Object> body) {
        requireManager();
        Long orgId = UserContext.orgId();
        accessCenterService.assertCapabilityUsable(orgId, "CUSTOMER_CONTACT");
        return Result.ok(service.inheritPreview(orgId, body == null ? Map.of() : body));
    }

    @PostMapping("/batches")
    public Result<Map<String, Object>> create(@RequestBody Map<String, Object> body) {
        requireManager();
        Long orgId = UserContext.orgId();
        accessCenterService.assertCapabilityUsable(orgId, "CUSTOMER_CONTACT");
        Map<String, Object> result = service.createInheritBatch(orgId, UserContext.userId(),
                body == null ? Map.of() : body);
        int total = intValue(result.get("customerTotal")) + intValue(result.get("groupTotal"));
        accessCenterService.recordAudit(orgId, "INHERIT_CREATE",
                "发起客户继承：批次 #" + result.get("id") + "，客户 " + intValue(result.get("customerTotal"))
                        + " 位、客户群 " + intValue(result.get("groupTotal")) + " 个（"
                        + result.getOrDefault("handoverName", "") + " → " + result.getOrDefault("takeoverName", "") + "）",
                "客户继承");
        accessCenterService.recordExternalSync(orgId, "INHERIT", total, 0, "", UserContext.userId());
        accessCenterService.markCapabilitySynced(orgId, "CUSTOMER_CONTACT");
        return Result.ok(result);
    }

    @GetMapping("/batches")
    public Result<List<Map<String, Object>>> batches() {
        requireManager();
        return Result.ok(service.listInheritBatches(UserContext.orgId()));
    }

    @GetMapping("/batches/{id}")
    public Result<Map<String, Object>> detail(@PathVariable Long id) {
        requireManager();
        return Result.ok(service.inheritBatchDetail(UserContext.orgId(), id));
    }

    @PostMapping("/batches/{id}/sync")
    public Result<Map<String, Object>> sync(@PathVariable Long id) {
        requireManager();
        Long orgId = UserContext.orgId();
        accessCenterService.assertCapabilityUsable(orgId, "CUSTOMER_CONTACT");
        Map<String, Object> result = service.syncInheritBatch(orgId, id);
        int success = intValue(result.get("customerSuccess")) + intValue(result.get("groupSuccess"));
        int failed = intValue(result.get("customerFailed")) + intValue(result.get("groupFailed"));
        accessCenterService.recordAudit(orgId, "INHERIT_SYNC",
                "同步客户继承结果：批次 #" + id + "，成功 " + success + "、失败 " + failed,
                "客户继承结果同步");
        accessCenterService.recordExternalSync(orgId, "INHERIT", success, failed, "", UserContext.userId());
        accessCenterService.markCapabilitySynced(orgId, "CUSTOMER_CONTACT");
        return Result.ok(result);
    }

    private int intValue(Object value) {
        return value instanceof Number number ? number.intValue() : 0;
    }

    private void requireManager() {
        if (!scopeService.canManageWecom()) {
            throw new BizException(403, "仅校长、平台管理员可操作企业微信客户继承");
        }
    }
}
