package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 月结日志：锁定 / 解锁 / 重锁都留痕，解锁不删历史快照。
 */
@Data
@TableName("edu_month_close_log")
public class EduMonthCloseLog {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    @TableField("`month`")
    private String month;
    /** LOCK / UNLOCK / RELOCK */
    private String action;
    private Long operatorId;
    private String reason;
    private String snapshotJson;
    private LocalDateTime createdAt;
}
