package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 课时流水：每一次课时增减都留痕，用于家长对账与退费核减
 */
@Data
@TableName("edu_lesson_hour_log")
public class LessonHourLog {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long studentId;
    private Long lessonId;
    /** DEDUCT 消课 / GRANT 赠课 / RENEW 续报 / REFUND 退费扣减 / ADJUST 手工调整 / REVOKE 撤销 / EXPIRE 课包过期作废 */
    private String type;
    /** 正数增加，负数扣减 */
    private Integer hours;
    private Integer balanceAfter;
    private Long packageId;
    /** 关联订单：补发 / 退费等按订单核对课时时用 */
    private Long orderId;
    /** 来源类型：GIFT_LEDGER 表示历史赠课补发 */
    private String refType;
    private Long refId;
    private String remark;
    private Long operatorId;
    private LocalDateTime createdAt;
}
