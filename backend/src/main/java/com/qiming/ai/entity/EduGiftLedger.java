package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 赠送台账：赠课审批通过后按标准课时价记成本，用于核算赠课成本与审批留痕。
 */
@Data
@TableName("edu_gift_ledger")
public class EduGiftLedger {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long campusId;
    private Long orderId;
    private Long studentId;
    private Integer lessons;
    private BigDecimal standardUnitPrice;
    private BigDecimal costAmount;
    /** 审批人；0 表示系统迁移 */
    private Long approvedBy;
    private String remark;
    private LocalDateTime createdAt;
}
