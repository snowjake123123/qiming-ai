package com.qiming.ai.controller;

import com.qiming.ai.common.BizException;
import com.qiming.ai.common.RequireAction;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.service.ActionPermissionService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 操作级权限：动作矩阵读取 / 保存、灰度模式切换、动作日志。
 * 只有校长与平台管理员能读全量配置；其他角色只能读取自己可执行的动作（用于前端显隐）。
 */
@RestController
@RequestMapping("/api/action-perms")
@RequiredArgsConstructor
public class ActionPermissionController {

    private final ActionPermissionService actionPermissionService;
    private final ScopeService scopeService;

    @GetMapping
    public Result<Map<String, Object>> view() {
        requireManager("查看动作权限");
        return Result.ok(actionPermissionService.matrix(UserContext.orgId()));
    }

    /**
     * 保存某个角色的动作开关，可同时切换 LOG / DENY 灰度模式
     */
    @RequireAction("permission.edit")
    @PutMapping
    public Result<Map<String, Object>> save(@RequestBody Map<String, Object> body,
                                            HttpServletRequest servletRequest) {
        requireManager("修改动作权限");
        // 原因兼容 query 与 JSON body；防锁死校验在 Service 内，不满足直接 400
        String bodyReason = body == null || body.get("reason") == null ? null : String.valueOf(body.get("reason"));
        String reason = bodyReason != null && !bodyReason.isBlank() ? bodyReason : servletRequest.getParameter("reason");
        actionPermissionService.requireBodyReason("permission.edit", reason);
        return Result.ok(actionPermissionService.save(UserContext.orgId(), UserContext.userId(), body));
    }

    @GetMapping("/logs")
    public Result<List<Map<String, Object>>> logs(@RequestParam(defaultValue = "50") int limit) {
        requireManager("查看动作日志");
        return Result.ok(actionPermissionService.recentLogs(UserContext.orgId(), limit));
    }

    /**
     * 当前账号可执行的动作（/auth/me 之外的单读入口，便于权限变更后局部刷新）
     */
    @GetMapping("/me")
    public Result<Map<String, Object>> me() {
        Set<String> actions = actionPermissionService.actionsFor(UserContext.orgId(), UserContext.get().role());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("role", UserContext.get().role());
        result.put("actions", actions);
        result.put("enforce", actionPermissionService.enforceMode(UserContext.orgId()));
        return Result.ok(result);
    }

    private void requireManager(String scene) {
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin()) {
            throw new BizException(403, "仅校长或平台管理员可" + scene);
        }
    }
}
