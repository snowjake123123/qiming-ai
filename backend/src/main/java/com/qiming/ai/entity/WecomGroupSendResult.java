package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 企业群发任务客户级执行结果（由 get_groupmsg_task 同步）
 */
@Data
@TableName("wecom_group_send_result")
public class WecomGroupSendResult {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long taskId;
    private String externalUserId;
    private Long leadId;
    private String staffUserId;
    /** PENDING 待员工确认 / SENT 已发送 / FAILED 发送失败 */
    private String sendStatus;
    /** 企业微信返回的原始 status 数值 */
    private Integer providerStatus;
    private String failReason;
    private LocalDateTime sentAt;
    private String rawJson;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
