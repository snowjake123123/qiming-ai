package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 客户联系回调事件流水（change_external_contact 等），用于幂等与排查
 */
@Data
@TableName("wecom_customer_event")
public class WecomCustomerEvent {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    /** 幂等键：企微 MsgId 或回调字段拼接 */
    private String eventKey;
    private String eventType;
    private String changeType;
    private String externalUserId;
    private String staffUserId;
    private String channelCode;
    private String payload;
    private LocalDateTime createdAt;
}
