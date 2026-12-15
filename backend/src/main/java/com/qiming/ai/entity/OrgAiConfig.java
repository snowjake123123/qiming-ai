package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("org_ai_config")
public class OrgAiConfig {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private String baseUrl;
    private String apiKey;
    private String model;
    private Double temperature;
    private Integer maxTokens;
    private Integer enabled;
    private LocalDateTime updatedAt;
}
