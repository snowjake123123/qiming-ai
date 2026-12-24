package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 微信客服独立版服务商（帮助其他企业管理微信客服）全局配置
 */
@Data
@TableName("wecom_provider_config")
public class WecomProviderConfig {
    @TableId(type = IdType.AUTO)
    private Long id;
    /** 服务ID（suite_id） */
    private String suiteId;
    private String secret;
    /** 指令回调 / 数据回调共用 Token */
    private String token;
    private String encodingAesKey;
    private String dataCallbackUrl;
    private String commandCallbackUrl;
    /** 指令回调推送的 suite_ticket（每 10 分钟更新） */
    private String suiteTicket;
    private LocalDateTime suiteTicketAt;
    private String suiteAccessToken;
    private LocalDateTime suiteTokenExpireAt;
    /** 最近一次成功换取 suite_access_token 的时间 */
    private LocalDateTime suiteTokenRefreshedAt;
    /** 最近一次换取 token 失败的错误码 / 错误信息 / 时间，便于监控定位 Secret 或 IP 白名单问题 */
    private String suiteTokenLastErrorCode;
    private String suiteTokenLastErrorMsg;
    private LocalDateTime suiteTokenLastErrorAt;
    /** 取消授权后的数据处理策略：REDACT 脱敏（默认）/ DELETE 彻底删除 / RETAIN 停用保留（需显式选择） */
    private String cancelDataPolicy;
    /** 监控告警通知 Webhook（企业微信机器人地址），为空时只写日志与页面展示 */
    private String alertWebhook;
    private Integer enabled;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
