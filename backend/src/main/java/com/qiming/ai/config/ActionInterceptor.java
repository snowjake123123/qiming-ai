package com.qiming.ai.config;

import com.qiming.ai.common.ActionContext;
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
        ActionContext.clear();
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
        ActionContext.set(require.value());
        // 原因从 query 读出仅用于动作日志；强制校验下放到各 Controller，
        // 这样 JSON body 里的 reason 同样生效，不会出现「body 传了仍报未填写」
        String reason = request.getParameter("reason");
        try {
            actionPermissionService.check(
                    UserContext.orgId(), UserContext.userId(), UserContext.get().role(), require.value(),
                    reason, null, null, request.getMethod() + " " + request.getRequestURI(), clientIp(request));
        } catch (RuntimeException e) {
            // preHandle 抛异常时本拦截器的 afterCompletion 不保证执行，这里显式清理
            ActionContext.clear();
            throw e;
        }
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        ActionContext.clear();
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
