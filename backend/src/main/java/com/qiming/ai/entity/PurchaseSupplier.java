package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 采购供应商轻档案：机构内按名称去重，只记联系人 / 电话 / 备注
 */
@Data
@TableName("edu_purchase_supplier")
public class PurchaseSupplier {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private String name;
    private String contact;
    private String phone;
    private String remark;
    private LocalDateTime createdAt;
}
