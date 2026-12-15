package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 补课单：请假审批通过后自动生成，排好时间后可结单，结单按 1 节核销课时并写 DEDUCT 流水
 */
@Data
@TableName("edu_makeup_lesson")
public class EduMakeupLesson {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long studentId;
    private Long classId;
    /** 来源请假申请，同一张请假单只生成一条未完成的补课单 */
    private Long leaveId;
    private Long lessonId;
    private Long courseId;
    private String title;
    private LocalDate makeupDate;
    private String startTime;
    private String endTime;
    private Long teacherId;
    private Long roomId;
    /** PENDING 待排课 / SCHEDULED 已排课 / DONE 已完成 / CANCELED 已取消 */
    private String status;
    private String remark;
    private Long createdBy;
    private LocalDateTime createdAt;
    private LocalDateTime doneAt;
}
