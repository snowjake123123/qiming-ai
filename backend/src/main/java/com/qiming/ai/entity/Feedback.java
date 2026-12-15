package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

@Data
@TableName("edu_feedback")
public class Feedback {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long studentId;
    private Long lessonId;
    private LocalDate feedbackDate;
    private Long teacherId;
    private String rawNote;
    private String draftShort;
    private String draftLong;
    private String evidences;
    private String status;
    private LocalDateTime sentAt;
    private String shareToken;
    /** 家长首次打开分享链接的时间，为空表示未读 */
    private LocalDateTime viewedAt;
    private LocalDateTime createdAt;
}
