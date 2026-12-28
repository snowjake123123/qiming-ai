package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * OAuth 回调不直接带 JWT：签发 60 秒一次性 ticket，前端换正式 token
 */
@Data
@TableName("sys_oauth_login_ticket")
public class OAuthLoginTicket {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String ticket;
    private Long orgId;
    private Long userId;
    private String provider;
    private LocalDateTime expiresAt;
    private LocalDateTime usedAt;
    private LocalDateTime createdAt;
}
