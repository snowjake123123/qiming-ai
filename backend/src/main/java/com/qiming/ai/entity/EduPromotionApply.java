package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 订单优惠使用记录：一单一条，用于订单详情与报表追溯「用了哪个方案、减了多少、送了什么」
 */
@Data
@TableName("edu_promotion_apply")
public class EduPromotionApply {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long orderId;
    private Long promotionId;
    private String promotionName;
    /** 该订单实际减免金额，满赠为 0 */
    private BigDecimal discountAmount;
    /** 满赠内容，非满赠为空 */
    private String giftDesc;
    private LocalDateTime createdAt;
}
