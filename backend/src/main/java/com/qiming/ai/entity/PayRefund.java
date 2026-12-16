package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 微信退款单（规格 1.3）：与 edu_refund 一对一，审批通过后生成。
 * 业务回滚（课时 / 合同 / 座位）只在退款成功回调里执行。
 */
@Data
@TableName("pay_refund")
public class PayRefund {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    /** 退款使用的校区；必须与原支付单一致 */
    private Long campusId;
    /** 原支付单的商户号，禁止跨商户退款 */
    private String mchId;
    /** edu_refund.id */
    private Long refundId;
    private Long payOrderId;
    private String outRefundNo;
    /** 微信退款单号 */
    private String refundIdWx;
    private BigDecimal amount;
    /** CREATED / PROCESSING / SUCCESS / FAILED / ABNORMAL */
    private String status;
    private String failReason;
    private LocalDateTime successAt;
    private String rawNotify;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
