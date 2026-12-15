package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 线索流转记录：认领、分配、释放都留痕，用于冷却期判断与责任追溯
 */
@Data
@TableName("lead_claim_log")
public class LeadClaimLog {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long leadId;
    private Long userId;
    private String action;
    private String remark;
    private LocalDateTime createdAt;
}
