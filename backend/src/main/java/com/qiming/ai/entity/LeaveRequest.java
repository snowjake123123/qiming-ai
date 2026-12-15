package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 请假申请：家长或教务提交，审批通过后该节课记请假且不扣课时
 */
@Data
@TableName("edu_leave_request")
public class LeaveRequest {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long studentId;
    private Long lessonId;
    private LocalDate leaveDate;
    private String reason;
    /** PENDING / APPROVED / REJECTED */
    private String status;
    /** PARENT / STAFF */
    private String applyBy;
    private Long reviewerId;
    private LocalDateTime reviewedAt;
    private LocalDateTime createdAt;
}
