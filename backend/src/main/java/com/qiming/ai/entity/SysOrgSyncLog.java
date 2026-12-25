package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 企微组织同步执行日志
 */
@Data
@TableName("sys_org_sync_log")
public class SysOrgSyncLog {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private String syncType;
    private Long operatorId;
    private Integer deptCreated;
    private Integer deptUpdated;
    private Integer staffCreated;
    private Integer staffUpdated;
    private Integer staffDisabled;
    private Integer conflictCount;
    private String summary;
    private LocalDateTime createdAt;
}
