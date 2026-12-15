package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 出入库流水：每次库存变化都留 before / after，便于对账追溯
 */
@Data
@TableName("inv_record")
public class InventoryRecord {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long itemId;
    private Long campusId;
    /** IN 入库 / OUT 出库 / ADJUST 盘点 / TRANSFER_OUT 调出 / TRANSFER_IN 调入 */
    private String type;
    private Integer qty;
    private Integer beforeStock;
    private Integer afterStock;
    /** MANUAL 手工出入库 / TRANSFER 调拨单 */
    private String refType;
    private Long refId;
    private Long operatorId;
    private String remark;
    private LocalDateTime createdAt;
}
