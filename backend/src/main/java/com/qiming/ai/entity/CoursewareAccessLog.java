package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 课件访问日志：一次授课播放一条，记录看到第几页、停留时长与设备
 */
@Data
@TableName("courseware_access_log")
public class CoursewareAccessLog {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long coursewareId;
    private Long versionId;
    private Long userId;
    private Integer pageNo;
    private Integer duration;
    private String ip;
    private String device;
    private LocalDateTime createdAt;
}
