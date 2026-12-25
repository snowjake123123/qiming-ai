package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 企业微信接入中心：配置快照（用于回滚，只恢复配置，不恢复企微侧历史数据）
 */
@Data
@TableName("wecom_config_snapshot")
public class WecomConfigSnapshot {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private String action;
    private String reason;
    private String snapshotJson;
    private Long actorId;
    private String actorName;
    private LocalDateTime createdAt;
}
