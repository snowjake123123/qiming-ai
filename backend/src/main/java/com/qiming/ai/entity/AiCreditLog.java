package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * AI 积分明细：动作、模型、token、扣分、余额与关联业务
 */
@Data
@TableName("ai_credit_log")
public class AiCreditLog {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long userId;
    private String action;
    private String model;
    private Integer promptTokens;
    private Integer completionTokens;
    private Integer credits;
    private Integer balanceAfter;
    private String bizType;
    private Long bizId;
    private String note;
    private LocalDateTime createdAt;
}
