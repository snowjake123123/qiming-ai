package com.qiming.ai.config;

import com.qiming.ai.common.RequireAction;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.service.ActionPermissionService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 动作权限拦截器：只处理带 {@link RequireAction} 的接口，认证与租户校验由 {@code AuthInterceptor} 先完成。
 * 拦截顺序与规格一致：认证 → 租户 → 角色基线 → 动作开关（本拦截器）→ 数据范围 → 业务状态。
 */
@Component
@RequiredArgsConstructor
public class ActionInterceptor implements HandlerInterceptor {

    private final ActionPermissionService actionPermissionService;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if ("OPTIONS".equalsIgnoreCase(request.getMethod()) || !(handler instanceof HandlerMethod method)) {
            return true;
        }
        RequireAction require = AnnotatedElementUtils.findMergedAnnotation(method.getMethod(), RequireAction.class);
        if (require == null) {
            require = AnnotatedElementUtils.findMergedAnnotation(method.getBeanType(), RequireAction.class);
        }
        if (require == null) {
            return true;
        }
        String reason = request.getParameter("reason");
        actionPermissionService.check(
                UserContext.orgId(), UserContext.userId(), UserContext.get().role(), require.value(),
                reason, null, null, request.getMethod() + " " + request.getRequestURI(), clientIp(request));
        return true;
    }

    private String clientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            int comma = forwarded.indexOf(',');
            return comma > 0 ? forwarded.substring(0, comma).trim() : forwarded.trim();
        }
        return request.getRemoteAddr();
    }
}
