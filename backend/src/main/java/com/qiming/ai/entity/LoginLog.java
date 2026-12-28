package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("sys_login_log")
public class LoginLog {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long userId;
    private String username;
    /** PASSWORD / WECOM / WECHAT */
    private String provider;
    private Integer success;
    private String message;
    private String ip;
    private String userAgent;
    private LocalDateTime createdAt;
}
