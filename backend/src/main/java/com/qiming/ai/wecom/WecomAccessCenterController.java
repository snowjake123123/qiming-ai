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
 * 企业微信接入中心（统一配置入口，仅校长 / 平台管理员可维护）
 */
@RestController
@RequestMapping("/api/wecom/access")
@RequiredArgsConstructor
public class WecomAccessCenterController {

    private final WecomAccessCenterService service;
    private final ScopeService scopeService;

    @GetMapping("/overview")
    public Result<Map<String, Object>> overview() {
        requireManager();
        return Result.ok(service.overview(UserContext.orgId()));
    }

    @PutMapping("/entity")
    public Result<Map<String, Object>> saveEntity(@RequestBody(required = false) Map<String, Object> body) {
        requireManager();
        return Result.ok(service.saveEntity(UserContext.orgId(), body == null ? Map.of() : body));
    }

    @PutMapping("/capabilities/{capability}")
    public Result<Map<String, Object>> saveCapability(@PathVariable String capability,
                                                     @RequestBody(required = false) Map<String, Object> body) {
        requireManager();
        return Result.ok(service.saveCapability(UserContext.orgId(), capability, body == null ? Map.of() : body));
    }

    @PostMapping("/capabilities/{capability}/preflight")
    public Result<Map<String, Object>> preflight(@PathVariable String capability,
                                                 @RequestBody(required = false) Map<String, Object> body) {
        requireManager();
        return Result.ok(service.preflightCapability(UserContext.orgId(), capability, body == null ? Map.of() : body));
    }

    @PostMapping("/capabilities/{capability}/test")
    public Result<Map<String, Object>> test(@PathVariable String capability) {
        requireManager();
        return Result.ok(service.testCapability(UserContext.orgId(), capability));
    }

    @PostMapping("/capabilities/{capability}/toggle")
    public Result<Map<String, Object>> toggle(@PathVariable String capability,
                                              @RequestBody(required = false) Map<String, Object> body) {
        requireManager();
        boolean enabled = body != null && (Boolean.TRUE.equals(body.get("enabled"))
                || "true".equalsIgnoreCase(String.valueOf(body.get("enabled")))
                || "1".equals(String.valueOf(body.get("enabled"))));
        return Result.ok(service.toggleCapability(UserContext.orgId(), capability, enabled));
    }

    @PostMapping("/sync/{type}")
    public Result<Map<String, Object>> sync(@PathVariable String type) {
        requireManager();
        return Result.ok(service.runSync(UserContext.orgId(), type));
    }

    @GetMapping("/sync-logs")
    public Result<List<Map<String, Object>>> syncLogs() {
        requireManager();
        return Result.ok(service.syncLogs(UserContext.orgId()));
    }

    @GetMapping("/audits")
    public Result<List<Map<String, Object>>> audits() {
        requireManager();
        return Result.ok(service.auditLogs(UserContext.orgId()));
    }

    @PutMapping("/callbacks/{capability}/url")
    public Result<Map<String, Object>> saveCallbackUrl(@PathVariable String capability,
                                                       @RequestBody(required = false) Map<String, Object> body) {
        requireManager();
        Map<String, Object> payload = body == null ? new java.util.LinkedHashMap<>() : new java.util.LinkedHashMap<>(body);
        payload.putIfAbsent("capability", capability);
        return Result.ok(service.saveCallbackUrl(UserContext.orgId(), payload));
    }

    @PostMapping("/callbacks/{capability}/generate-key")
    public Result<Map<String, Object>> generateCallbackKey(@PathVariable String capability) {
        requireManager();
        return Result.ok(service.generateCallbackKey(UserContext.orgId(), capability));
    }

    @PostMapping("/callbacks/{capability}/activate-key")
    public Result<Map<String, Object>> activateCallbackKey(@PathVariable String capability) {
        requireManager();
        return Result.ok(service.activateCallbackKey(UserContext.orgId(), capability));
    }

    @PostMapping("/callbacks/{capability}/test")
    public Result<Map<String, Object>> testCallback(@PathVariable String capability) {
        requireManager();
        return Result.ok(service.testCallback(UserContext.orgId(), capability));
    }

    @PostMapping("/health-check")
    public Result<Map<String, Object>> healthCheck() {
        requireManager();
        return Result.ok(service.healthCheck(UserContext.orgId(), true));
    }

    @PostMapping("/subject/precheck")
    public Result<Map<String, Object>> precheckSubject(@RequestBody(required = false) Map<String, Object> body) {
        requireManager();
        return Result.ok(service.changeSubjectPrecheck(UserContext.orgId(), body == null ? Map.of() : body));
    }

    @PostMapping("/subject/apply")
    public Result<Map<String, Object>> applySubject(@RequestBody(required = false) Map<String, Object> body) {
        requireHighRisk("更换企业主体");
        return Result.ok(service.applySubjectChange(UserContext.orgId(), body == null ? Map.of() : body));
    }

    @PostMapping("/disconnect")
    public Result<Map<String, Object>> disconnect(@RequestBody(required = false) Map<String, Object> body) {
        requireHighRisk("解除接入");
        String reason = body == null ? "" : String.valueOf(body.getOrDefault("reason", ""));
        return Result.ok(service.disconnect(UserContext.orgId(), reason));
    }

    @PostMapping("/release-corp")
    public Result<Map<String, Object>> releaseCorp(@RequestBody(required = false) Map<String, Object> body) {
        requireHighRisk("释放 CorpID");
        String reason = body == null ? "" : String.valueOf(body.getOrDefault("reason", ""));
        return Result.ok(service.releaseCorpId(UserContext.orgId(), reason));
    }

    @PostMapping("/snapshots/{id}/rollback")
    public Result<Map<String, Object>> rollback(@PathVariable Long id,
                                                @RequestBody(required = false) Map<String, Object> body) {
        requireHighRisk("回滚配置");
        String reason = body == null ? "" : String.valueOf(body.getOrDefault("reason", ""));
        return Result.ok(service.rollback(UserContext.orgId(), id, reason));
    }

    private void requireManager() {
        if (!scopeService.canManageWecom()) {
            throw new BizException(403, "仅校长、平台管理员可维护企业微信接入配置");
        }
    }

    private void requireHighRisk(String action) {
        requireManager();
        if (!scopeService.isPlatformAdmin()) {
            throw new BizException(403, "仅平台管理员可执行「" + action + "」操作");
        }
    }
}
