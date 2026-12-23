package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * AI 额度临时提额：在有效期截止前给某个机构 / 校区 / 岗位 / 个人额外增加额度
 */
@Data
@TableName("ai_quota_grant")
public class AiQuotaGrant {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private String scopeType;
    private String scopeKey;
    private Integer credits;
    private String reason;
    private LocalDateTime expiresAt;
    private Long createdBy;
    private LocalDateTime createdAt;
    private Integer revoked;
    private LocalDateTime revokedAt;
}
