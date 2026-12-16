package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 教师月课酬：按课时 / 课消 / 到课人次规则生成，校长复核确认后作为工资结算依据
 */
@Data
@TableName("edu_teacher_payroll")
public class EduTeacherPayroll {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long teacherId;
    /**
     * 结算月份 yyyy-MM。
     * month 是 H2（含 MODE=MySQL）的保留字，列名统一加反引号，属性名用 payMonth 避开 SQL 关键字
     */
    @TableField("`month`")
    private String payMonth;
    /** LESSON 按课时 / CONSUMED 按课消 / ATTENDANCE 按到课人次 */
    private String ruleType;
    /** 计费单价（元） */
    private BigDecimal unitPrice;
    /** 该月已结束课次 */
    private Integer lessonCount;
    /** 该月消课节数（到课学员 × 课次） */
    private Integer consumedCount;
    /** 该月到课人次（到课 + 迟到） */
    private Integer attendanceCount;
    private BigDecimal amount;
    /** DRAFT 待提交 / PENDING_REVIEW 待复核 / CONFIRMED 已确认 / PAID 已发放 / VOID 作废 / SUPERSEDED 已被新版本替代 */
    private String status;
    /** 班级课 CLASS / 1对1 ONE_ON_ONE，分行计价 */
    private String lessonType;
    /** 同一老师同一月的版本号，重算生成新版本 */
    private Integer version;
    /** 版本链根 id；首版为自身 id */
    private Long parentId;
    /** 被哪个新版本替代 */
    private Long supersededById;
    /** 冲正单：被冲正的原始课酬 id */
    private Long reversalOfId;
    /** 补发单引用的原结算月份 yyyy-MM */
    private String sourceMonth;
    /** 是否补发单 */
    private Integer supplement;
    private LocalDateTime confirmedAt;
    private LocalDateTime paidAt;
    private String remark;
    /** 最后一次改金额 / 备注 / 状态的操作人 */
    private Long updatedBy;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
