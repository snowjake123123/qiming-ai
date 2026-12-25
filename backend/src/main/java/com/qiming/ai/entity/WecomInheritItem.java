package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 企业微信客户/客户群继承明细
 */
@Data
@TableName("wecom_inherit_item")
public class WecomInheritItem {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long batchId;
    /** CUSTOMER 客户 / GROUP 客户群 */
    private String itemType;
    /** CUSTOMER 时为 external_userid，GROUP 时为 chat_id */
    private String targetId;
    private String title;
    private Long leadId;
    private Long contactId;
    /** WAITING / SUCCESS / REFUSED / FAILED */
    private String status;
    private LocalDateTime takeoverTime;
    private String failReason;
    private String rawJson;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
