package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 课后作业：家长拍照提交，大模型批改，老师复核后发给家长
 */
@Data
@TableName("edu_homework")
public class Homework {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long campusId;
    private Long classId;
    private Long lessonId;
    private Long studentId;
    private Long teacherId;
    private String subject;
    private String title;
    private String requirement;
    /** 图片地址 JSON 数组 */
    private String imagesJson;
    /** 家长补充说明 */
    private String note;
    /** SUBMITTED 已提交 / AI_DONE AI已批改 / REVIEWED 老师已复核 */
    private String status;
    private Integer aiScore;
    private String aiLevel;
    private String aiComment;
    /** AI 批改明细 JSON：strengths / issues / suggestions */
    private String aiDetailJson;
    private String aiSource;
    private LocalDateTime aiAt;
    /** PENDING 待确认 / NEED_REVIEW 疑似非本学科，待人工复核 / CONFIRMED 老师已复核 */
    private String commentStatus;
    private Integer score;
    private String teacherComment;
    private Long reviewerId;
    private LocalDateTime reviewedAt;
    private Long createdBy;
    private LocalDateTime createdAt;
}
