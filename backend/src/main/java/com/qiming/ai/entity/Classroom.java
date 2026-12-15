package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("edu_classroom")
public class Classroom {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    /** 所属校区，为空表示各校区都可调度 */
    private Long campusId;
    private String name;
    private Integer capacity;
    private String location;
    private String status;
    private LocalDateTime createdAt;
}
