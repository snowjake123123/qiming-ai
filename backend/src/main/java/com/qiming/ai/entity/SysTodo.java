package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 统一待办：AI 转人工、低分回访、家长会跟进等，避免流程断在聊天或记录里
 */
@Data
@TableName("sys_todo")
public class SysTodo {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long campusId;
    private String type;
    private String title;
    private String content;
    private String refType;
    private Long refId;
    private Long assigneeId;
    private LocalDateTime dueAt;
    private String status;
    /** 到期提醒是否已处理，避免定时任务重复提醒 */
    private Integer overdueNotified;
    private LocalDateTime createdAt;
    private LocalDateTime doneAt;
    private Long doneBy;
}
