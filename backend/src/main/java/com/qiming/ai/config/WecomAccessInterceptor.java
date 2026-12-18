package com.qiming.ai.config;

import com.qiming.ai.common.BizException;
import com.qiming.ai.common.ScopeService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 企微会话：校长 / 平台管理员全部可用；招生顾问只能查看会话、读取消息、回复、AI 分析与 AI 质检
 */
@Component
@RequiredArgsConstructor
public class WecomAccessInterceptor implements HandlerInterceptor {

    private final ScopeService scopeService;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        if (scopeService.canManageWecom()) {
            return true;
        }
        if (scopeService.isSales()) {
            String path = request.getRequestURI();
            String method = request.getMethod();
            boolean read = "GET".equalsIgnoreCase(method)
                    && ("/api/wecom/conversations".equals(path)
                    || "/api/wecom/messages".equals(path)
                    || "/api/wecom/unread-summary".equals(path)
                    || "/api/wecom/kf-accounts".equals(path)
                    // 聊天里的语音 / 图片 / 文件回看
                    || path.startsWith("/api/wecom/messages/"));
            boolean reply = "POST".equalsIgnoreCase(method)
                    && ("/api/wecom/send".equals(path)
                    || "/api/wecom/read".equals(path)
                    || "/api/wecom/read-all".equals(path)
                    || "/api/wecom/analyze".equals(path));
            // 招生顾问可以查看 AI 质检结果，并对自己负责的客户单独 / 批量质检、生成跟进待办；
            // 风险词属于机构统一配置，仍只有校长 / 平台管理员能改
            boolean qualityRead = "GET".equalsIgnoreCase(method) && path.startsWith("/api/wecom/quality");
            boolean qualityRun = "POST".equalsIgnoreCase(method) && path.startsWith("/api/wecom/quality")
                    && !"/api/wecom/quality/risk-words".equals(path);
            if (read || reply || qualityRead || qualityRun) {
                return true;
            }
            throw new BizException(403, "招生顾问仅可查看并回复企微会话、对自己负责的客户做 AI 质检，对接配置请联系校长");
        }
        throw new BizException(403, "老师账号不可查看企微会话");
    }
}
