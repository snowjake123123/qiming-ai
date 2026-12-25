package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 平台部门树：归属校区，可由企微部门自动创建或本地创建
 */
@Data
@TableName("sys_department")
public class SysDepartment {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long campusId;
    private Long parentId;
    private String name;
    private String code;
    private Long leaderId;
    private Integer sortNo;
    private String status;
    /** 关联的企业微信部门 id */
    private Long wecomDeptId;
    /** WECOM 自动创建 / LOCAL 本地创建 / MAPPED 手动映射 */
    private String source;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
