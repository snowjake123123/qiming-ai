package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("wecom_ai_bot_bind_code")
public class WecomAiBotBindCode {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long userId;
    private String code;
    private LocalDateTime expiresAt;
    private LocalDateTime usedAt;
    private Integer attempts;
    private Long createdBy;
    private LocalDateTime createdAt;
}
