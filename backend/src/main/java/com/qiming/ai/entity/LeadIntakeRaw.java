package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 线索推送原始登记：推送内容先完整落库，失败后可原样重放，不依赖日志截断
 */
@Data
@TableName("lead_intake_raw")
public class LeadIntakeRaw {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long configId;
    private String platformLeadId;
    /** RECEIVED / SUCCESS / DUPLICATE / FAILED / REPLAYED */
    private String status;
    private String payload;
    private String error;
    private Long leadId;
    private String ip;
    private LocalDateTime createdAt;
}
