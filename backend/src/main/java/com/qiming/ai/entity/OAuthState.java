package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("sys_oauth_state")
public class OAuthState {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String state;
    private Long orgId;
    private String provider;
    /** LOGIN 登录 / BIND_WECOM 员工绑定企微 / BIND_WECHAT 自助绑定微信 / BIND_INVITE 家长邀请绑定 */
    private String scene;
    private Long userId;
    private String inviteToken;
    private String redirectUrl;
    private String nonce;
    private LocalDateTime expiresAt;
    private LocalDateTime usedAt;
    private LocalDateTime createdAt;
}
