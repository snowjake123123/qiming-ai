package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("sys_org")
public class Org {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String name;
    private String code;
    private String contactName;
    private String contactPhone;
    private String category;
    private String status;
    private LocalDateTime createdAt;
}
