package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 线索自动接入配置：每个平台一条，ruleCode 生成对外 Webhook 地址
 */
@Data
@TableName("lead_source_config")
public class LeadSourceConfig {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private String name;
    /** FEIYU / DOUYIN / BAIDU / TENCENT / WEBSITE / CUSTOM */
    private String platform;
    private String ruleCode;
    private String token;
    /** PUBLIC 公海 / PRIVATE 指定顾问私海 */
    private String importPool;
    private Long ownerId;
    private String defaultSource;
    private String channelCode;
    /** JSON：字段映射，如 {"name":"联系人","phone":"手机号"} */
    private String fieldMapping;
    private String remark;
    /** 接收侧 IP 白名单：逗号分隔，支持 10.0.0.* 通配 */
    private String ipWhitelist;
    /** 每分钟最大接收次数，0 表示不限 */
    private Integer rateLimitPerMin;
    /** 推送签名密钥，为空则不做签名校验 */
    private String signSecret;
    /** 1 开启签名校验，0 关闭 */
    private Integer requireSign;
    private Integer enabled;
    private Integer receivedCount;
    private LocalDateTime lastReceiveAt;
    private String lastResult;
    private String lastMessage;
    private LocalDateTime createdAt;
}
