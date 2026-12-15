package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 渠道扫码记录：家长打开渠道落地页即记一次，扫码人数可追溯
 */
@Data
@TableName("mkt_channel_scan")
public class MktChannelScan {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long channelId;
    private String code;
    /** 前端生成的扫码会话标识，用于同一家长重复刷新去重 */
    private String scanId;
    private String ip;
    private String userAgent;
    private Long convertedLeadId;
    private LocalDateTime createdAt;
}
