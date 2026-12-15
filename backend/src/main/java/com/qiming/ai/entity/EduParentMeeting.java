package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 家长会 / 一对一面谈记录：主题、沟通内容与后续待办
 */
@Data
@TableName("edu_parent_meeting")
public class EduParentMeeting {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long campusId;
    private Long studentId;
    private Long classId;
    private LocalDate meetingDate;
    private String topic;
    private String content;
    private String actionItems;
    private Long teacherId;
    private Long createdBy;
    private LocalDateTime createdAt;
}
