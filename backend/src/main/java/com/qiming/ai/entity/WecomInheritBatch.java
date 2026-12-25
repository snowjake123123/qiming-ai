package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 企业微信客户/客户群继承批次
 */
@Data
@TableName("wecom_inherit_batch")
public class WecomInheritBatch {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    /** RESIGNED 离职继承 / ON_JOB 在职继承 */
    private String inheritType;
    private String handoverUserid;
    private Long handoverStaffId;
    private String handoverName;
    private String takeoverUserid;
    private Long takeoverStaffId;
    private String takeoverName;
    /** PROCESSING / DONE / PARTIAL / FAILED */
    private String status;
    private Integer customerTotal;
    private Integer customerSuccess;
    private Integer customerWaiting;
    private Integer customerRefused;
    private Integer customerFailed;
    private Integer groupTotal;
    private Integer groupSuccess;
    private Integer groupFailed;
    private Long createdBy;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
