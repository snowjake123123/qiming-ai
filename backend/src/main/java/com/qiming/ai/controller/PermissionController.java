package com.qiming.ai.controller;

import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.RequireAction;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.config.OperationLogInterceptor;
import com.qiming.ai.service.PermissionService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * P1-9 角色与权限：读取 / 保存权限矩阵、删除自建角色。
 * 校长与平台管理员可读写全部角色配置；其他角色只能读取自己的权限（用于前端按配置隐藏菜单）。
 */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class PermissionController {

    private final PermissionService permissionService;
    private final ScopeService scopeService;

    /**
     * 权限矩阵：管理员拿到全部角色配置与可勾选菜单；其他角色只拿到自己那一份
     */
    @GetMapping("/permissions")
    public Result<Map<String, Object>> view() {
        Long orgId = UserContext.orgId();
        String role = UserContext.get().role();
        if (scopeService.isBoss() || scopeService.isPlatformAdmin()) {
            return Result.ok(permissionService.matrix(orgId));
        }
        return Result.ok(permissionService.selfView(orgId, role));
    }

    /**
     * 保存单个角色的权限：菜单、动作、导出开关与敏感字段
     */
    @RequireAction("permission.edit")
    @PutMapping("/permissions")
    public Result<Map<String, Object>> save(@RequestBody Map<String, Object> body, HttpServletRequest request) {
        requireManager();
        Map<String, Object> matrix = permissionService.saveRole(UserContext.orgId(), body);
        // 写操作本身由 OperationLogAdvice 落审计，这里补一条可读说明
        request.setAttribute(OperationLogInterceptor.AUDIT_DETAIL_ATTR,
                "保存角色权限：" + (body.get("role") == null ? "" : body.get("role")));
        return Result.ok(matrix);
    }

    /**
     * 单个角色详情：支持深链与刷新
     */
    @GetMapping("/permissions/roles/{role}")
    public Result<Map<String, Object>> role(@PathVariable String role) {
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin()) {
            throw new BizException(403, "仅校长或平台管理员可查看角色权限");
        }
        return Result.ok(permissionService.roleDetail(UserContext.orgId(), role));
    }

    /**
     * 删除自建角色配置（内置角色不可删）
     */
    @RequireAction("permission.edit")
    @DeleteMapping("/permissions/roles/{role}")
    public Result<Map<String, Object>> remove(@PathVariable String role, HttpServletRequest request) {
        requireManager();
        boolean removed = permissionService.deleteRole(UserContext.orgId(), role);
        request.setAttribute(OperationLogInterceptor.AUDIT_DETAIL_ATTR,
                (removed ? "删除角色权限：" : "角色权限本就不存在：") + role);
        return Result.ok(permissionService.matrix(UserContext.orgId()));
    }

    private void requireManager() {
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin()) {
            throw new BizException(403, "仅校长或平台管理员可维护角色权限");
        }
    }
}
