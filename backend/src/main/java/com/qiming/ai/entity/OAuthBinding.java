package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 第三方登录绑定：WECOM（企微成员 userid + corpId）/ WECHAT（公众号 openid）
 */
@Data
@TableName("sys_oauth_binding")
public class OAuthBinding {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long userId;
    private String provider;
    private String openId;
    /** 微信开放平台 unionid：公众号 openid 与网站应用扫码 openid 不同，用 unionid 关联同一微信 */
    private String unionId;
    private String corpId;
    private String nickname;
    private String avatar;
    /** ACTIVE 已绑定 / UNBOUND 已解绑 */
    private String status;
    private LocalDateTime boundAt;
    private LocalDateTime unboundAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
