package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 课堂互动答题记录：按版本 + 页 + 题目 + 学生账号聚合，用于教师端查看答题统计。
 */
@Data
@TableName("courseware_quiz_response")
public class CoursewareQuizResponse {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long coursewareId;
    private Long versionId;
    private Long userId;
    private Integer pageNo;
    private String elementId;
    /** JSON：学生选择的选项下标数组 */
    private String answerJson;
    private Integer correct;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
