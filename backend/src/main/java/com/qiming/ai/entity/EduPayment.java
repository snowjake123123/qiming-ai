package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 支付单：一张收费订单可以发起多笔支付（微信 / 支付宝 / 线下 / 模拟），
 * out_trade_no 唯一，回调与模拟支付都按它做幂等。
 */
@Data
@TableName("edu_payment")
public class EduPayment {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long orderId;
    private Long studentId;
    /** WECHAT 微信 / ALIPAY 支付宝 / OFFLINE 线下收款 */
    private String channel;
    private BigDecimal amount;
    /** PENDING 待支付 / PAID 已支付 / FAILED 失败 / REFUNDED 已退款 */
    private String status;
    private String outTradeNo;
    /** 第三方交易号（微信 transaction_id / 支付宝 trade_no） */
    private String tradeNo;
    /** NATIVE 扫码 / H5 手机网站 / OFFLINE 线下 / MOCK 模拟 */
    private String payType;
    /** 下单返回的预支付信息：code_url、h5 跳转地址等 */
    private String prepayInfo;
    private String remark;
    private LocalDateTime paidAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
