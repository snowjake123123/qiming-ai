package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 企业微信接入中心：机构主企微主体（一个机构仅一个主 CorpID）
 */
@Data
@TableName("wecom_access_config")
public class WecomAccessConfig {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private String corpId;
    private String corpName;
    /** SELF 自营 / PROVIDER 服务商代管 */
    private String accessMode;
    /** WECOM 联合版 / STANDALONE 独立版 */
    private String mode;
    /** ACTIVE 已接入 / PENDING 待接入 / DISCONNECTED 已解除 */
    private String status;
    private Integer enabled;
    private Integer version;
    private LocalDateTime lastCheckAt;
    private String lastError;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
