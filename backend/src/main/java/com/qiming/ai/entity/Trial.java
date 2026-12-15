package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

@Data
@TableName("edu_trial")
public class Trial {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    /** 所属校区：试听数据按校区隔离 */
    private Long campusId;
    /** 创建人：本人预约的试听始终可见 */
    private Long createdBy;
    private Long leadId;
    private String childName;
    private String phone;
    private Long courseId;
    private String courseName;
    private Long teacherId;
    private Long roomId;
    private LocalDate trialDate;
    private String startTime;
    private String endTime;
    private String status;
    private String feedback;
    private Long studentId;
    private LocalDateTime createdAt;
}
