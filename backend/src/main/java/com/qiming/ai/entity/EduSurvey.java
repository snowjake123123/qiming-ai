package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 满意度调查：老师生成一条带 token 的问卷链接，家长免登录打分留言
 */
@Data
@TableName("edu_survey")
public class EduSurvey {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long campusId;
    private Long studentId;
    private Long teacherId;
    /** 生成时的任课老师姓名快照，取不到显示「未指定」 */
    private String teacherName;
    private String title;
    private String token;
    /** 1-5 星 */
    private Integer score;
    private String comment;
    /** PENDING / SUBMITTED */
    private String status;
    private LocalDateTime submittedAt;
    /** 低分回访：回访时间、回访人、回访结论 */
    private LocalDateTime followUpAt;
    private Long followUpBy;
    private String followUpResult;
    private Long createdBy;
    private LocalDateTime createdAt;
}
