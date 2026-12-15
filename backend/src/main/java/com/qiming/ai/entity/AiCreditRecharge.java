package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 积分充值 / 赠送流水
 */
@Data
@TableName("ai_credit_recharge")
public class AiCreditRecharge {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    /** RECHARGE 充值 / GIFT 赠送 / ADJUST 调整 */
    private String type;
    private Integer credits;
    private BigDecimal amount;
    private String note;
    private Integer balanceAfter;
    private Long operatorId;
    private LocalDateTime createdAt;
}
