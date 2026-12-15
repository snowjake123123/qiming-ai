package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

@Data
@TableName("edu_checkin")
public class Checkin {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long studentId;
    private LocalDate checkinDate;
    private String type;
    private String mode;
    private Long quizId;
    private String quizTitle;
    private String quizJson;
    private String answersJson;
    private Integer durationSec;
    private Integer speakCount;
    private Integer score;
    private String errorWords;
    private String audioKey;
    private String imageKey;
    private Integer teacherScore;
    private Integer scoreEstimated;
    private String aiComment;
    private String commentStatus;
    private String teacherComment;
    private String shareToken;
    /** 语音识别转写文本 */
    private String transcript;
    /** 本次跟读的参考内容（教材核心词句） */
    private String expectedText;
    /** ASR 状态：DONE / FAILED / SKIPPED */
    private String asrStatus;
    private LocalDateTime createdAt;
}
