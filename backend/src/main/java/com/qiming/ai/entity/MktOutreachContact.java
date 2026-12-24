package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 主动触达联系人（按业务对象关联线索）：分层、顾虑、授权、退订与黑名单
 */
@Data
@TableName("mkt_outreach_contact")
public class MktOutreachContact {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    /** 业务对象类型：当前为 CRM_LEAD，后续可扩展加盟线索 / 招聘候选人 */
    private String subjectType;
    private Long subjectId;
    private Long leadId;
    private String name;
    private String phone;
    private String externalUserId;
    /** A / B / C */
    private String tier;
    /** 顾虑标签，逗号分隔：价格贵、师资担心、时间不合适、效果不确定 */
    private String concerns;
    /** UNKNOWN / GRANTED / DENIED */
    private String consentStatus;
    private String consentSource;
    private Integer optOut;
    private Integer blacklist;
    private String blacklistReason;
    private LocalDateTime lastContactAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
