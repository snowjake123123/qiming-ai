package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 企业微信接入中心：回调配置与候选密钥
 */
@Data
@TableName("wecom_callback_state")
public class WecomCallbackState {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    /** CUSTOMER_CONTACT / WECOM_APP */
    private String capability;
    /** ORG 机构级 / SUITE 服务商级 */
    private String scope;
    private String token;
    private String aesKey;
    private String pendingToken;
    private String pendingAesKey;
    /** 候选密钥是否已收到并验证通过企微回调请求（1 是 / 0 否） */
    private Integer pendingVerified;
    private String status;
    private LocalDateTime lastEventAt;
    private LocalDateTime lastTestAt;
    private String lastError;
    private LocalDateTime updatedAt;
}
