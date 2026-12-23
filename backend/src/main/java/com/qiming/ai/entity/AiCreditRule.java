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
    /** 单价：按次计费时为每次积分，其余模式为每单位积分（秒 / 分钟 / 千 Token） */
    private Integer credits;
    private String description;
    private Integer enabled;
    /** PER_CALL 按次 / PER_SECOND 按秒 / PER_MINUTE 按分钟 / PER_TOKEN 按千 Token */
    private String billingMode;
    /** 是否高消耗功能（如克隆人视频、录音识别），默认按岗位授权 */
    private Integer highCost;
    /** 允许使用的角色，逗号分隔；为空表示所有角色可用 */
    private String authorizedRoles;
    private LocalDateTime updatedAt;
}
