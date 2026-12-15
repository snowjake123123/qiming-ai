package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 沉睡客户唤醒留痕：站内待办、企微、短信分别记录发送结果
 */
@Data
@TableName("crm_lead_wake_log")
public class LeadWakeLog {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long leadId;
    private Long userId;
    /** TODO / WECOM / SMS / DISMISS */
    private String channel;
    private String content;
    private String result;
    private LocalDateTime createdAt;
}
