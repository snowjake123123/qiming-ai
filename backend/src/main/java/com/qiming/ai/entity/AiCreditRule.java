package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * AI 扣分规则：每个动作消耗多少积分，可按企业单独调整
 */
@Data
@TableName("ai_credit_rule")
public class AiCreditRule {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private String action;
    private String name;
    private Integer credits;
    private String description;
    private Integer enabled;
    private LocalDateTime updatedAt;
}
