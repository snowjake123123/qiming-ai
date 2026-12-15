package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 课程教材：拍照图片 / 电子版 PDF・TXT，AI 识别后的文字与分析结果
 */
@Data
@TableName("edu_material")
public class Material {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long courseId;
    private String name;
    private String type;
    private String fileUrl;
    private String ocrText;
    private String analysisJson;
    private String status;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
