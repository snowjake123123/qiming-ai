package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("edu_lesson_plan")
public class LessonPlan {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long classId;
    private Long courseId;
    private String courseName;
    private String unitName;
    private Integer durationMin;
    private String objectives;
    private String steps;
    private String exercises;
    private String weakPoints;
    private String parentScript;
    private String status;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
