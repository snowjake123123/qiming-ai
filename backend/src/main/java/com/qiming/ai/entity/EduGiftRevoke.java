package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 赠课撤销申请：与退费链路完全独立，不动订单 paid / refunded，也不产生现金流出。
 * 同一订单最多一张待审批单（uk_gift_revoke_pending 用 pending_flag=1/NULL 实现）。
 */
@Data
@TableName("edu_gift_revoke")
public class EduGiftRevoke {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long campusId;
    private Long orderId;
    private Long studentId;
    private Long ledgerId;
    private Integer lessons;
    private BigDecimal standardUnitPrice;
    private BigDecimal costAmount;
    private String reason;
    /** PENDING / APPROVED / REJECTED */
    private String status;
    private Integer pendingFlag;
    /** VOID / SUPPLEMENT / NONE */
    private String contractAction;
    private Long contractId;
    private Integer lessonsBefore;
    private Integer lessonsAfter;
    private Long appliedBy;
    private LocalDateTime appliedAt;
    private Long reviewedBy;
    private LocalDateTime reviewedAt;
    private String reviewRemark;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
