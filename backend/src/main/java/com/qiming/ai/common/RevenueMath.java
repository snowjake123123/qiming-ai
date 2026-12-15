package com.qiming.ai.common;

import com.qiming.ai.entity.EduOrder;

import java.math.BigDecimal;

/**
 * 营收口径统一入口：三端（PC 报表 / 移动报表 / 收费单）都按「毛实收 − 退费」计算净营收。
 * <p>
 * 退款额优先取已完成退费单的累计金额；历史整单退费没有退费单的，按订单实收兜底，
 * 保证退款额不会因为缺单据而凭空消失。
 */
public final class RevenueMath {

    private RevenueMath() {
    }

    public static BigDecimal nz(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    /**
     * 订单退款额：有退费单按退费单累计，否则整单退费的历史单按实收兜底
     */
    public static BigDecimal refundedOf(EduOrder order, BigDecimal recorded) {
        BigDecimal refunded = nz(recorded);
        if (refunded.signum() > 0) {
            return refunded;
        }
        return order != null && "REFUNDED".equals(order.getStatus())
                ? nz(order.getPaid()) : BigDecimal.ZERO;
    }

    /**
     * 订单净实收 = 实收 − 退款，最小为 0
     */
    public static BigDecimal receivedOf(EduOrder order, BigDecimal recorded) {
        return nz(order == null ? BigDecimal.ZERO : order.getPaid())
                .subtract(refundedOf(order, recorded))
                .max(BigDecimal.ZERO);
    }
}
