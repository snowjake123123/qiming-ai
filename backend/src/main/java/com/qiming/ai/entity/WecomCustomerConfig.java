package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 企业微信「客户联系 / 群发」独立配置：
 * 与微信客服配置分开存储，避免客户联系 Secret / 回调 Token / EncodingAESKey 覆盖微信客服配置
 */
@Data
@TableName("wecom_customer_config")
public class WecomCustomerConfig {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    /** 接入方式：SELF 自营（机构独立客户联系配置）/ PROVIDER 服务商代管（复用 suite 配置与指令回调） */
    private String accessMode;
    /** 客户联系接口权限状态（测试 / 调用结果回写）：OK / NO_PERMISSION / ERROR 等 */
    private String permissionStatus;
    /** 员工客户联系使用范围状态：OK / EMPTY / NO_SCOPE 等 */
    private String scopeStatus;
    private String lastError;
    private String corpId;
    /** 企业微信「客户联系」Secret，不是自建应用 Secret */
    private String contactSecret;
    /** 客户联系回调 Token */
    private String token;
    /** 客户联系回调 EncodingAESKey */
    private String encodingAesKey;
    /** 自定义回调 URL，留空使用系统按公网前缀自动生成的 /api/wecom/customer-callback */
    private String callbackUrl;
    private Integer enabled;
    /** 加好友后是否自动发送欢迎语 */
    private Integer welcomeEnabled;
    private String welcomeText;
    /** 欢迎语中的 H5/资料链接（可选） */
    private String welcomeLink;
    private LocalDateTime lastSyncAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
