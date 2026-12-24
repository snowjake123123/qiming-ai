package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 主动触达 H5 短链：随机 code 指到公开落地页，不暴露手机号等个人信息
 */
@Data
@TableName("mkt_outreach_link")
public class MktOutreachLink {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    /** 短链随机 code（也是 H5 路由 /o/{code} 的参数） */
    private String code;
    private Long campaignId;
    private Long attemptId;
    private Long leadId;
    private Long contactId;
    private LocalDateTime expiresAt;
    private Integer clickCount;
    private LocalDateTime lastClickAt;
    private LocalDateTime createdAt;
}
