package com.qiming.ai.config;

import com.qiming.ai.common.BizException;
import com.qiming.ai.common.ScopeService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 家长账号只能访问家长端接口与登录/录音文件，避免越权查看校区数据
 */
@Component
@RequiredArgsConstructor
public class ParentAccessInterceptor implements HandlerInterceptor {

    private final ScopeService scopeService;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        if (!scopeService.isParent()) {
            return true;
        }
        String path = request.getRequestURI();
        if (path.startsWith("/api/parent/") || path.startsWith("/api/auth/")
                || path.startsWith("/api/files/") || path.startsWith("/api/tts/")
                // P0-4 在线支付 / 电子合同 / 电子发票：服务层按学员归属校验，家长只能操作自己孩子的那一份
                || path.startsWith("/api/payments") || path.startsWith("/api/contracts")
                || path.startsWith("/api/invoices") || path.startsWith("/api/msg/inbox")
                || path.equals("/api/mobile/badges") || path.equals("/api/health")) {
            return true;
        }
        throw new BizException(403, "家长账号仅可访问家长端");
    }
}
