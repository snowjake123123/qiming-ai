package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("crm_communication")
public class CrmCommunication {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long leadId;
    private Long studentId;
    private String channel;
    private String direction;
    private String source;
    private String msgType;
    private String content;
    private String externalUserId;
    private String openKfId;
    private String msgId;
    private String senderName;
    private Long createdBy;
    private LocalDateTime happenedAt;
    private LocalDateTime createdAt;
}
