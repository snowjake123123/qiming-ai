package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 班期座位：FREE 可售 / LOCKED 订单锁定 / SOLD 已售 / DISABLED 停用。
 * 余位一律实时统计 FREE，不维护 enrolled_count 冗余字段，避免双写不一致。
 */
@Data
@TableName("edu_shop_seat")
public class EduShopSeat {
    public static final String STATUS_FREE = "FREE";
    public static final String STATUS_LOCKED = "LOCKED";
    public static final String STATUS_SOLD = "SOLD";
    public static final String STATUS_DISABLED = "DISABLED";

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long sessionId;
    /** A01 / B12 */
    private String seatNo;
    private Integer rowNo;
    private Integer colNo;
    private String status;
    private Long orderId;
    private Long studentId;
    /** 锁座到期时间：到点后条件更新可被他人抢占，定时任务也会释放 */
    private LocalDateTime lockExpireAt;
    private LocalDateTime updatedAt;
}
