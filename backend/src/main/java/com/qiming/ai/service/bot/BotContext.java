package com.qiming.ai.service.bot;

import com.qiming.ai.entity.SysUser;
import com.qiming.ai.entity.WecomAiBotConfig;

/**
 * 企微 AI 助理一次对话/动作执行的上下文：员工身份、会话类型、群聊策略与机构配置。
 * 工具内部仍通过 UserContext / ScopeService 做数据范围校验，这里只承载会话级约束。
 */
public record BotContext(
        Long orgId,
        SysUser user,
        String role,
        String roleLabel,
        String campusName,
        Long campusId,
        String wecomUserId,
        String chatId,
        String chatType,
        boolean groupChat,
        boolean groupSummaryOnly,
        boolean groupSensitiveAllowed,
        boolean groupWriteAllowed,
        WecomAiBotConfig config) {

    public Long userId() {
        return user == null ? null : user.getId();
    }

    public String userName() {
        return user == null ? "" : user.getName();
    }

    public boolean boss() {
        return "BOSS".equals(role) || "PLATFORM_ADMIN".equals(role);
    }
}
