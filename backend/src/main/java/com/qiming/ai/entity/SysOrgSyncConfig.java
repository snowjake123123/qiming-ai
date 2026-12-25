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
    /** 是否把企微成员岗位同步到平台员工职位（默认关闭，避免覆盖人工设置） */
    private Integer autoSyncPosition;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
