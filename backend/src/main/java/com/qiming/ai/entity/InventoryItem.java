package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 教具 / 物料档案：按校区建卡，库存只能通过出入库与调拨变化
 */
@Data
@TableName("inv_item")
public class InventoryItem {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long campusId;
    private String name;
    /** 教具 / 教材 / 耗材 / 礼品 等，前端下拉选择 */
    private String category;
    /** 个 / 套 / 箱 等计量单位 */
    private String unit;
    private Integer stock;
    /** 低于等于该值即视为低库存预警 */
    private Integer minStock;
    private String remark;
    /** 1 启用 / 0 已删除 */
    private Integer status;
    private LocalDateTime createdAt;
}
