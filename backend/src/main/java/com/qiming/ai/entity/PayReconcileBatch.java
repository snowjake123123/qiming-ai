package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 日结对账批次（规格 1.3）：按「机构 + 账单日 + 账单类型」唯一，重复下载覆盖文件不改批次。
 */
@Data
@TableName("pay_reconcile_batch")
public class PayReconcileBatch {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    /** 对账校区；0 = 总部，批次按校区独立下载 / 关批 */
    private Long campusId;
    /** 该校区商户号 */
    private String mchId;
    private LocalDate billDate;
    /** ALL / SUCCESS / REFUND */
    private String billType;
    private Integer totalCount;
    private BigDecimal totalAmount;
    private Integer localCount;
    private Integer diffCount;
    /** DOWNLOADED / PARSED / CLOSED / FAILED */
    private String status;
    private String filePath;
    private LocalDateTime createdAt;
}
