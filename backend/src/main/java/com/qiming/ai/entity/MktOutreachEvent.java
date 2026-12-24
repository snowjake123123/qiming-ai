package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 主动触达统一事件（单一事实源）：发送、点击、回复、意向、邀约、成交、退订等
 */
@Data
@TableName("mkt_outreach_event")
public class MktOutreachEvent {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private String subjectType;
    private Long subjectId;
    private Long leadId;
    private Long campaignId;
    private Long attemptId;
    private String channel;
    /** SEND / SENT / FAILED / CLICKED / REPLIED / INTENT / HANDOFF / INVITED / DEAL / OPT_OUT */
    private String eventType;
    private BigDecimal amount;
    private String note;
    private String payload;
    private LocalDateTime occurredAt;
    private LocalDateTime createdAt;
}
