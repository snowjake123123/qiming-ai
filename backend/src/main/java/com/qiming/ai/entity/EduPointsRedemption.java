package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 积分兑换履约单：实物礼品 PENDING -> FULFILLED / CANCELED；
 * 课时礼品兑换时自动发放，直接记 FULFILLED。
 */
@Data
@TableName("edu_points_redemption")
public class EduPointsRedemption {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long studentId;
    private Long goodsId;
    /** 兑换时的礼品名称快照，避免礼品改名后历史单据失真 */
    private String goodsName;
    private Integer points;
    private String status;
    private Long fulfilledBy;
    private LocalDateTime fulfilledAt;
    private LocalDateTime createdAt;
}
