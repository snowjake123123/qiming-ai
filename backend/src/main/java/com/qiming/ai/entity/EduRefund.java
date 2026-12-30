package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 退费申请单：申请 → 审批（含退款方式与流水号）→ 扣回课时，形成退费台账
 */
@Data
@TableName("edu_refund")
public class EduRefund {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long orderId;
    private String orderNo;
    private Long studentId;
    private String studentName;
    /** 申请退款金额（顾问提交时的原始金额） */
    private BigDecimal amount;
    /** 申请金额快照，审批后与 approvedAmount 对比留痕 */
    private BigDecimal appliedAmount;
    /** 审批通过的最终退款金额 */
    private BigDecimal approvedAmount;
    /** 退回课时 */
    private Integer lessons;
    private String reason;
    /** PENDING 待审批 / DONE 已退款 / REJECTED 已驳回 */
    private String status;
    private String refundMethod;
    /** 退款流水号 / 凭证号 */
    private String refundNo;
    /** 线下退款凭证附件地址（图片 / PDF） */
    private String refundVoucherUrl;
    private Long applicantId;
    private Long reviewerId;
    private String reviewRemark;
    private LocalDateTime reviewedAt;
    private LocalDateTime createdAt;
    /** 线上退款成功时间（回调回写） */
    private LocalDateTime refundTime;
    /** 退款渠道：WECHAT / OFFLINE 等 */
    private String refundChannel;
    // ===== 月结归属期：锁定月退费走调整期入账 =====
    /** 入账月（正常=业务归属月；调整期=发生月） */
    private String entryMonth;
    /** 业务归属月（订单创建月） */
    private String sourceMonth;
    /** 1=调整期入账（原月已锁定） */
    private Integer isAdjustment;
}
