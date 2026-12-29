package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 课件改版评论：按版本 + 页定位，支持 @ 提及与解决状态。
 */
@Data
@TableName("courseware_comment")
public class CoursewareComment {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long coursewareId;
    private Long versionId;
    private Integer pageNo;
    private String elementId;
    private Long userId;
    private String content;
    /** JSON 数组：被 @ 的用户 ID */
    private String mentionsJson;
    private Long parentId;
    private Integer resolved;
    private Long resolvedBy;
    private LocalDateTime resolvedAt;
    private LocalDateTime createdAt;
}
