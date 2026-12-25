package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("wecom_ai_bot_config")
public class WecomAiBotConfig {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Integer enabled;
    private String botId;
    private String botSecretEnc;
    private String botName;
    private String welcomeMessage;
    private String systemPrompt;
    private Long defaultCampusId;
    private String allowedRolesJson;
    private String toolPermissionsJson;
    private String groupPolicyJson;
    private String pushConfigJson;
    private String sopJson;
    private Integer dailyWriteLimit;
    private Integer confirmExpireMinutes;
    private String status;
    private LocalDateTime lastConnectedAt;
    private LocalDateTime lastHeartbeatAt;
    private String lastError;
    private String gatewayVersion;
    private Integer version;
    private Long createdBy;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
