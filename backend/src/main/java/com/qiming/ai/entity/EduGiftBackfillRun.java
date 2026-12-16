package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 历史赠课补发批次：一次执行一条，mode=DRY/EXEC，统计成功 / 跳过 / 失败数。
 */
@Data
@TableName("edu_gift_backfill_run")
public class EduGiftBackfillRun {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private String batchNo;
    private String mode;
    private Integer totalCount;
    private Integer successCount;
    private Integer skipCount;
    private Integer failCount;
    private Long operatorId;
    private String reason;
    private LocalDateTime createdAt;
}
