package com.qiming.ai.config;

import com.qiming.ai.common.BizException;
import com.qiming.ai.common.ScopeService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 企微会话：校长 / 平台管理员全部可用；招生顾问可查看会话、读取消息、回复、AI 分析与 AI 质检，
 * 以及会话内的 AI 建议回复、客户记忆、关联线索 / 学员、推送提醒等辅助操作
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
        if (scopeService.canManageWecom() || scopeService.hasMenu("/pc/wecom-accounts")) {
            return true;
        }
        // 企微 AI 助理：所有内部员工可查看概览、自己的绑定与使用指南；管理配置仅校长 / 平台管理员
        String aiBotPath = request.getRequestURI();
        if ("/api/wecom/ai-bot/overview".equals(aiBotPath) || "/api/wecom/ai-bot/me".equals(aiBotPath)
                || aiBotPath.startsWith("/api/wecom/ai-bot/me/")) {
            return true;
        }
        if (aiBotPath.startsWith("/api/wecom/ai-bot/")) {
            throw new BizException(403, "仅校长或平台管理员可访问企微 AI 助理管理配置");
        }
        if (scopeService.isSales() || scopeService.hasMenu("/pc/wecom")) {
            String path = request.getRequestURI();
            String method = request.getMethod();
            boolean get = "GET".equalsIgnoreCase(method);
            boolean post = "POST".equalsIgnoreCase(method);
            boolean delete = "DELETE".equalsIgnoreCase(method);
            // 会话内辅助读取：关联线索 / 关联学员的候选列表
            boolean conversationAssistRead = get
                    && path.matches("^/api/wecom/conversations/[^/]+/(lead-candidates|student-candidates|card-options)$");
            // 会话内辅助操作：AI 建议回复、客户记忆、关联线索、发送企业微信名片
            boolean conversationAssistPost = post
                    && path.matches("^/api/wecom/conversations/[^/]+/(ai-suggestions|memory|bind|business-card)$");
            // 学员家长关联与提醒
            boolean studentPost = post
                    && path.matches("^/api/wecom/students/[^/]+/(bind|push-reminder)$");
            boolean studentUnbind = delete
                    && path.matches("^/api/wecom/students/[^/]+/binding$");
            boolean read = get
                    && ("/api/wecom/conversations".equals(path)
                    || "/api/wecom/messages".equals(path)
                    || "/api/wecom/unread-summary".equals(path)
                    || "/api/wecom/kf-accounts".equals(path)
                    // 独立版平台内转人工：可选坐席列表
                    || "/api/wecom/agents".equals(path)
                    // 聊天里的语音 / 图片 / 文件回看
                    || path.startsWith("/api/wecom/messages/")
                    || conversationAssistRead);
            boolean reply = (post
                    && ("/api/wecom/send".equals(path)
                    || "/api/wecom/send-media".equals(path)
                    || "/api/wecom/read".equals(path)
                    || "/api/wecom/read-all".equals(path)
                    || "/api/wecom/analyze".equals(path)
                    // 独立版平台内转人工：认领 / 分配 / 结束 / 交回 AI
                    || (path.startsWith("/api/wecom/conversations/") && path.contains("/handoff/"))
                    || conversationAssistPost
                    || studentPost))
                    || studentUnbind;
            // 招生顾问可以查看 AI 质检结果，并对自己负责的客户单独 / 批量质检、生成跟进待办；
            // 风险词属于机构统一配置，仍只有校长 / 平台管理员能改
            boolean qualityRead = get && path.startsWith("/api/wecom/quality");
            boolean qualityRun = post && path.startsWith("/api/wecom/quality")
                    && !"/api/wecom/quality/risk-words".equals(path);
            if (read || reply || qualityRead || qualityRun) {
                return true;
            }
            throw new BizException(403, "当前角色仅可查看并回复微信客服会话、对负责的客户做 AI 质检；对接配置请开通「客服账号」菜单或联系校长");
        }
        throw new BizException(403, "当前角色未开通微信客服会话菜单权限，请联系校长在「系统设置 · 角色与权限」中开启");
    }
}
