package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 月结：锁定已结束自然月的财务快照，锁定后报表读快照，退费改走调整期。
 */
@Data
@TableName("edu_month_close")
public class EduMonthClose {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    @TableField("`month`")
    private String month;
    /** LOCKED / OPEN */
    private String status;
    private BigDecimal grossReceived;
    private BigDecimal refunded;
    private BigDecimal netReceived;
    private Integer orderCount;
    private String snapshotJson;
    private Long lockedBy;
    private LocalDateTime lockedAt;
    private String unlockReason;
    private Long unlockedBy;
    private LocalDateTime unlockedAt;
    private Integer relockCount;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
