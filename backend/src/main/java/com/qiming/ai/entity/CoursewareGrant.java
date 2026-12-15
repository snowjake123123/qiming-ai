package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 课件授权：按机构 / 校区 / 角色 / 员工授权「可授课」与「可派生改版」，可设到期时间
 */
@Data
@TableName("courseware_grant")
public class CoursewareGrant {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long coursewareId;
    /** ORG / CAMPUS / ROLE / USER */
    private String targetType;
    private Long targetId;
    private Integer canTeach;
    private Integer canEdit;
    private LocalDateTime expireAt;
    private Long createdBy;
    private LocalDateTime createdAt;
}
