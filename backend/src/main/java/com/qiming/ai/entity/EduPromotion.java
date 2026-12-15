package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 优惠方案：满减 / 满折 / 满赠 / 限时四类价格策略
 * <p>
 * 新建后为 PENDING，校长 / 平台管理员审批通过（APPROVED）且未过期才允许用于订单；
 * 已经用过的方案不能删除，只能停用（EXPIRED）。
 */
@Data
@TableName("edu_promotion")
public class EduPromotion {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private String name;
    /** FULL_CUT 满减 / FULL_DISCOUNT 满折 / GIFT 满赠 / LIMITED 限时 */
    private String type;
    /** 门槛金额，订单原价达到该金额才可用；0 表示无门槛 */
    private BigDecimal thresholdAmount;
    /** 满减 / 限时的减免金额 */
    private BigDecimal discountAmount;
    /** 折扣率（85 表示 8.5 折），仅满折使用 */
    private BigDecimal discountRate;
    /** 满赠内容，如「赠教材一套」 */
    private String giftDesc;
    private LocalDateTime startAt;
    private LocalDateTime endAt;
    /** DRAFT / PENDING / APPROVED / REJECTED / EXPIRED */
    private String status;
    private Long approverId;
    private LocalDateTime approvedAt;
    private Long createdBy;
    private LocalDateTime createdAt;
}
