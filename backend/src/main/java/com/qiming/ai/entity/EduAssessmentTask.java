package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 课后动态测评任务：老师结课后自动下发，家长完成后回写成绩
 */
@Data
@TableName("edu_assessment_task")
public class EduAssessmentTask {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long studentId;
    private Long classId;
    private Long lessonId;
    private Long quizId;
    private String title;
    private String type;
    /** LESSON 结课自动生成 / MANUAL 老师手动布置 */
    private String source;
    /** PENDING 待完成 / DONE 已完成 / EXPIRED 已过期 */
    private String status;
    private LocalDate dueDate;
    private Integer score;
    private Long checkinId;
    private Long createdBy;
    private LocalDateTime createdAt;
    private LocalDateTime doneAt;
}
