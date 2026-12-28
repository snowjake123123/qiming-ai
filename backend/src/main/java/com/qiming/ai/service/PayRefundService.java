package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.CampusContext;
import com.qiming.ai.common.LoginUser;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.EduOrder;
import com.qiming.ai.entity.EduPayment;
import com.qiming.ai.entity.EduRefund;
import com.qiming.ai.entity.PayOrder;
import com.qiming.ai.entity.PayRefund;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.EduOrderMapper;
import com.qiming.ai.mapper.EduPaymentMapper;
import com.qiming.ai.mapper.EduRefundMapper;
import com.qiming.ai.mapper.PayOrderMapper;
import com.qiming.ai.mapper.PayRefundMapper;
import com.qiming.ai.mapper.SysUserMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * 微信退款 + 退款回调（规格 1.4.3 / 1.4.4）。
 *
 * <p>核心是「退款异步化」：审批通过只锁单（edu_refund=APPROVED），
 * 课时回收、合同 VOID / 补充协议、座位释放全部在退款成功回调里执行；
 * 退款失败（余额不足 / CLOSED / ABNORMAL）不回收课时、不动合同，只置 FAILED 并生成待办，可重试。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PayRefundService {

    public static final String STATUS_CREATED = "CREATED";
    public static final String STATUS_PROCESSING = "PROCESSING";
    public static final String STATUS_SUCCESS = "SUCCESS";
    public static final String STATUS_FAILED = "FAILED";

    private final PayRefundMapper payRefundMapper;
    private final PayOrderMapper payOrderMapper;
    private final EduRefundMapper refundMapper;
    private final EduOrderMapper orderMapper;
    private final EduPaymentMapper paymentMapper;
    private final SysUserMapper userMapper;
    private final PayConfigService payConfigService;
    private final AlipayConfigService alipayConfigService;
    private final WechatPayV3Client client;
    private final AlipayClient alipayClient;
    private final org.springframework.transaction.PlatformTransactionManager txManager;
    private final EnrollmentService enrollmentService;
    private final ContractService contractService;
    private final ShopSeatService shopSeatService;
    private final PromotionService promotionService;
    private final InvoiceService invoiceService;
    private final TodoService todoService;
    private final PayAlertService payAlertService;
    private final MessageService messageService;
    private final ObjectMapper objectMapper;

    /** 执行退款所需的退费单校验结果 */
    public record RefundPlan(EduRefund refund, EduOrder order, PayOrder payOrder, BigDecimal amount, int lessons) {
    }

    // ==================== 发起退款 ====================

    /**
     * 发起退款（审批通过后由控制器触发，内部也可手工重试）。
     * 幂等：uk_refund_id 保证一笔退费只生成一张退款单；已 SUCCESS 直接返回既有结果。
     */
    public Map<String, Object> execute(Long refundId) {
        RefundPlan plan = plan(refundId);
        PayRefund existing = payRefundMapper.selectOne(new LambdaQueryWrapper<PayRefund>()
                .eq(PayRefund::getRefundId, refundId).last("limit 1"));
        if (existing != null && STATUS_SUCCESS.equals(existing.getStatus())) {
            return view(existing);
        }
        if (existing != null && STATUS_PROCESSING.equals(existing.getStatus())) {
            return view(existing);
        }
        boolean alipay = PayOrderService.PROVIDER_ALIPAY.equals(PayOrderService.providerOf(plan.payOrder()));
        PayConfigService.PayConfig cfg = alipay ? null
                : payConfigService.config(plan.order().getOrgId(), plan.payOrder().getCampusId());
        AlipayConfigService.AlipayConfig acfg = alipay
                ? alipayConfigService.config(plan.order().getOrgId(), plan.payOrder().getCampusId()) : null;
        if (alipay) {
            if (!acfg.payReady()) {
                throw new BizException(400, "PAY_DISABLED 该校区支付宝在线退款未开通，请走线下退款登记");
            }
            // 退款必须用原支付单所属支付宝应用，禁止跨应用退款
            if (plan.payOrder().getMchId() != null && !plan.payOrder().getMchId().isBlank()
                    && !plan.payOrder().getMchId().equals(acfg.appId())) {
                throw new BizException(400, "禁止跨应用退款：原支付应用 AppID 与当前校区支付宝配置不一致");
            }
        } else {
            if (!cfg.ready() && !cfg.mockEnabled()) {
                throw new BizException(400, "PAY_DISABLED 该校区在线退款未开通，请走线下退款登记");
            }
            // 退款必须用原支付单所属商户配置，禁止跨商户退款
            if (plan.payOrder().getMchId() != null && !plan.payOrder().getMchId().isBlank()
                    && !plan.payOrder().getMchId().equals(cfg.mchId())) {
                throw new BizException(400, "禁止跨商户退款：原支付商户号与当前校区商户配置不一致");
            }
        }
        PayRefund payRefund = existing;
        if (payRefund == null) {
            payRefund = new PayRefund();
            payRefund.setOrgId(plan.order().getOrgId());
            payRefund.setCampusId(plan.payOrder().getCampusId());
            String defaultMerchant = alipay ? acfg.appId() : cfg.mchId();
            payRefund.setMchId(plan.payOrder().getMchId() == null || plan.payOrder().getMchId().isBlank()
                    ? defaultMerchant : plan.payOrder().getMchId());
            payRefund.setRefundId(refundId);
            payRefund.setPayOrderId(plan.payOrder().getId());
            payRefund.setOutRefundNo(nextOutRefundNo());
            payRefund.setAmount(plan.amount());
            payRefund.setStatus(STATUS_CREATED);
            payRefund.setCreatedAt(LocalDateTime.now());
            payRefund.setUpdatedAt(LocalDateTime.now());
            payRefundMapper.insert(payRefund);
        } else {
            // 失败重试：复用同一 out_refund_no，渠道侧同一单号重试是幂等的
            payRefundMapper.update(null, new LambdaUpdateWrapper<PayRefund>()
                    .eq(PayRefund::getId, payRefund.getId())
                    .eq(PayRefund::getStatus, STATUS_FAILED)
                    .set(PayRefund::getStatus, STATUS_CREATED)
                    .set(PayRefund::getFailReason, null)
                    .set(PayRefund::getUpdatedAt, LocalDateTime.now()));
        }
        if (alipay) {
            // 支付宝退款同步返回：code=10000 即视为退款成功，直接落成功并执行退款回滚业务
            try {
                alipayClient.refund(acfg, plan.payOrder().getOutTradeNo(), payRefund.getOutRefundNo(),
                        plan.amount(), plan.payOrder().getAmount(), plan.refund().getReason());
            } catch (AlipayClient.AlipayApiException e) {
                markFailed(payRefund, "退款申请失败：" + e.getMessage());
                throw new BizException(400, "退款申请失败：" + e.getMessage());
            }
            final Long payRefundId = payRefund.getId();
            new org.springframework.transaction.support.TransactionTemplate(txManager).executeWithoutResult(status -> {
                payRefundMapper.update(null, new LambdaUpdateWrapper<PayRefund>()
                        .eq(PayRefund::getId, payRefundId)
                        .set(PayRefund::getStatus, STATUS_SUCCESS)
                        .set(PayRefund::getSuccessAt, LocalDateTime.now())
                        .set(PayRefund::getUpdatedAt, LocalDateTime.now()));
                refundMapper.update(null, new LambdaUpdateWrapper<EduRefund>()
                        .eq(EduRefund::getId, refundId)
                        .set(EduRefund::getStatus, "PROCESSING")
                        .set(EduRefund::getRefundChannel, "ALIPAY"));
                applyRefundSuccess(payRefundMapper.selectById(payRefundId));
            });
            return view(payRefundMapper.selectById(payRefundId));
        }
        try {
            WechatPayV3Client.RefundResult result = client.refund(cfg, plan.payOrder().getOutTradeNo(),
                    payRefund.getOutRefundNo(), plan.amount(), plan.payOrder().getAmount(),
                    plan.refund().getReason(), cfg.refundNotifyUrl());
            payRefundMapper.update(null, new LambdaUpdateWrapper<PayRefund>()
                    .eq(PayRefund::getId, payRefund.getId())
                    .set(PayRefund::getStatus, STATUS_PROCESSING)
                    .set(PayRefund::getRefundIdWx, result.refundIdWx())
                    .set(PayRefund::getUpdatedAt, LocalDateTime.now()));
            refundMapper.update(null, new LambdaUpdateWrapper<EduRefund>()
                    .eq(EduRefund::getId, refundId)
                    .set(EduRefund::getStatus, "PROCESSING")
                    .set(EduRefund::getRefundChannel, "WECHAT"));
        } catch (WechatPayV3Client.PayApiException e) {
            markFailed(payRefund, "退款申请失败：" + e.getMessage());
            throw new BizException(400, "退款申请失败：" + e.getMessage());
        }
        return view(payRefundMapper.selectById(payRefund.getId()));
    }

    /**
     * 组装并校验退款要素：退费单必须 APPROVED / FAILED（重试）或 PROCESSING（幂等），
     * 支付单必须 SUCCESS，累计退款不能超过原支付金额。
     */
    public RefundPlan plan(Long refundId) {
        EduRefund refund = refundId == null ? null : refundMapper.selectById(refundId);
        if (refund == null) {
            throw new BizException(404, "退费申请不存在");
        }
        if (!List.of("APPROVED", "FAILED", "PROCESSING").contains(refund.getStatus())) {
            throw new BizException(400, "退费单当前状态（" + refund.getStatus() + "）不能发起线上退款");
        }
        EduOrder order = orderMapper.selectOne(new LambdaQueryWrapper<EduOrder>()
                .eq(EduOrder::getId, refund.getOrderId())
                .eq(EduOrder::getOrgId, refund.getOrgId())
                .last("for update"));
        if (order == null) {
            throw new BizException(404, "退费单关联订单不存在");
        }
        PayOrder payOrder = payOrderMapper.selectOne(new LambdaQueryWrapper<PayOrder>()
                .eq(PayOrder::getOrgId, refund.getOrgId())
                .eq(PayOrder::getOrderId, order.getId())
                .eq(PayOrder::getStatus, PayOrderService.STATUS_SUCCESS)
                .orderByDesc(PayOrder::getId).last("limit 1"));
        if (payOrder == null) {
            throw new BizException(400, "该订单没有成功的线上支付记录（微信/支付宝），不能原路退回，请走线下退款登记");
        }
        BigDecimal amount = EnrollmentService.nz(refund.getApprovedAmount() == null
                ? refund.getAmount() : refund.getApprovedAmount());
        if (amount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new BizException(400, "退款金额必须大于 0");
        }
        BigDecimal already = payRefundMapper.selectList(new LambdaQueryWrapper<PayRefund>()
                        .eq(PayRefund::getPayOrderId, payOrder.getId())
                        .in(PayRefund::getStatus, List.of(STATUS_PROCESSING, STATUS_SUCCESS)))
                .stream().map(item -> EnrollmentService.nz(item.getAmount()))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (amount.add(already).compareTo(EnrollmentService.nz(payOrder.getAmount())) > 0) {
            throw new BizException(400, "退款金额超过原支付金额可退余额（已发起 "
                    + already.setScale(2, RoundingMode.HALF_UP).toPlainString() + " 元）");
        }
        int lessons = refund.getLessons() == null ? 0 : refund.getLessons();
        return new RefundPlan(refund, order, payOrder, amount, lessons);
    }

    // ==================== 退款回调 ====================

    /**
     * 退款回调（已验签解密）：SUCCESS 执行异步业务回滚，CLOSED / ABNORMAL 只置失败并生成待办。
     */
    @Transactional
    public void handleNotify(PayConfigService.PayConfig cfg, String plainJson, JsonNode json) {
        String outRefundNo = json.path("out_refund_no").asText("");
        String refundStatus = json.path("refund_status").asText("");
        String refundIdWx = json.path("refund_id").asText(null);
        PayRefund payRefund = payRefundMapper.selectOne(new LambdaQueryWrapper<PayRefund>()
                .eq(PayRefund::getOutRefundNo, outRefundNo).last("limit 1"));
        if (payRefund == null) {
            log.error("refund notify unknown out_refund_no={}", outRefundNo);
            return;
        }
        // 回调商户号必须与该退款单原商户一致
        String mchId = json.path("mchid").asText("");
        if (!mchId.isBlank() && payRefund.getMchId() != null && !payRefund.getMchId().isBlank()
                && !mchId.equals(payRefund.getMchId())) {
            throw new BizException(400, "退款回调商户号与退款单原商户不一致，已拒绝");
        }
        if (!mchId.isBlank() && cfg.mchId() != null && !cfg.mchId().isBlank() && !mchId.equals(cfg.mchId())) {
            throw new BizException(400, "退款回调商户号与校区配置不一致，已拒绝");
        }
        if (STATUS_SUCCESS.equals(payRefund.getStatus())) {
            return;
        }
        if ("SUCCESS".equalsIgnoreCase(refundStatus)) {
            int rows = payRefundMapper.update(null, new LambdaUpdateWrapper<PayRefund>()
                    .eq(PayRefund::getId, payRefund.getId())
                    .eq(PayRefund::getStatus, STATUS_PROCESSING)
                    .set(PayRefund::getStatus, STATUS_SUCCESS)
                    .set(PayRefund::getRefundIdWx, refundIdWx)
                    .set(PayRefund::getSuccessAt, LocalDateTime.now())
                    .set(PayRefund::getUpdatedAt, LocalDateTime.now())
                    .set(PayRefund::getRawNotify, clip(plainJson, 8000)));
            if (rows == 0) {
                PayRefund fresh = payRefundMapper.selectById(payRefund.getId());
                if (fresh != null && STATUS_SUCCESS.equals(fresh.getStatus())) {
                    // 重复回调：直接成功，业务不重复执行
                    return;
                }
                throw new BizException(500, "退款单状态已变化，请稍后重试");
            }
            applyRefundSuccess(payRefundMapper.selectById(payRefund.getId()));
            return;
        }
        markFailed(payRefund, "退款未成功：" + refundStatus + (json.path("user_received_account").asText("").isBlank()
                ? "" : "，入账账户 " + json.path("user_received_account").asText("")));
    }

    /**
     * mock：模拟微信退款结果回调（仅本地 mock 开关打开时可用）
     */
    @Transactional
    public Map<String, Object> mockNotify(String outRefundNo, boolean success, String failReason) {
        PayRefund payRefund = payRefundMapper.selectOne(new LambdaQueryWrapper<PayRefund>()
                .eq(PayRefund::getOutRefundNo, outRefundNo).last("limit 1"));
        if (payRefund == null) {
            throw new BizException(404, "退款单不存在");
        }
        if (success) {
            int rows = payRefundMapper.update(null, new LambdaUpdateWrapper<PayRefund>()
                    .eq(PayRefund::getId, payRefund.getId())
                    .eq(PayRefund::getStatus, STATUS_PROCESSING)
                    .set(PayRefund::getStatus, STATUS_SUCCESS)
                    .set(PayRefund::getSuccessAt, LocalDateTime.now())
                    .set(PayRefund::getUpdatedAt, LocalDateTime.now()));
            if (rows > 0) {
                applyRefundSuccess(payRefundMapper.selectById(payRefund.getId()));
            }
        } else {
            markFailed(payRefund, failReason == null || failReason.isBlank()
                    ? "模拟退款失败：基本账户余额不足" : failReason);
        }
        return view(payRefundMapper.selectById(payRefund.getId()));
    }

    /**
     * 退款成功：同一事务执行业务回滚（订单退款累计、课时回收、合同、座位、发票、优惠）。
     * 幂等：edu_refund 已是 DONE 直接返回。
     */
    @Transactional
    public void applyRefundSuccess(PayRefund payRefund) {
        EduRefund refund = refundMapper.selectById(payRefund.getRefundId());
        if (refund == null) {
            throw new BizException(404, "退费申请不存在：" + payRefund.getRefundId());
        }
        withSystem(payRefund.getOrgId(), () -> {
            EduRefund fresh = refundMapper.selectById(payRefund.getRefundId());
            if (fresh != null && "DONE".equals(fresh.getStatus())) {
                return null;
            }
            EduOrder order = orderMapper.selectOne(new LambdaQueryWrapper<EduOrder>()
                    .eq(EduOrder::getId, refund.getOrderId())
                    .eq(EduOrder::getOrgId, payRefund.getOrgId())
                    .last("for update"));
            if (order == null) {
                throw new BizException(404, "退费单关联订单不存在");
            }
            BigDecimal amount = EnrollmentService.nz(payRefund.getAmount());
            int lessons = refund.getLessons() == null ? 0 : refund.getLessons();
            BigDecimal refundedBefore = EnrollmentService.nz(order.getRefunded());
            // 原子累加：与线下退费同一口径，并发重复回调只累加一次
            orderMapper.update(null, new LambdaUpdateWrapper<EduOrder>()
                    .eq(EduOrder::getId, order.getId())
                    .eq(EduOrder::getOrgId, order.getOrgId())
                    .setSql("refunded = COALESCE(refunded, 0) + " + amount.toPlainString()));
            BigDecimal cumulative = refundedBefore.add(amount);
            order.setRefunded(cumulative);
            // 退费单收口：DONE + 退款时间 / 渠道（微信或支付宝）/ 渠道退款单号
            PayOrder paidBy = payOrderMapper.selectById(payRefund.getPayOrderId());
            String refundChannel = paidBy != null
                    && PayOrderService.PROVIDER_ALIPAY.equals(PayOrderService.providerOf(paidBy)) ? "ALIPAY" : "WECHAT";
            refundMapper.update(null, new LambdaUpdateWrapper<EduRefund>()
                    .eq(EduRefund::getId, refund.getId())
                    .set(EduRefund::getStatus, "DONE")
                    .set(EduRefund::getRefundTime, LocalDateTime.now())
                    .set(EduRefund::getRefundChannel, refundChannel)
                    .set(EduRefund::getRefundNo, payRefund.getRefundIdWx() == null
                            ? payRefund.getOutRefundNo() : payRefund.getRefundIdWx()));
            enrollmentService.executeRefund(order, lessons, amount, cumulative, refund.getReason());
            EduOrder latest = orderMapper.selectById(order.getId());
            if (latest != null && "REFUNDED".equals(latest.getStatus())) {
                // 整单退：支付单退款、优惠回滚、发票红冲、合同作废、座位释放（可配置）
                paymentMapper.update(null, new LambdaUpdateWrapper<EduPayment>()
                        .eq(EduPayment::getOrderId, order.getId())
                        .eq(EduPayment::getStatus, "PAID")
                        .set(EduPayment::getStatus, "REFUNDED")
                        .set(EduPayment::getUpdatedAt, LocalDateTime.now()));
                promotionService.revokeApply(latest.getOrgId(), latest.getId());
                invoiceService.voidByOrder(latest.getOrgId(), latest.getId(), "订单整单退费，发票红冲");
                contractService.voidByOrder(latest.getOrgId(), latest.getId(), "整单退款成功，主合同作废");
                if (shopSeatService.config(latest.getOrgId()).releaseSeatOnRefund()) {
                    shopSeatService.releaseByOrder(latest.getId(), "整单退款成功释放座位");
                }
            } else if (latest != null) {
                // 部分退：主合同继续有效，生成补充协议并提交家长签署
                contractService.createSupplement(latest.getId(),
                        "部分退费 " + amount.setScale(2, RoundingMode.HALF_UP).toPlainString()
                                + " 元、退 " + lessons + " 课时", "REFUND");
            }
            todoService.closePendingByRef(payRefund.getOrgId(), "PAY_REFUND_FAILED", "REFUND",
                    refund.getId(), UserContext.userId());
            Map<String, String> vars = new LinkedHashMap<>();
            vars.put("refundAmount", amount.setScale(2, RoundingMode.HALF_UP).toPlainString());
            vars.put("refundDate", LocalDate.now().toString());
            vars.put("remainAmount", EnrollmentService.nz(latest == null ? null : latest.getAmount())
                    .subtract(EnrollmentService.nz(latest == null ? null : latest.getRefunded()))
                    .max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP).toPlainString());
            messageService.sendToStudent("REFUND_DONE", refund.getStudentId(), "REFUND", refund.getId(), vars);
            log.info("refund success applied refundId={} order={} amount={}", refund.getId(),
                    order.getId(), amount);
            return null;
        });
    }

    /**
     * 退款失败：不改订单 / 课时 / 合同，只置 FAILED 并生成「退款失败待处理」待办，可重试
     */
    private void markFailed(PayRefund payRefund, String reason) {
        LocalDateTime now = LocalDateTime.now();
        payRefundMapper.update(null, new LambdaUpdateWrapper<PayRefund>()
                .eq(PayRefund::getId, payRefund.getId())
                .in(PayRefund::getStatus, List.of(STATUS_CREATED, STATUS_PROCESSING))
                .set(PayRefund::getStatus, STATUS_FAILED)
                .set(PayRefund::getFailReason, clip(reason, 128))
                .set(PayRefund::getUpdatedAt, now));
        refundMapper.update(null, new LambdaUpdateWrapper<EduRefund>()
                .eq(EduRefund::getId, payRefund.getRefundId())
                .set(EduRefund::getStatus, "FAILED"));
        EduRefund refund = refundMapper.selectById(payRefund.getRefundId());
        todoService.createIfAbsent(payRefund.getOrgId(), null, "PAY_REFUND_FAILED",
                "退款失败待处理：" + (refund == null ? payRefund.getOutRefundNo() : refund.getOrderNo()),
                "退款单 " + payRefund.getOutRefundNo() + " 失败：" + reason
                        + "。课时与合同均未变更，可在退费台账重试或改为线下退款。",
                "REFUND", payRefund.getRefundId(), financeOf(payRefund.getOrgId()), now.plusDays(2));
        Map<String, String> failVars = new LinkedHashMap<>();
        failVars.put("orderNo", refund == null ? payRefund.getOutRefundNo() : String.valueOf(refund.getOrderNo()));
        failVars.put("amount", EnrollmentService.nz(payRefund.getAmount()).toPlainString());
        failVars.put("failReason", reason == null ? "渠道返回失败" : reason);
        messageService.sendByBiz("REFUND_FAILED", "REFUND", payRefund.getRefundId(), "STAFF", 0L,
                null, null, failVars);
        log.warn("refund failed outRefundNo={} reason={}", payRefund.getOutRefundNo(), reason);
    }

    /**
     * 退款超过 24 小时仍无回调：标记 ABNORMAL 并进对账差异（规格 1.5）
     */
    public int markAbnormal() {
        LocalDateTime threshold = LocalDateTime.now().minusHours(24);
        List<PayRefund> stale = payRefundMapper.selectList(new LambdaQueryWrapper<PayRefund>()
                .eq(PayRefund::getStatus, STATUS_PROCESSING)
                .lt(PayRefund::getUpdatedAt, threshold)
                .orderByAsc(PayRefund::getId).last("limit 50"));
        int count = 0;
        for (PayRefund payRefund : stale) {
            int rows = payRefundMapper.update(null, new LambdaUpdateWrapper<PayRefund>()
                    .eq(PayRefund::getId, payRefund.getId())
                    .eq(PayRefund::getStatus, STATUS_PROCESSING)
                    .set(PayRefund::getStatus, "ABNORMAL")
                    .set(PayRefund::getFailReason, "退款超 24 小时未收到结果回调")
                    .set(PayRefund::getUpdatedAt, LocalDateTime.now()));
            if (rows > 0) {
                count++;
                payAlertService.recordDiff(payRefund.getOrgId(), payRefund.getCampusId(), payRefund.getMchId(),
                        "ONE_SIDE", payRefund.getOutRefundNo(),
                        payRefund.getRefundIdWx(), null, EnrollmentService.nz(payRefund.getAmount()), null,
                        "退款超 24 小时未收到回调，已标记 ABNORMAL，请核实微信退款状态");
            }
        }
        return count;
    }

    // ==================== 查询 ====================

    public List<Map<String, Object>> listByOrder(Long orgId, Long orderId) {
        List<PayRefund> rows = payRefundMapper.selectList(new LambdaQueryWrapper<PayRefund>()
                .eq(PayRefund::getOrgId, orgId).orderByDesc(PayRefund::getId));
        return rows.stream()
                .filter(row -> {
                    PayOrder payOrder = payOrderMapper.selectById(row.getPayOrderId());
                    return payOrder != null && Objects.equals(payOrder.getOrderId(), orderId);
                })
                .map(this::view).toList();
    }

    public PayRefund byRefundId(Long refundId) {
        return payRefundMapper.selectOne(new LambdaQueryWrapper<PayRefund>()
                .eq(PayRefund::getRefundId, refundId).last("limit 1"));
    }

    public Map<String, Object> view(PayRefund payRefund) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", payRefund.getId());
        view.put("refundId", payRefund.getRefundId());
        view.put("campusId", payRefund.getCampusId());
        view.put("mchId", payRefund.getMchId());
        view.put("payOrderId", payRefund.getPayOrderId());
        view.put("outRefundNo", payRefund.getOutRefundNo());
        view.put("refundIdWx", payRefund.getRefundIdWx());
        view.put("amount", EnrollmentService.nz(payRefund.getAmount()));
        view.put("status", payRefund.getStatus());
        view.put("failReason", payRefund.getFailReason());
        view.put("successAt", payRefund.getSuccessAt());
        view.put("createdAt", payRefund.getCreatedAt());
        return view;
    }

    // ==================== 工具 ====================

    private Long financeOf(Long orgId) {
        SysUser finance = userMapper.selectOne(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getOrgId, orgId).eq(SysUser::getRole, "FINANCE")
                .orderByAsc(SysUser::getId).last("limit 1"));
        if (finance != null) {
            return finance.getId();
        }
        SysUser boss = userMapper.selectOne(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getOrgId, orgId).eq(SysUser::getRole, "BOSS")
                .orderByAsc(SysUser::getId).last("limit 1"));
        return boss == null ? null : boss.getId();
    }

    private <T> T withSystem(Long orgId, Supplier<T> action) {
        LoginUser previous = null;
        try {
            previous = UserContext.get();
        } catch (BizException ignored) {
            previous = null;
        }
        Long previousCampus = CampusContext.get();
        UserContext.set(new LoginUser(financeOf(orgId), orgId, "退款回调", "SYSTEM"));
        try {
            return action.get();
        } finally {
            if (previous == null) {
                UserContext.clear();
            } else {
                UserContext.set(previous);
            }
            if (previousCampus == null) {
                CampusContext.clear();
            } else {
                CampusContext.set(previousCampus);
            }
        }
    }

    private static String nextOutRefundNo() {
        return "R" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss"))
                + String.format("%04d", new java.util.Random().nextInt(10000));
    }

    private static String clip(String text, int max) {
        if (text == null) {
            return null;
        }
        return text.length() <= max ? text : text.substring(0, max);
    }

    /** 退款成功时间：微信 success_time 为 RFC3339，解析失败用当前时间兜底 */
    public static LocalDateTime parseSuccessTime(String text) {
        try {
            return OffsetDateTime.parse(text).toLocalDateTime();
        } catch (Exception e) {
            return LocalDateTime.now();
        }
    }

    /** 供对账 / 排查使用：把微信回调原文转成可读 JSON */
    public JsonNode parseJson(String text) {
        try {
            return objectMapper.readTree(text);
        } catch (Exception e) {
            return objectMapper.createObjectNode();
        }
    }
}
