package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * AI 额度流水：一次使用从预估冻结到实际结算（或失败退回 / 限额拒绝）的完整记录
 * 状态：FROZEN 冻结中 / SETTLED 已结算 / RELEASED 已退回 / DENIED 超限拒绝
 */
@Data
@TableName("ai_quota_ledger")
public class AiQuotaLedger {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long userId;
    private String userName;
    private String role;
    private Long campusId;
    private String action;
    private String billingMode;
    /** 预估计费数量：按次=1、按秒=秒数、按分钟=分钟数、按 Token=千 Token */
    private BigDecimal quantity;
    private Integer unitPrice;
    private Integer estimatedCredits;
    private BigDecimal actualQuantity;
    private Integer finalCredits;
    /** FROZEN / SETTLED / RELEASED / DENIED */
    private String status;
    private String bizType;
    private Long bizId;
    private String model;
    private Integer promptTokens;
    private Integer completionTokens;
    private String note;
    /** 拒绝或退回原因 */
    private String reason;
    private LocalDateTime createdAt;
    private LocalDateTime settledAt;
    private LocalDateTime updatedAt;
}
