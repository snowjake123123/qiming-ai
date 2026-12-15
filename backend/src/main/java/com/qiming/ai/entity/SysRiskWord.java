package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 会话风险词：命中后质检扣分并提示顾问规避
 */
@Data
@TableName("sys_risk_word")
public class SysRiskWord {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private String word;
    /** VIOLATION 违规承诺 / COMPLAINT 投诉维权 / PRICE 价格敏感 / OTHER */
    private String category;
    /** HIGH / MEDIUM / LOW */
    private String level;
    /** WARN 提醒 / BLOCK 禁止发送 */
    private String action;
    private Integer enabled;
    private LocalDateTime createdAt;
}
