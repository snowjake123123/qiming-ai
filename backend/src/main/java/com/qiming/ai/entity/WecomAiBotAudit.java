package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("wecom_ai_bot_audit")
public class WecomAiBotAudit {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long userId;
    private String actorName;
    private String action;
    private String targetType;
    private String targetId;
    private String detailJson;
    private String ip;
    private LocalDateTime createdAt;
}
