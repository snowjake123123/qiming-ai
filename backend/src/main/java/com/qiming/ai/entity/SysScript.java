package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 销售话术库：按场景沉淀可复用的家长沟通话术
 */
@Data
@TableName("sys_script")
public class SysScript {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    /** OPENING / PRICE / EFFECT / TIME / TRIAL / RENEWAL / OBJECTION / FOLLOW */
    private String category;
    private String title;
    private String content;
    private String tags;
    private String scene;
    private Integer useCount;
    private Integer enabled;
    private Long createdBy;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
