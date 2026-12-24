package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 单条触达尝试：一个联系人一次渠道触达及结果
 */
@Data
@TableName("mkt_outreach_attempt")
public class MktOutreachAttempt {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long campaignId;
    private Long contactId;
    private Long leadId;
    private String tier;
    private String concerns;
    /** WECOM / SMS */
    private String channel;
    /** PENDING_CONFIRM / SENT / FAILED / SKIPPED / REPLIED / OPT_OUT */
    private String status;
    private String content;
    private String linkCode;
    private Long externalTaskId;
    private String providerMsgId;
    private BigDecimal cost;
    private String failReason;
    private LocalDateTime scheduledAt;
    private LocalDateTime sentAt;
    private LocalDateTime repliedAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
