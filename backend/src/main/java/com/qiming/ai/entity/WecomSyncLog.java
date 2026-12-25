package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 企业微信接入中心：同步历史（一期仅记录手动同步，定时同步放后续规划）
 */
@Data
@TableName("wecom_sync_log")
public class WecomSyncLog {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    /** STAFF_BIND / CUSTOMER / KF_ACCOUNT */
    private String syncType;
    private String triggerType;
    private String status;
    private Integer successCount;
    private Integer failCount;
    private String errorText;
    private Long actorId;
    private LocalDateTime startedAt;
    private LocalDateTime finishedAt;
}
