package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 历史赠课补发明细：uk_backfill_ledger 保证一条台账只补一次。
 */
@Data
@TableName("edu_gift_backfill_item")
public class EduGiftBackfillItem {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long runId;
    private Long orgId;
    private Long orderId;
    private Long ledgerId;
    private Integer lessons;
    /** SUCCESS / SKIP / FAIL */
    private String status;
    private String message;
    private LocalDateTime createdAt;
}
