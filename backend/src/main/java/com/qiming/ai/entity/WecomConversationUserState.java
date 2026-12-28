package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 微信客服会话：按登录人保存的个性化状态（置顶 / 免打扰 / 重要 / 标记未读 / 软删除 / 备注）
 */
@Data
@TableName("wecom_conversation_user_state")
public class WecomConversationUserState {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long userId;
    private String corpId;
    private String externalUserId;
    private String openKfId;
    private Integer pinned;
    private LocalDateTime pinnedAt;
    private Integer muted;
    private Integer important;
    private Integer markedUnread;
    private LocalDateTime hiddenAt;
    private String remark;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
