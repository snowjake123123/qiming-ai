package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 学员错题本：课后测评与作业批改里的错题自动沉淀，同一道题重复出错累加次数
 */
@Data
@TableName("edu_wrong_question")
public class EduWrongQuestion {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long studentId;
    /** QUIZ 课后测评 / HOMEWORK 作业 */
    private String sourceType;
    /** 测评生成的是 quiz_id，作业是 homework_id */
    private Long sourceId;
    private String question;
    private String correctAnswer;
    private String studentAnswer;
    /** 知识点：测评取单元名，作业取学科，取不到时留空 */
    private String knowledgePoint;
    /** 题干 + 正确答案的摘要，用于同一道题的判重 */
    private String questionKey;
    private Integer wrongCount;
    private LocalDateTime lastWrongAt;
    /** 0 待复习 / 1 已掌握 */
    private Integer mastered;
    private LocalDateTime createdAt;
}
