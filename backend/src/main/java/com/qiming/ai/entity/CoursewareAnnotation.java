package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 授课批注层：老师自己的画笔圈画记录，按版本 + 用户隔离保存，不改动原课件与基线。
 */
@Data
@TableName("courseware_annotation")
public class CoursewareAnnotation {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long coursewareId;
    private Long versionId;
    private Long userId;
    /** JSON：{ "1": [ { color,size,erase,points:[[x,y]...] } ] } */
    private String pagesJson;
    private LocalDateTime updatedAt;
}
