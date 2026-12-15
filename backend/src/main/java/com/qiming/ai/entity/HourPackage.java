package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

@Data
@TableName("edu_hour_package")
public class HourPackage {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long studentId;
    private Long courseId;
    private String name;
    private Integer totalHours;
    private Integer usedHours;
    private LocalDate expireDate;
    private String status;
    private Long orderId;
    private String remark;
    /** 到期提醒是否已发，1 表示已提醒家长，避免每天重复推送 */
    private Integer expireNotified;
    private LocalDateTime createdAt;
}
