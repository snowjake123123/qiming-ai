package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("mkt_gift")
public class MktGift {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    /** 所属校区：各校区可维护自己的礼品与体验课 */
    private Long campusId;
    private String name;
    private String type;
    private String valueText;
    private Integer stock;
    private String description;
    private String status;
    private LocalDateTime createdAt;
}
