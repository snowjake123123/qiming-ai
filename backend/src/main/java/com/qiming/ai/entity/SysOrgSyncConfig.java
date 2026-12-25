package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 企微组织架构自动同步策略
 */
@Data
@TableName("sys_org_sync_config")
public class SysOrgSyncConfig {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Integer autoCreateDepartment;
    private Integer autoCreateStaff;
    private String defaultRole;
    private String defaultStatus;
    private Long defaultCampusId;
    private Integer autoAssignCampus;
    private Integer autoDisableOnLeave;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
