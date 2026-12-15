package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 电子发票：家长申请、校方开具，发票号与 PDF 由校方回填
 */
@Data
@TableName("edu_invoice")
public class EduInvoice {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long orderId;
    private Long studentId;
    /** 发票抬头 */
    private String title;
    /** 纳税人识别号 */
    private String taxNo;
    private BigDecimal amount;
    /** APPLIED 已申请 / ISSUED 已开具 / REJECTED 已驳回 */
    private String status;
    private String invoiceNo;
    private String pdfUrl;
    private String remark;
    private LocalDateTime appliedAt;
    private LocalDateTime issuedAt;
    private LocalDateTime createdAt;
}
