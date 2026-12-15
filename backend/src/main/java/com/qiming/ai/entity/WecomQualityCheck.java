package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 企微会话质检结果：评分、等级、风险词、问题与改进建议
 */
@Data
@TableName("wecom_quality_check")
public class WecomQualityCheck {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private String externalUserId;
    private String openKfId;
    private String customerName;
    private Integer score;
    private String grade;
    /** JSON：[{word,level,category,count}] */
    private String riskJson;
    /** JSON：问题列表 */
    private String issuesJson;
    /** JSON：改进建议 */
    private String suggestionsJson;
    private String summary;
    private String nextAction;
    private Integer messageCount;
    /** RULE / AI */
    private String source;
    private Long checkedBy;
    private LocalDateTime checkedAt;
}
