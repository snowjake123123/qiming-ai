package com.qiming.ai.wecom;

import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.service.WecomOrgSyncService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 企微组织架构自动同步：策略配置、差异预览、一键应用、日志
 */
@RestController
@RequestMapping("/api/wecom/org-sync")
@RequiredArgsConstructor
public class WecomOrgSyncController {

    private final WecomOrgSyncService service;
    private final ScopeService scopeService;

    @GetMapping("/config")
    public Result<Map<String, Object>> config() {
        requireManager();
        return Result.ok(service.configView(UserContext.orgId()));
    }

    @PutMapping("/config")
    public Result<Map<String, Object>> saveConfig(@RequestBody Map<String, Object> body) {
        requireManager();
        return Result.ok(service.saveConfig(UserContext.orgId(), body == null ? Map.of() : body));
    }

    @PostMapping("/preview")
    public Result<Map<String, Object>> preview() {
        requireManager();
        return Result.ok(service.preview(UserContext.orgId()));
    }

    @PostMapping("/apply")
    public Result<Map<String, Object>> apply(@RequestBody(required = false) Map<String, Object> body) {
        requireManager();
        String syncType = body == null ? "MANUAL" : String.valueOf(body.getOrDefault("syncType", "MANUAL"));
        return Result.ok(service.apply(UserContext.orgId(), UserContext.userId(), syncType));
    }

    @GetMapping("/logs")
    public Result<List<Map<String, Object>>> logs() {
        requireManager();
        return Result.ok(service.logs(UserContext.orgId()));
    }

    private void requireManager() {
        if (!scopeService.canManageWecom()) {
            throw new BizException(403, "仅校长、平台管理员可操作企微组织同步");
        }
    }
}
