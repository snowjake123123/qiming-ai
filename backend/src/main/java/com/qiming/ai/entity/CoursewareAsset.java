package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 课件素材库：图片 / 音频 / 视频，按机构隔离，平台公共素材 orgId=0 对所有机构可见。
 */
@Data
@TableName("courseware_asset")
public class CoursewareAsset {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long coursewareId;
    private String name;
    /** image / audio / video */
    private String type;
    private String mime;
    private Long size;
    /** 相对 uploads/courseware-assets 的存储路径 */
    private String storagePath;
    private Long createdBy;
    private LocalDateTime createdAt;
}
