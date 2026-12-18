package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * AI 自助报名链接发送台账：记录每次链接的发送、打开与预约，用于频控与转化统计。
 */
@Data
@TableName("wecom_ai_link")
public class WecomAiLink {
    public static final String KIND_TRIAL = "TRIAL";
    public static final String KIND_SHOP = "SHOP";

    public static final String STATUS_SENT = "SENT";
    public static final String STATUS_CLICKED = "CLICKED";
    public static final String STATUS_BOOKED = "BOOKED";
    public static final String STATUS_FAILED = "FAILED";

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long conversationId;
    private String externalUserId;
    private String openKfId;
    private Long leadId;
    /** 链接类型：TRIAL 试听预约 / SHOP 报名商城 */
    private String kind;
    private String token;
    private String url;
    private String title;
    /** 触发原因，便于顾问回看为什么发 */
    private String triggerReason;
    private Integer intentScore;
    private String status;
    private LocalDateTime sentAt;
    private LocalDateTime clickedAt;
    private LocalDateTime bookedAt;
    private Long trialId;
    private LocalDateTime createdAt;
}
