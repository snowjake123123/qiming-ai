package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 服务商授权链接 state 映射：随机 state → 平台机构 + 预授权码
 */
@Data
@TableName("wecom_provider_state")
public class WecomProviderState {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String state;
    private Long orgId;
    private String preAuthCode;
    private LocalDateTime preAuthExpireAt;
    private Long createdBy;
    private LocalDateTime usedAt;
    private LocalDateTime createdAt;
    private LocalDateTime expiresAt;
}
