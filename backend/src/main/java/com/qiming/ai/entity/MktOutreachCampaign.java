package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 主动触达活动（一次投放/一批沉睡客户触达）
 */
@Data
@TableName("mkt_outreach_campaign")
public class MktOutreachCampaign {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private String name;
    private String tierFilter;
    /** RUNNING / FINISHED */
    private String status;
    private Integer totalCount;
    private Integer sentCount;
    private Integer failedCount;
    private Integer pendingCount;
    private Integer clickCount;
    private Integer replyCount;
    private Integer intentCount;
    private Integer inviteCount;
    private Integer dealCount;
    private Integer skippedCount;
    private BigDecimal cost;
    private Long createdBy;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
