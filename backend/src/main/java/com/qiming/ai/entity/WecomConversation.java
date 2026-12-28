package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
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
    /** 所属企微主体 CorpID；LEGACY 表示历史主体会话 */
    private String corpId;
    /** 接入方式：SELF / PROVIDER / LEGACY */
    private String accessMode;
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
    /** 平台内转人工状态：AI 自动接待 / QUEUED 待认领 / HUMAN 人工接待中 / CLOSED 人工已结束 */
    private String handoffStatus;
    /** 平台内转人工：当前负责接待的坐席（sys_user.id） */
    private Long assignedAgentId;
    /** 联合版：当前企微侧接待人员的 servicer userid（用于跨客服账号统计「人工接待中」会话数） */
    @TableField("handoff_servicer_userid")
    private String handoffServicerUserId;
    /** 平台内转人工：转人工时间 */
    private LocalDateTime handoffAt;
    /** 平台内转人工：坐席认领/开始接待时间 */
    private LocalDateTime claimedAt;
    /** 平台内转人工：触发原因或家长消息摘要 */
    private String handoffNote;
    /** 平台内转人工：结束人工接待时间（结束 24 小时内家长再发消息回到原坐席，超时自动交回 AI） */
    private LocalDateTime closedAt;
    /** 最近一次成功发送企业微信名片（business_card）的时间，用于 48 小时内只能发 1 条名片的校验 */
    private LocalDateTime lastBusinessCardAt;
    private LocalDateTime createdAt;
}
