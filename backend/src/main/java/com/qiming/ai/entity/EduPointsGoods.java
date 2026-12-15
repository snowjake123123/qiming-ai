package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 积分礼品：GIFT 实物礼品兑换后减库存，LESSON 兑换后给学员加 1 节赠送课时
 */
@Data
@TableName("edu_points_goods")
public class EduPointsGoods {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private String name;
    /** 兑换所需积分 */
    private Integer points;
    /** 可兑换数量，兑换一次减 1 */
    private Integer stock;
    /** GIFT 礼品 / LESSON 赠送课时 */
    private String type;
    /** ON 在售 / OFF 下架 */
    private String status;
    private LocalDateTime createdAt;
}
