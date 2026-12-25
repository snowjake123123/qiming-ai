package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@TableName("wecom_ai_bot_message")
public class WecomAiBotMessage {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long conversationId;
    private Long userId;
    private String wecomUserid;
    private String chatId;
    private String chatType;
    private String msgId;
    private String direction;
    private String msgType;
    private String content;
    private String toolCallsJson;
    private String aiSource;
    private Integer promptTokens;
    private Integer completionTokens;
    private BigDecimal credits;
    private Integer latencyMs;
    private String status;
    private String error;
    private String feedback;
    private LocalDateTime createdAt;
}
