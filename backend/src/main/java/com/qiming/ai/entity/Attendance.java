package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("edu_attendance")
public class Attendance {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long lessonId;
    private Long studentId;
    private String status;
    private Integer lateMinutes;
    private LocalDateTime checkedAt;
    /** 点名照片：复用文件上传接口返回的 url（key） */
    private String photoKey;
    /** 到校时间 */
    private LocalDateTime checkInTime;
    /** 签退时间 */
    private LocalDateTime checkOutTime;
}
