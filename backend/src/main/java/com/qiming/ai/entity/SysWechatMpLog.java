package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 微信模板消息发送日志：成功失败都留痕，方便排查家长没收到的问题
 */
@Data
@TableName("sys_wechat_mp_log")
public class SysWechatMpLog {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long studentId;
    private String openid;
    private String templateId;
    private String title;
    private String content;
    /** SENT / FAILED */
    private String status;
    private String error;
    private Long createdBy;
    private LocalDateTime createdAt;
}
