package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 课件：平台公海（org_id=0，平台维护、机构只读）与机构私海（按企业隔离）
 */
@Data
@TableName("courseware")
public class Courseware {
    @TableId(type = IdType.AUTO)
    private Long id;
    /** 0 表示平台公海 */
    private Long orgId;
    private String title;
    private String subject;
    private String stage;
    private String description;
    /** PLATFORM 平台公海 / ORG 机构私海 */
    private String visibility;
    /** ACTIVE / ARCHIVED */
    private String status;
    private Long latestBaseVersionId;
    private Integer pageCount;
    /** 从平台公海克隆到机构私海时的来源课件 */
    private Long sourceCoursewareId;
    private Long createdBy;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
