package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("wecom_config")
public class WecomConfig {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private String corpId;
    private String secret;
    private String appSecret;
    private String openKfId;
    private String token;
    private String encodingAesKey;
    private String agentId;
    private String syncCursor;
    private LocalDateTime lastSyncAt;
    private Integer enabled;
    private Integer autoReply;
    private String autoReplyPrompt;
    private Integer autoReplyMax;
    private String welcomeMessage;
    private LocalDateTime updatedAt;
}
