package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 学员异动：转班 / 退班 / 休学 / 复学，提交后由校长审批，通过才改学籍
 */
@Data
@TableName("edu_student_change")
public class EduStudentChange {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long studentId;
    /** TRANSFER 转班 / QUIT 退班 / SUSPEND 休学 / RESUME 复学 */
    private String type;
    private Long fromClassId;
    private Long toClassId;
    private LocalDate effectiveDate;
    private String reason;
    /** PENDING 待审批 / APPROVED 已通过 / REJECTED 已驳回 */
    private String status;
    private Long applicantId;
    private Long reviewerId;
    private LocalDateTime reviewedAt;
    private String reviewRemark;
    private LocalDateTime createdAt;
}
