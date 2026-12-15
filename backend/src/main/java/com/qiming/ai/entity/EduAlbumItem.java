package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 课堂照片 / 视频相册：老师上课时随手拍，课后一键分享给家长
 */
@Data
@TableName("edu_album_item")
public class EduAlbumItem {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long campusId;
    private Long classId;
    private Long lessonId;
    private Long studentId;
    /** PHOTO / VIDEO */
    private String type;
    private String url;
    private String title;
    /** 公开分享 token，家长免登录查看 */
    private String shareToken;
    private Long createdBy;
    private LocalDateTime createdAt;
}
