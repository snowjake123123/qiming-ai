package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("wecom_message")
public class WecomMessage {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private String externalUserId;
    private String openKfId;
    private String direction;
    private String msgType;
    private String content;
    private String mediaPath;
    private String mediaId;
    private String fileName;
    private String msgId;
    private Integer autoReply;
    private LocalDateTime sendTime;
    private LocalDateTime createdAt;
}
