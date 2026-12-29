package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 课件版本：版本一旦生成不可修改内容，只能新增；原文件永不下发，只下发带水印的页图
 */
@Data
@TableName("courseware_version")
public class CoursewareVersion {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long coursewareId;
    private Integer versionNo;
    private Long parentVersionId;
    /** BASE 机构/平台基线 / PERSONAL 老师个人派生 */
    private String ownerType;
    /** BASE 时为 orgId（平台为 0），PERSONAL 时为老师 userId */
    private Long ownerId;
    /** DRAFT / REVIEW / APPROVED / REJECTED / ARCHIVED */
    private String status;
    /** 每页讲授备注、文字贴片等结构化内容 */
    private String contentJson;
    /** 逐页提取文本、内嵌音视频映射等扩展元数据 */
    private String metaJson;
    /** 乐观锁版本号：每次保存内容 / 页面结构递增，用于多人编辑冲突提示 */
    private Integer revision;
    /** 页图目录：orgId/coursewareId/versionId */
    private String dirRef;
    /** 原始文件名，仅记录不对外下载 */
    private String sourceName;
    private String note;
    private Integer pageCount;
    private Long createdBy;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    private LocalDateTime submittedAt;
    private LocalDateTime reviewedAt;
}
