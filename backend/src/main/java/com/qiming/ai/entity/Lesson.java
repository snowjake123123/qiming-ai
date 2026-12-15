package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDate;

@Data
@TableName("edu_lesson")
public class Lesson {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    /** 所属校区 */
    private Long campusId;
    /** 班级课次必填；1对1 课次为空 */
    private Long classId;
    /** 1对1 课次的学员，班级课次为空 */
    private Long studentId;
    private Long courseId;
    private String courseName;
    private String unitName;
    private LocalDate lessonDate;
    private String startTime;
    private String endTime;
    private Long teacherId;
    private Long roomId;
    private String status;
}
