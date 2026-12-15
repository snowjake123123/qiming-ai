package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("edu_notice")
public class Notice {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private String type;
    private Long studentId;
    private Long lessonId;
    private Long roomId;
    private String title;
    private String content;
    private String channel;
    private String status;
    /** 最近一次外部渠道发送失败的原因 */
    private String deliverError;
    /** 送达回执状态：SENT/DELIVERED/FAILED/CLICKED */
    private String deliverStatus;
    /** 通道尝试链（JSON 数组）：每个通道的结果、失败原因、messageId 与时间 */
    private String channelTrace;
    /** 外部渠道返回的消息 ID */
    private String externalMsgId;
    private LocalDateTime deliveredAt;
    /** 家长打开提醒的时间，用于点击回执 */
    private LocalDateTime clickedAt;
    private LocalDateTime sentAt;
    private LocalDateTime createdAt;
}
