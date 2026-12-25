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

    @PostMapping("/preview")
    public Result<Map<String, Object>> preview(@RequestBody Map<String, Object> body) {
        requireManager();
        return Result.ok(service.inheritPreview(UserContext.orgId(), body == null ? Map.of() : body));
    }

    @PostMapping("/batches")
    public Result<Map<String, Object>> create(@RequestBody Map<String, Object> body) {
        requireManager();
        return Result.ok(service.createInheritBatch(UserContext.orgId(), UserContext.userId(),
                body == null ? Map.of() : body));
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
        return Result.ok(service.syncInheritBatch(UserContext.orgId(), id));
    }

    private void requireManager() {
        if (!scopeService.canManageWecom()) {
            throw new BizException(403, "仅校长、平台管理员可操作企业微信客户继承");
        }
    }
}
