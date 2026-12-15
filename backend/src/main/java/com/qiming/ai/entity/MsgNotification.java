package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 家长消息中心：反馈、批改、相册、问卷、家长会统一投递，带已读状态
 */
@Data
@TableName("msg_notification")
public class MsgNotification {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long studentId;
    private String type;
    private String title;
    private String content;
    private String refType;
    private Long refId;
    private LocalDateTime readAt;
    /** PENDING 待触达 / SENT 已送达 / FAILED 触达失败 */
    private String deliverStatus;
    /** WECHAT 微信 / SMS 短信 */
    private String deliverChannel;
    private String deliverError;
    private Integer retryCount;
    private LocalDateTime deliveredAt;
    private LocalDateTime createdAt;
}
