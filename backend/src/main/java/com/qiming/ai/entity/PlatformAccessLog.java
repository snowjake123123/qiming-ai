package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 平台管理员代企业登录留痕：谁、什么时候、因为什么进入哪家企业
 */
@Data
@TableName("platform_access_log")
public class PlatformAccessLog {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long adminId;
    private String adminName;
    /** 进入事由，必填且不少于 5 个字 */
    private String reason;
    private String ip;
    private LocalDateTime createdAt;
}
