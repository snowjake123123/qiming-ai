package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 教研审核记录：通过后可把个人版本设为机构新基线
 */
@Data
@TableName("courseware_review")
public class CoursewareReview {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long coursewareId;
    private Long versionId;
    private Long reviewerId;
    /** PASS / REJECT */
    private String result;
    private String comment;
    private LocalDateTime createdAt;
}
