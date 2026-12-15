package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

@Data
@TableName("crm_renewal")
public class Renewal {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long studentId;
    private String riskLevel;
    private Integer remainingLessons;
    private Integer daysLeft;
    private String reason;
    private String suggestion;
    private Long ownerId;
    private String status;
    private LocalDate dueDate;
    private Integer doneLessons;
    private Long orderId;
    private LocalDateTime createdAt;
}
