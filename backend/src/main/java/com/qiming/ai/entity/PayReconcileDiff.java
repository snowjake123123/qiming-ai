package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 对账差异（规格 1.8.2）：LONG 长款 / SHORT 短款 / ONE_SIDE 单边账 / AMOUNT 金额不符 / FEE 手续费差异。
 * 差异清零（没有 OPEN）才允许关闭批次。
 */
@Data
@TableName("pay_reconcile_diff")
public class PayReconcileDiff {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long batchId;
    private Long orgId;
    /** 差异所属校区；补单 / 冲正 / 关批不得跨校区 */
    private Long campusId;
    private String mchId;
    private String diffType;
    private String outTradeNo;
    private String transactionId;
    private Long orderId;
    private BigDecimal wechatAmount;
    private BigDecimal localAmount;
    /** OPEN / HANDLED / IGNORED */
    private String status;
    /** SUPPLEMENT / REVERSE / IGNORE */
    private String handleType;
    private Long handleBy;
    private LocalDateTime handledAt;
    private String remark;
    private LocalDateTime createdAt;
}
