package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 企业微信部门树：从企微通讯录同步，可映射到平台校区
 */
@Data
@TableName("wecom_department")
public class WecomDepartment {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    /** 企业微信部门 id */
    private Long deptId;
    private String name;
    /** 企业微信父部门 id，根部门为 0 */
    private Long parentId;
    private Integer orderNo;
    /** 映射的平台校区 id，空表示未映射 */
    private Long campusId;
    private LocalDateTime mappedAt;
    private LocalDateTime syncedAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
