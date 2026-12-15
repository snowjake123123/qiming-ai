package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

@Data
@TableName("edu_assessment")
public class Assessment {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long studentId;
    private LocalDate assessDate;
    private String scores;
    private Integer total;
    private String level;
    private String aiReview;
    private String suggestions;
    private String status;
    private LocalDateTime createdAt;
}
