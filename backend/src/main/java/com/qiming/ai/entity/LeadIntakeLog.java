package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 线索接入日志：平台推送的每一条原始数据都留痕，便于排查重复与失败原因
 */
@Data
@TableName("lead_intake_log")
public class LeadIntakeLog {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long configId;
    private String platformLeadId;
    private String name;
    private String phone;
    /** SUCCESS / DUPLICATE / FAILED */
    private String status;
    private String message;
    private String payload;
    private Long leadId;
    private String ip;
    private LocalDateTime createdAt;
}
