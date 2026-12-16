package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;

/**
 * 商城班期（可售单元）：一个班级可以有多个班期（春季 / 暑期），
 * 不改现有班级表，班期只承载「售卖时间、价格、座位模式与可售状态」。
 */
@Data
@TableName("edu_shop_session")
public class EduShopSession {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long campusId;
    private Long classId;
    private Long courseId;
    /** 例：2026 春季 · 周三 18:30 */
    private String name;
    private LocalDate startDate;
    private LocalDate endDate;
    /** 1-7，循环班用 */
    private Integer weekday;
    private LocalTime startTime;
    private LocalTime endTime;
    /** 座位总数：选座模式按它批量生成座位，不选座模式按它校验余位 */
    private Integer capacity;
    private BigDecimal price;
    /** SEAT 选座 / FREE 不选座 */
    private String seatMode;
    /** ON / OFF */
    private String saleStatus;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
