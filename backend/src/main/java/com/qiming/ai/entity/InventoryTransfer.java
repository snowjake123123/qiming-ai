package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 多校区调拨单：建单只登记，发货时扣减调出校区库存，确认到货时增加调入校区库存
 */
@Data
@TableName("inv_transfer")
public class InventoryTransfer {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long fromCampusId;
    private Long toCampusId;
    private Long itemId;
    private Integer qty;
    /** PENDING 待发货 / SHIPPED 在途 / DONE 已到货 / CANCELED 已取消 */
    private String status;
    private String remark;
    private Long createdBy;
    private LocalDateTime createdAt;
    private LocalDateTime shippedAt;
    private LocalDateTime doneAt;
}
