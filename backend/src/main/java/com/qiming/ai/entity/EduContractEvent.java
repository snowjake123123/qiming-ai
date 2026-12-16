package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 合同操作日志：只增不改不删，用于合同详情时间线与合规审计。
 * 事件类型 CREATE / SUBMIT / SIGN / VOID / RESIGN / SUPPLEMENT / DELETE / EXPORT。
 */
@Data
@TableName("edu_contract_event")
public class EduContractEvent {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long contractId;
    private String familyNo;
    private String eventType;
    private String fromStatus;
    private String toStatus;
    private Long operatorId;
    private String operatorRole;
    private String reason;
    private String ip;
    /** 关键字段快照：金额 / 课时 / 版本 / 触发来源 */
    private String snapshotJson;
    private LocalDateTime createdAt;
}
