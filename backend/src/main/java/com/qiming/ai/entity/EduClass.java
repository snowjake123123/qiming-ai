package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

@Data
@TableName("edu_class")
public class EduClass {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    /** 所属校区 */
    private Long campusId;
    private String name;
    private Long teacherId;
    private Long courseId;
    private String courseName;
    private String unitName;
    private String scheduleText;
    private Integer studentCount;
    /** 满班人数：满班率 = 在读人数 / 满班人数 */
    private Integer capacity;
    private Long roomId;
}
