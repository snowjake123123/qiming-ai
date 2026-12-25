package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 企业微信「客户群发」任务：每个成员一个任务，需成员在企业微信客户端确认发送
 */
@Data
@TableName("wecom_group_send_task")
public class WecomGroupSendTask {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    /** 创建任务时的企微主体 CorpID，用于更换主体后的数据隔离 */
    private String corpId;
    /** 企业微信 add_msg_template 返回的 msgid */
    private String msgId;
    /** 执行群发的企微成员 userid */
    private String senderUserId;
    /** 执行群发的平台员工 sys_user.id */
    private Long senderId;
    private String title;
    private String content;
    private String linkUrl;
    private String linkTitle;
    private String picUrl;
    /** WAITING_STAFF_CONFIRM / SENDING / SENT / PARTIAL / FAILED / EXPIRED */
    private String status;
    private Integer totalCount;
    /** 执行员工是否已在企微客户端确认（0 待确认 / 1 已确认） */
    private Integer confirmedCount;
    private Integer sentCount;
    private Integer failedCount;
    private Integer pendingCount;
    private String failListJson;
    private LocalDateTime expireAt;
    private Long createdBy;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
