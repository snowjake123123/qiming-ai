package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 企业微信接入中心：配置变更审计
 */
@Data
@TableName("wecom_config_audit")
public class WecomConfigAudit {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private String action;
    private String detail;
    private String reason;
    private Long actorId;
    private String actorName;
    private LocalDateTime createdAt;
}
