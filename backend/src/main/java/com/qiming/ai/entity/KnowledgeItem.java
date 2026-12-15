package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 机构知识库（FAQ）：企微 AI 自动回复会引用启用中的问答
 */
@Data
@TableName("ai_knowledge_item")
public class KnowledgeItem {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    /**
     * 分类：价格 / 试听 / 课程 / 师资 / 地址 / 其他
     */
    private String category;
    private String question;
    private String answer;
    /**
     * 1 启用（参与 AI 自动回复），0 停用
     */
    private Integer enabled;
    /**
     * 被自动回复命中的次数
     */
    private Integer hitCount;
    private Integer sortNo;
    private Long createdBy;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
