package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 平台操作审计日志：谁在什么时候改了什么，失败也留痕
 */
@Data
@TableName("sys_operation_log")
public class SysOperationLog {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long userId;
    private String userName;
    private String role;
    private String method;
    private String path;
    private String action;
    private String detail;
    private String ip;
    /** 业务返回码：0 成功，其它为失败 */
    private Integer status;
    private Long durationMs;
    private LocalDateTime createdAt;
}
