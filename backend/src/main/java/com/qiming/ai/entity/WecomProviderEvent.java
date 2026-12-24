package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 服务商指令回调事件队列（先落库快速应答，再异步处理与失败重试）
 */
@Data
@TableName("wecom_provider_event")
public class WecomProviderEvent {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String eventKey;
    private String eventType;
    private String payload;
    /** PENDING / RETRY / DONE / FAILED */
    private String status;
    private Integer retryCount;
    private LocalDateTime nextRetryAt;
    private String error;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
