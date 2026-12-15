package com.qiming.ai.common;

import com.qiming.ai.entity.EduOrder;
import com.qiming.ai.entity.EduRefund;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.YearMonth;

/**
 * 营收口径统一入口：三端（PC 报表 / 移动报表 / 收费单）都按「毛实收 − 退费」计算净营收。
 * <p>
 * 退款额优先取已完成退费单的累计金额；历史整单退费没有退费单的，按订单实收兜底，
 * 保证退款额不会因为缺单据而凭空消失。
 * <p>
 * 月结上线后退费按「归属期」归集：业务归属月 = 订单创建月，锁定月之后的退费进入调整期，
 * 不再回改历史月。聚合方通过 {@link #entryMonthOf(EduRefund)} 取入账月。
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

    /** 时间所在自然月（yyyy-MM） */
    public static String monthOf(LocalDateTime time) {
        return YearMonth.from(time == null ? LocalDateTime.now() : time).toString();
    }

    /**
     * 退费入账月：正常单 = 业务归属月；调整期单 = 发生月。
     * 历史数据没有归属字段时回落到订单创建月，保证旧账也能归集。
     */
    public static String entryMonthOf(EduRefund refund) {
        if (refund == null) {
            return monthOf(null);
        }
        if (refund.getEntryMonth() != null && !refund.getEntryMonth().isBlank()) {
            return refund.getEntryMonth();
        }
        if (refund.getSourceMonth() != null && !refund.getSourceMonth().isBlank()) {
            return refund.getSourceMonth();
        }
        return monthOf(refund.getReviewedAt() == null ? refund.getCreatedAt() : refund.getReviewedAt());
    }

    /** 退费是否计入指定月份区间（含边界，yyyy-MM） */
    public static boolean countedIn(EduRefund refund, String fromMonth, String toMonth) {
        String month = entryMonthOf(refund);
        return (fromMonth == null || month.compareTo(fromMonth) >= 0)
                && (toMonth == null || month.compareTo(toMonth) <= 0);
    }
}
