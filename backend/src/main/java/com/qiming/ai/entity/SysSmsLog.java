package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 短信发送日志：成功失败都留痕，方便核对费用与排查家长没收到的问题
 */
@Data
@TableName("sys_sms_log")
public class SysSmsLog {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long studentId;
    private String phone;
    private String title;
    private String content;
    private String provider;
    /** SENT / FAILED / SKIPPED */
    private String status;
    private String error;
    private LocalDateTime createdAt;
}
