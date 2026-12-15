package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 图文课程：基于教材分析生成的互动内容，发布后家长端可见
 */
@Data
@TableName("edu_content_pack")
public class ContentPack {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long courseId;
    private Long materialId;
    private String unitName;
    private String title;
    private String intro;
    private String blocksJson;
    private String status;
    private LocalDateTime publishedAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
