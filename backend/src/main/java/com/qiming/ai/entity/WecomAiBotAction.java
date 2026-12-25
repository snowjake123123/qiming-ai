package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("wecom_ai_bot_action")
public class WecomAiBotAction {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long userId;
    private String wecomUserid;
    private Long conversationId;
    private String actionKey;
    private String toolName;
    private String payloadJson;
    private String previewText;
    private String status;
    private String resultJson;
    private String error;
    private LocalDateTime expiresAt;
    private LocalDateTime executedAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
