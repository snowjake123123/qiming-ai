package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("lead_intent_log")
public class LeadIntentLog {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long leadId;
    private Integer score;
    private String level;
    private String reason;
    private String source;
    private LocalDateTime createdAt;
}
