package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 采购单：DRAFT 草稿 → SUBMITTED 已提交 → RECEIVED 已入库，入库后库存数量与流水才变化
 */
@Data
@TableName("edu_purchase_order")
public class PurchaseOrder {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long campusId;
    private String supplierName;
    private String orderNo;
    /** DRAFT / SUBMITTED / RECEIVED / CANCELED / VOIDED */
    private String status;
    private BigDecimal totalAmount;
    /** 应付状态：UNPAID 未付款 / PAID 已付款 */
    private String payStatus;
    private LocalDateTime paidAt;
    private String remark;
    private Long createdBy;
    private LocalDateTime createdAt;
    /** 入库时间，重复入库时保持不变 */
    private LocalDateTime receivedAt;
}
