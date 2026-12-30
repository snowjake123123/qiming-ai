package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 校区级支付单（微信支付 APIv3 / 支付宝）：一笔订单可以有多次支付尝试，
 * 换渠道会关闭旧单再建新单；SUCCESS 之后不再新建。
 */
@Data
@TableName("pay_order")
public class PayOrder {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    /** 收款校区；0 = 总部 */
    private Long campusId;
    /** 支付渠道：WECHAT（微信 APIv3）/ ALIPAY（支付宝）；历史数据为空按 WECHAT 处理 */
    private String provider;
    /** 下单时使用的校区商户号（支付宝为应用 AppID），回调 / 退款按此校验，禁止跨商户 */
    private String mchId;
    private Long orderId;
    /** 商户单号，全局唯一 */
    private String outTradeNo;
    /** 微信支付单号，回调成功后回填 */
    private String transactionId;
    /** JSAPI / H5 / NATIVE */
    private String channel;
    /** MP / H5 / PC */
    private String scene;
    private BigDecimal amount;
    /** 已退款金额（仅用于展示与对账辅助，支付单状态仍保持 SUCCESS） */
    private BigDecimal refunded;
    /** CREATED / PREPAID / SUCCESS / CLOSED / FAILED */
    private String status;
    private String prepayId;
    /** Native 二维码内容 */
    private String codeUrl;
    private String payerOpenid;
    private LocalDateTime paidAt;
    private LocalDateTime expireAt;
    /** TIMEOUT / USER_CANCEL / SEAT_RELEASE / MANUAL */
    private String closeReason;
    /** 回调原文（脱敏后保留 180 天） */
    private String rawNotify;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
