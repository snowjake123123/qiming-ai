package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * AI 生成的交互测验：听写 / 句子填空 / 语音问答
 */
@Data
@TableName("edu_quiz")
public class Quiz {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long courseId;
    private Long materialId;
    private String unitName;
    private String type;
    private String title;
    private String questionsJson;
    private String status;
    private LocalDateTime publishedAt;
    private Long createdBy;
    private LocalDateTime createdAt;
}
