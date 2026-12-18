package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("wecom_conversation")
public class WecomConversation {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private String externalUserId;
    private String openKfId;
    private String nickname;
    private String lastMessage;
    private LocalDateTime lastMessageTime;
    /** 会话状态：PENDING 待回复 / AI_REPLIED AI 已回 / REPLIED 已回复 */
    private String replyStatus;
    /** AI 客户记忆：沟通要点摘要 */
    private String aiSummary;
    /** AI 客户记忆：意向标签，逗号分隔 */
    private String aiTags;
    /** AI 客户记忆：所处阶段，如 了解中 / 已试听 / 待报名 / 在读 */
    private String aiStage;
    /** AI 客户记忆：下一步动作建议 */
    private String aiNextAction;
    private LocalDateTime aiMemoryAt;
    private LocalDateTime createdAt;
}
