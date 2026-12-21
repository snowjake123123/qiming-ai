package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

@Data
@TableName("mkt_content")
public class MktContent {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    /** 所属校区：各校区维护自己的内容工厂选题与发布队列 */
    private Long campusId;
    private String title;
    private String contentType;
    private String platform;
    private String script;
    private String status;
    private LocalDate publishDate;
    private String publishUrl;
    /** 克隆人视频成片地址（可选），入队后可直接在队列里预览 */
    private String videoUrl;
    private String coverUrl;
    private Integer views;
    private Integer likes;
    private LocalDateTime createdAt;
}
