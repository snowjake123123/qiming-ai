package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 收费订单：报名 / 续费 / 零售，支持部分收款与退费
 */
@Data
@TableName("edu_order")
public class EduOrder {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    /** 所属校区 */
    private Long campusId;
    private String orderNo;
    private Long studentId;
    private Long courseId;
    private String courseName;
    /** ENROLL 报名 / RENEW 续费 / RETAIL 零售 */
    private String type;
    private Integer lessons;
    /** 应收 */
    private BigDecimal amount;
    private BigDecimal discount;
    /** 实收（毛额，退费不回写） */
    private BigDecimal paid;
    /** 累计已退金额：退费审批时原子累加，用于并发下防重复退款与剩余实收计算 */
    private BigDecimal refunded;
    private String payMethod;
    /** UNPAID / PARTIAL / PAID / REFUNDED / CANCELLED */
    private String status;
    private Long salesId;
    private String remark;
    /** 0 元单定价方式：NORMAL / GIFT 赠课 / WAIVER 全额减免 / PENDING_PRICING 待补录 */
    private String pricingMode;
    /** 赠课审批留痕：审批人、审批时间；系统迁移单审批人为 0 */
    private Long giftApprovedBy;
    private LocalDateTime giftApprovedAt;
    /** 赠课按标准价记成本：标准课时单价 × 课时数 */
    private BigDecimal standardUnitPrice;
    private BigDecimal giftCost;
    /** 定价说明（补录 / 转赠课 / 减免的留痕备注） */
    private String pricingNote;
    private LocalDateTime paidAt;
    private LocalDateTime createdAt;
}
