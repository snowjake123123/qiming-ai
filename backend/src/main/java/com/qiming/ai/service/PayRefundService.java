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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * 退款核心：渠道原路退回（微信 APIv3 异步 / 支付宝同步）+ 退款回调 + 成功后的权益回收。
 *
 * <p>事务边界：渠道调用一律放在数据库事务之外——先提交退款单（CREATED / PROCESSING），
 * 再调渠道，最后用独立事务落结果；渠道成功但业务回收失败时保留 SUCCESS 退款单并由补偿任务重放，
 * 不会出现「钱退了、退款记录却回滚丢失」。</p>
 *
 * <p>支持一笔退费跨多张原支付单退款：按支付单倒序拆分金额，全部 pay_refund 成功后才执行一次权益回收。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PayRefundService {

    public static final String STATUS_CREATED = "CREATED";
    public static final String STATUS_PROCESSING = "PROCESSING";
    public static final String STATUS_SUCCESS = "SUCCESS";
    public static final String STATUS_FAILED = "FAILED";
    public static final String STATUS_ABNORMAL = "ABNORMAL";

    private static final List<String> ACTIVE_REFUND_STATUS = List.of("APPROVED", "PROCESSING", "FAILED", "ABNORMAL");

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
    private final PlatformTransactionManager txManager;
    private final EnrollmentService enrollmentService;
    private final ContractService contractService;
    private final ShopSeatService shopSeatService;
    private final PromotionService promotionService;
    private final InvoiceService invoiceService;
    private final TodoService todoService;
    private final PayAlertService payAlertService;
    private final MessageService messageService;
    private final ObjectMapper objectMapper;

    // ==================== 发起 / 重试退款 ====================

    /**
     * 发起退款（审批通过后由控制器触发，也可手工重试 / 刷新状态）。
     * 幂等：同一退费单按 (refund_id, pay_order_id) 唯一；已 SUCCESS 的退款单不会重复调渠道。
     */
    public Map<String, Object> execute(Long refundId) {
        List<PayRefund> prepared;
        try {
            prepared = inTx(() -> prepareRows(refundId));
        } catch (BizException e) {
            // 审批已通过但校验不通过（无线上支付单 / 线上可退余额不足）：退费单置 FAILED，允许改线下或重试
            inTx(() -> {
                refundMapper.update(null, new LambdaUpdateWrapper<EduRefund>()
                        .eq(EduRefund::getId, refundId)
                        .eq(EduRefund::getStatus, "APPROVED")
                        .set(EduRefund::getStatus, "FAILED"));
                return null;
            });
            throw e;
        }
        String firstError = null;
        for (PayRefund row : prepared) {
            try {
                processRow(row.getId());
            } catch (BizException e) {
                if (firstError == null) {
                    firstError = e.getMessage();
                }
                markRowFailedById(row.getId(), e.getMessage());
            } catch (Exception e) {
                log.warn("refund row process failed id={}: {}", row.getId(), e.getMessage());
                if (firstError == null) {
                    firstError = "退款处理失败：" + e.getMessage();
                }
                markRowFailedById(row.getId(), "退款处理失败：" + e.getMessage());
            }
        }
        List<PayRefund> rows = rowsOfRefund(refundId);
        boolean allSuccess = !rows.isEmpty() && rows.stream().allMatch(r -> STATUS_SUCCESS.equals(r.getStatus()));
        String recycleError = null;
        if (allSuccess) {
            try {
                applyRefundSuccess(refundId);
            } catch (Exception e) {
                recycleError = e.getMessage();
                log.error("refund success but recycle failed refundId={}: {}", refundId, e.getMessage());
                inTx(() -> {
                    refundMapper.update(null, new LambdaUpdateWrapper<EduRefund>()
                            .eq(EduRefund::getId, refundId)
                            .ne(EduRefund::getStatus, "DONE")
                            .set(EduRefund::getStatus, "PROCESSING"));
                    EduRefund refund = refundMapper.selectById(refundId);
                    todoService.createIfAbsent(refund == null ? null : refund.getOrgId(), null,
                            "PAY_REFUND_RECYCLE", "退款成功但权益回收失败：" + refundId,
                            "渠道退款已成功，但课时/合同回收执行失败：" + e.getMessage() + "。系统会自动重试补偿，也可在退费台账点重试。",
                            "REFUND", refundId, refund == null ? null : financeOf(refund.getOrgId()),
                            LocalDateTime.now().plusDays(1));
                    return null;
                });
            }
        } else {
            inTx(() -> {
                syncRefundStatus(refundId);
                return null;
            });
        }
        rows = rowsOfRefund(refundId);
        String aggregate = aggregateStatus(rows);
        PayRefund primary = rows.isEmpty() ? null : rows.get(0);
        Map<String, Object> out = primary == null ? new LinkedHashMap<>() : new LinkedHashMap<>(view(primary));
        out.put("status", aggregate);
        out.put("items", rows.stream().map(this::view).toList());
        String failReason = rows.stream().map(PayRefund::getFailReason)
                .filter(Objects::nonNull).filter(s -> !s.isBlank()).findFirst().orElse(firstError);
        if (failReason != null) {
            out.put("failReason", failReason);
        }
        if (recycleError != null) {
            out.put("recycleError", recycleError);
        }
        return out;
    }

    /**
     * 事务内准备退款单：校验退费单与订单、把审批金额拆分到原支付单（支持多张支付单），
     * 生成/复用 pay_refund 行并提交后再去调渠道。
     */
    private List<PayRefund> prepareRows(Long refundId) {
        EduRefund refund = refundId == null ? null : refundMapper.selectById(refundId);
        if (refund == null) {
            throw new BizException(404, "退费申请不存在");
        }
        if (!List.of("APPROVED", "PROCESSING", "FAILED", "ABNORMAL").contains(refund.getStatus())) {
            throw new BizException(400, "退费单当前状态（" + refund.getStatus() + "）不能发起线上退款");
        }
        EduOrder order = orderMapper.selectOne(new LambdaQueryWrapper<EduOrder>()
                .eq(EduOrder::getId, refund.getOrderId())
                .eq(EduOrder::getOrgId, refund.getOrgId())
                .last("for update"));
        if (order == null) {
            throw new BizException(404, "退费单关联订单不存在");
        }
        BigDecimal amount = EnrollmentService.nz(refund.getApprovedAmount() == null
                ? refund.getAmount() : refund.getApprovedAmount());
        if (amount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new BizException(400, "退款金额必须大于 0");
        }
        BigDecimal remainingPaid = EnrollmentService.nz(order.getPaid()).subtract(EnrollmentService.nz(order.getRefunded()));
        if (remainingPaid.compareTo(BigDecimal.ZERO) <= 0) {
            throw new BizException(400, "该订单已无剩余实收可退");
        }
        if (amount.compareTo(remainingPaid) > 0) {
            throw new BizException(400, "退款金额不能超过剩余实收金额 " + remainingPaid.setScale(2, RoundingMode.HALF_UP).toPlainString() + " 元");
        }
        List<PayRefund> existing = rowsOfRefund(refundId);
        if (!existing.isEmpty()) {
            return existing;
        }
        List<PayOrder> pays = payOrderMapper.selectList(new LambdaQueryWrapper<PayOrder>()
                .eq(PayOrder::getOrgId, refund.getOrgId())
                .eq(PayOrder::getOrderId, order.getId())
                .eq(PayOrder::getStatus, PayOrderService.STATUS_SUCCESS)
                .orderByDesc(PayOrder::getId));
        if (pays.isEmpty()) {
            throw new BizException(400, "该订单没有成功的线上支付记录（微信/支付宝），不能原路退回，请选择线下退款方式");
        }
        BigDecimal left = amount;
        List<PayRefund> created = new ArrayList<>();
        LocalDateTime now = LocalDateTime.now();
        for (PayOrder pay : pays) {
            if (left.compareTo(BigDecimal.ZERO) <= 0) {
                break;
            }
            BigDecimal already = payRefundMapper.selectList(new LambdaQueryWrapper<PayRefund>()
                            .eq(PayRefund::getPayOrderId, pay.getId())
                            .in(PayRefund::getStatus, List.of(STATUS_PROCESSING, STATUS_SUCCESS)))
                    .stream().map(item -> EnrollmentService.nz(item.getAmount()))
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal available = EnrollmentService.nz(pay.getAmount()).subtract(already).max(BigDecimal.ZERO);
            if (available.compareTo(BigDecimal.ZERO) <= 0) {
                continue;
            }
            BigDecimal take = available.min(left);
            PayRefund row = new PayRefund();
            row.setOrgId(order.getOrgId());
            row.setCampusId(pay.getCampusId());
            row.setMchId(pay.getMchId());
            row.setRefundId(refundId);
            row.setPayOrderId(pay.getId());
            row.setOutRefundNo(nextOutRefundNo());
            row.setAmount(take);
            row.setStatus(STATUS_CREATED);
            row.setCreatedAt(now);
            row.setUpdatedAt(now);
            payRefundMapper.insert(row);
            created.add(row);
            left = left.subtract(take);
        }
        if (left.compareTo(BigDecimal.ZERO) > 0) {
            throw new BizException(400, "线上可退余额不足：还差 "
                    + left.setScale(2, RoundingMode.HALF_UP).toPlainString()
                    + " 元，请走线下退款登记或分笔退费");
        }
        return created;
    }

    /** 处理单张退款单（渠道调用在事务外，结果用独立事务落库） */
    private void processRow(Long payRefundId) {
        PayRefund row = payRefundMapper.selectById(payRefundId);
        if (row == null || STATUS_SUCCESS.equals(row.getStatus())) {
            return;
        }
        PayOrder pay = payOrderMapper.selectById(row.getPayOrderId());
        if (pay == null) {
            throw new BizException(400, "原支付单不存在，无法退款");
        }
        String reason = reasonOf(row);
        boolean alipay = PayOrderService.PROVIDER_ALIPAY.equals(PayOrderService.providerOf(pay));
        if (alipay) {
            AlipayConfigService.AlipayConfig acfg = alipayConfigService.config(row.getOrgId(), pay.getCampusId());
            if (!acfg.payReady()) {
                throw new BizException(400, "该校区支付宝在线退款未开通，请走线下退款登记");
            }
            if (notBlank(pay.getMchId()) && !pay.getMchId().equals(acfg.appId())) {
                throw new BizException(400, "禁止跨应用退款：原支付应用 AppID 与当前校区支付宝配置不一致");
            }
            if (STATUS_PROCESSING.equals(row.getStatus())) {
                return;
            }
            try {
                alipayClient.refund(acfg, pay.getOutTradeNo(), row.getOutRefundNo(),
                        row.getAmount(), pay.getAmount(), reason);
            } catch (AlipayClient.AlipayApiException e) {
                throw new BizException(400, "退款申请失败：" + e.getMessage());
            }
            inTx(() -> {
                payRefundMapper.update(null, new LambdaUpdateWrapper<PayRefund>()
                        .eq(PayRefund::getId, row.getId())
                        .ne(PayRefund::getStatus, STATUS_SUCCESS)
                        .set(PayRefund::getStatus, STATUS_SUCCESS)
                        .set(PayRefund::getSuccessAt, LocalDateTime.now())
                        .set(PayRefund::getUpdatedAt, LocalDateTime.now()));
                refundMapper.update(null, new LambdaUpdateWrapper<EduRefund>()
                        .eq(EduRefund::getId, row.getRefundId())
                        .ne(EduRefund::getStatus, "DONE")
                        .set(EduRefund::getStatus, "PROCESSING")
                        .set(EduRefund::getRefundChannel, "ALIPAY"));
                return null;
            });
            return;
        }
        // 微信 APIv3：异步退款，先查状态再决定是否重试，避免超时重试造成重复退款
        PayConfigService.PayConfig cfg = payConfigService.config(row.getOrgId(), pay.getCampusId());
        if (!cfg.ready() && !cfg.mockEnabled()) {
            throw new BizException(400, "该校区微信在线退款未开通，请走线下退款登记");
        }
        if (notBlank(pay.getMchId()) && !pay.getMchId().equals(cfg.mchId())) {
            throw new BizException(400, "禁止跨商户退款：原支付商户号与当前校区商户配置不一致");
        }
        if (STATUS_PROCESSING.equals(row.getStatus())) {
            queryAndApplyWechat(cfg, row);
            return;
        }
        String channelStatus = queryWechatStatus(cfg, row.getOutRefundNo());
        if ("SUCCESS".equals(channelStatus)) {
            markRowSuccess(row, row.getRefundIdWx(), null);
            return;
        }
        if ("PROCESSING".equals(channelStatus)) {
            inTx(() -> {
                payRefundMapper.update(null, new LambdaUpdateWrapper<PayRefund>()
                        .eq(PayRefund::getId, row.getId())
                        .ne(PayRefund::getStatus, STATUS_SUCCESS)
                        .set(PayRefund::getStatus, STATUS_PROCESSING)
                        .set(PayRefund::getUpdatedAt, LocalDateTime.now()));
                return null;
            });
            return;
        }
        if ("ABNORMAL".equals(channelStatus)) {
            markRowAbnormal(row, "微信退款异常，请到微信商户平台处理后重试");
            return;
        }
        PayRefund current = row;
        if ("CLOSED".equals(channelStatus)) {
            // 旧退款单已在微信侧关闭（未退钱），换新退款单号重试
            String freshNo = nextOutRefundNo();
            inTx(() -> {
                payRefundMapper.update(null, new LambdaUpdateWrapper<PayRefund>()
                        .eq(PayRefund::getId, row.getId())
                        .set(PayRefund::getOutRefundNo, freshNo)
                        .set(PayRefund::getRefundIdWx, null)
                        .set(PayRefund::getFailReason, null)
                        .set(PayRefund::getStatus, STATUS_CREATED)
                        .set(PayRefund::getUpdatedAt, LocalDateTime.now()));
                return null;
            });
            current = payRefundMapper.selectById(row.getId());
        }
        PayRefund target = current;
        try {
            WechatPayV3Client.RefundResult result = client.refund(cfg, pay.getOutTradeNo(),
                    target.getOutRefundNo(), target.getAmount(), pay.getAmount(), reason, cfg.refundNotifyUrl());
            if ("SUCCESS".equalsIgnoreCase(result.status())) {
                markRowSuccess(target, result.refundIdWx(), null);
            } else {
                inTx(() -> {
                    payRefundMapper.update(null, new LambdaUpdateWrapper<PayRefund>()
                            .eq(PayRefund::getId, target.getId())
                            .ne(PayRefund::getStatus, STATUS_SUCCESS)
                            .set(PayRefund::getStatus, STATUS_PROCESSING)
                            .set(PayRefund::getRefundIdWx, result.refundIdWx())
                            .set(PayRefund::getUpdatedAt, LocalDateTime.now()));
                    refundMapper.update(null, new LambdaUpdateWrapper<EduRefund>()
                            .eq(EduRefund::getId, target.getRefundId())
                            .ne(EduRefund::getStatus, "DONE")
                            .set(EduRefund::getStatus, "PROCESSING")
                            .set(EduRefund::getRefundChannel, "WECHAT"));
                    return null;
                });
            }
        } catch (WechatPayV3Client.PayApiException e) {
            throw new BizException(400, "退款申请失败：" + e.getMessage());
        }
    }

    private void queryAndApplyWechat(PayConfigService.PayConfig cfg, PayRefund row) {
        String st;
        try {
            st = queryWechatStatus(cfg, row.getOutRefundNo());
        } catch (Exception e) {
            log.warn("wechat refund query failed outRefundNo={}: {}", row.getOutRefundNo(), e.getMessage());
            return;
        }
        switch (st) {
            case "SUCCESS" -> markRowSuccess(row, row.getRefundIdWx(), null);
            case "CLOSED" -> markRowFailed(row, "微信退款已关闭，可重试");
            case "ABNORMAL" -> markRowAbnormal(row, "微信退款异常，请到微信商户平台处理");
            case "NOT_FOUND" -> {
                if (row.getUpdatedAt() != null && row.getUpdatedAt().isBefore(LocalDateTime.now().minusMinutes(5))) {
                    markRowFailed(row, "微信侧未找到退款记录，请重试");
                }
            }
            default -> { }
        }
    }

    private String queryWechatStatus(PayConfigService.PayConfig cfg, String outRefundNo) {
        try {
            WechatPayV3Client.RefundQueryResult result = client.queryRefund(cfg, outRefundNo);
            String st = result == null || result.status() == null ? "" : result.status().trim().toUpperCase();
            return st.isBlank() ? "PROCESSING" : st;
        } catch (WechatPayV3Client.PayApiException e) {
            String code = e.getCode() == null ? "" : e.getCode().toUpperCase();
            if (code.contains("RESOURCE_NOT_EXISTS") || code.contains("NOT_FOUND")
                    || code.contains("ORDER_NOT_EXIST") || code.contains("404")) {
                return "NOT_FOUND";
            }
            throw e;
        }
    }

    // ==================== 退款回调 ====================

    /**
     * 退款回调（已验签解密）：SUCCESS 先落退款单成功再回收权益；CLOSED / ABNORMAL 置失败并生成待办。
     * 晚到的 SUCCESS 回调也能把 ABNORMAL / FAILED 的退款单恢复为成功，避免钱退了但本地没回收权益。
     */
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
        String mchId = json.path("mchid").asText("");
        if (!mchId.isBlank() && payRefund.getMchId() != null && !payRefund.getMchId().isBlank()
                && !mchId.equals(payRefund.getMchId())) {
            throw new BizException(400, "退款回调商户号与退款单原商户不一致，已拒绝");
        }
        if (!mchId.isBlank() && cfg.mchId() != null && !cfg.mchId().isBlank() && !mchId.equals(cfg.mchId())) {
            throw new BizException(400, "退款回调商户号与校区配置不一致，已拒绝");
        }
        if ("SUCCESS".equalsIgnoreCase(refundStatus)) {
            inTx(() -> {
                payRefundMapper.update(null, new LambdaUpdateWrapper<PayRefund>()
                        .eq(PayRefund::getId, payRefund.getId())
                        .ne(PayRefund::getStatus, STATUS_SUCCESS)
                        .set(PayRefund::getStatus, STATUS_SUCCESS)
                        .set(PayRefund::getRefundIdWx, refundIdWx == null ? payRefund.getRefundIdWx() : refundIdWx)
                        .set(PayRefund::getSuccessAt, LocalDateTime.now())
                        .set(PayRefund::getFailReason, null)
                        .set(PayRefund::getUpdatedAt, LocalDateTime.now())
                        .set(PayRefund::getRawNotify, clip(plainJson, 8000)));
                return null;
            });
            PayRefund fresh = payRefundMapper.selectById(payRefund.getId());
            if (fresh == null || !STATUS_SUCCESS.equals(fresh.getStatus())) {
                throw new BizException(500, "退款单状态更新失败，请稍后重试");
            }
            applyRefundSuccess(fresh.getRefundId());
            return;
        }
        if ("PROCESSING".equalsIgnoreCase(refundStatus)) {
            return;
        }
        if ("ABNORMAL".equalsIgnoreCase(refundStatus)) {
            markRowAbnormal(payRefund, "微信退款异常：" + refundStatus + accountSuffix(json));
            return;
        }
        markRowFailed(payRefund, "退款未成功：" + refundStatus + accountSuffix(json));
    }

    private static String accountSuffix(JsonNode json) {
        String account = json.path("user_received_account").asText("");
        return account.isBlank() ? "" : "，入账账户 " + account;
    }

    /** mock：模拟微信退款结果回调（仅本地 mock 开关打开时可用） */
    public Map<String, Object> mockNotify(String outRefundNo, boolean success, String failReason) {
        PayRefund payRefund = payRefundMapper.selectOne(new LambdaQueryWrapper<PayRefund>()
                .eq(PayRefund::getOutRefundNo, outRefundNo).last("limit 1"));
        if (payRefund == null) {
            throw new BizException(404, "退款单不存在");
        }
        if (success) {
            client.mockRefundResult(outRefundNo, "SUCCESS");
            markRowSuccess(payRefund, payRefund.getRefundIdWx(), null);
            try {
                applyRefundSuccess(payRefund.getRefundId());
            } catch (Exception e) {
                log.warn("mock refund recycle failed refundId={}: {}", payRefund.getRefundId(), e.getMessage());
            }
        } else {
            client.mockRefundResult(outRefundNo, "CLOSED");
            markRowFailed(payRefund, failReason == null || failReason.isBlank()
                    ? "模拟退款失败：基本账户余额不足" : failReason);
        }
        return view(payRefundMapper.selectById(payRefund.getId()));
    }

    // ==================== 权益回收（退款成功） ====================

    /**
     * 所有 pay_refund 都成功后，同一事务执行业务回滚（订单退款累计、课时回收、合同、座位、发票、优惠）。
     * 幂等：edu_refund 已是 DONE 直接返回；渠道成功但业务失败时由补偿任务反复重放直到成功。
     */
    public boolean applyRefundSuccess(Long refundId) {
        Boolean applied = inTx(() -> applyRefundSuccessTx(refundId));
        return Boolean.TRUE.equals(applied);
    }

    private Boolean applyRefundSuccessTx(Long refundId) {
        EduRefund refund = refundMapper.selectById(refundId);
        if (refund == null) {
            throw new BizException(404, "退费申请不存在：" + refundId);
        }
        if ("DONE".equals(refund.getStatus())) {
            return false;
        }
        List<PayRefund> rows = rowsOfRefund(refundId);
        if (rows.isEmpty() || rows.stream().anyMatch(r -> !STATUS_SUCCESS.equals(r.getStatus()))) {
            return false;
        }
        BigDecimal total = rows.stream().map(r -> EnrollmentService.nz(r.getAmount()))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        PayRefund primary = rows.get(0);
        return withSystem(primary.getOrgId(), () -> {
            EduRefund fresh = refundMapper.selectById(refundId);
            if (fresh != null && "DONE".equals(fresh.getStatus())) {
                return false;
            }
            EduOrder order = orderMapper.selectOne(new LambdaQueryWrapper<EduOrder>()
                    .eq(EduOrder::getId, refund.getOrderId())
                    .eq(EduOrder::getOrgId, primary.getOrgId())
                    .last("for update"));
            if (order == null) {
                throw new BizException(404, "退费单关联订单不存在");
            }
            int lessons = refund.getLessons() == null ? 0 : refund.getLessons();
            BigDecimal refundedBefore = EnrollmentService.nz(order.getRefunded());
            orderMapper.update(null, new LambdaUpdateWrapper<EduOrder>()
                    .eq(EduOrder::getId, order.getId())
                    .eq(EduOrder::getOrgId, order.getOrgId())
                    .setSql("refunded = COALESCE(refunded, 0) + " + total.toPlainString()));
            BigDecimal cumulative = refundedBefore.add(total);
            order.setRefunded(cumulative);
            for (PayRefund row : rows) {
                payOrderMapper.update(null, new LambdaUpdateWrapper<PayOrder>()
                        .eq(PayOrder::getId, row.getPayOrderId())
                        .setSql("refunded = COALESCE(refunded, 0) + " + EnrollmentService.nz(row.getAmount()).toPlainString()));
            }
            String refundChannel = refundChannel(rows);
            String refundNo = rows.stream()
                    .map(r -> notBlank(r.getRefundIdWx()) ? r.getRefundIdWx() : r.getOutRefundNo())
                    .filter(Objects::nonNull).distinct().collect(Collectors.joining(","));
            refundMapper.update(null, new LambdaUpdateWrapper<EduRefund>()
                    .eq(EduRefund::getId, refund.getId())
                    .set(EduRefund::getStatus, "DONE")
                    .set(EduRefund::getRefundTime, LocalDateTime.now())
                    .set(EduRefund::getRefundChannel, refundChannel)
                    .set(EduRefund::getRefundNo, clip(refundNo, 128)));
            enrollmentService.executeRefund(order, lessons, total, cumulative, refund.getReason());
            EduOrder latest = orderMapper.selectById(order.getId());
            if (latest != null && "REFUNDED".equals(latest.getStatus())) {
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
                contractService.createSupplement(latest.getId(),
                        "部分退费 " + total.setScale(2, RoundingMode.HALF_UP).toPlainString()
                                + " 元、退 " + lessons + " 课时", "REFUND");
            }
            todoService.closePendingByRef(primary.getOrgId(), "PAY_REFUND_FAILED", "REFUND",
                    refund.getId(), UserContext.userId());
            todoService.closePendingByRef(primary.getOrgId(), "PAY_REFUND_RECYCLE", "REFUND",
                    refund.getId(), UserContext.userId());
            Map<String, String> vars = new LinkedHashMap<>();
            vars.put("refundAmount", total.setScale(2, RoundingMode.HALF_UP).toPlainString());
            vars.put("refundDate", LocalDate.now().toString());
            vars.put("remainAmount", EnrollmentService.nz(latest == null ? null : latest.getAmount())
                    .subtract(EnrollmentService.nz(latest == null ? null : latest.getRefunded()))
                    .max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP).toPlainString());
            messageService.sendToStudent("REFUND_DONE", refund.getStudentId(), "REFUND", refund.getId(), vars);
            log.info("refund success applied refundId={} order={} amount={} rows={}",
                    refund.getId(), order.getId(), total, rows.size());
            return true;
        });
    }

    private String refundChannel(List<PayRefund> rows) {
        Set<String> channels = new LinkedHashSet<>();
        for (PayRefund row : rows) {
            PayOrder pay = payOrderMapper.selectById(row.getPayOrderId());
            channels.add(pay != null && PayOrderService.PROVIDER_ALIPAY.equals(PayOrderService.providerOf(pay))
                    ? "ALIPAY" : "WECHAT");
        }
        if (channels.size() > 1) {
            return "MIXED";
        }
        return channels.isEmpty() ? "WECHAT" : channels.iterator().next();
    }

    /**
     * 对账补记退款成功：渠道账单已确认退款成功、本地 pay_refund 仍非 SUCCESS 时使用。
     */
    public Map<String, Object> confirmSuccessByOutRefundNo(String outRefundNo, String reason) {
        PayRefund row = payRefundMapper.selectOne(new LambdaQueryWrapper<PayRefund>()
                .eq(PayRefund::getOutRefundNo, outRefundNo).last("limit 1"));
        if (row == null) {
            throw new BizException(404, "本地无该退款单，无法补记退款成功");
        }
        if (!STATUS_SUCCESS.equals(row.getStatus())) {
            inTx(() -> {
                payRefundMapper.update(null, new LambdaUpdateWrapper<PayRefund>()
                        .eq(PayRefund::getId, row.getId())
                        .ne(PayRefund::getStatus, STATUS_SUCCESS)
                        .set(PayRefund::getStatus, STATUS_SUCCESS)
                        .set(PayRefund::getSuccessAt, LocalDateTime.now())
                        .set(PayRefund::getFailReason, null)
                        .set(PayRefund::getUpdatedAt, LocalDateTime.now())
                        .set(PayRefund::getRawNotify, clip("对账补记退款成功：" + (reason == null ? "" : reason), 8000)));
                return null;
            });
        }
        applyRefundSuccess(row.getRefundId());
        return view(payRefundMapper.selectById(row.getId()));
    }

    // ==================== 失败 / 异常 / 补偿 ====================

    private void markRowSuccess(PayRefund row, String refundIdWx, String rawNotify) {
        inTx(() -> {
            LambdaUpdateWrapper<PayRefund> update = new LambdaUpdateWrapper<PayRefund>()
                    .eq(PayRefund::getId, row.getId())
                    .ne(PayRefund::getStatus, STATUS_SUCCESS)
                    .set(PayRefund::getStatus, STATUS_SUCCESS)
                    .set(PayRefund::getSuccessAt, LocalDateTime.now())
                    .set(PayRefund::getFailReason, null)
                    .set(PayRefund::getUpdatedAt, LocalDateTime.now());
            if (notBlank(refundIdWx)) {
                update.set(PayRefund::getRefundIdWx, refundIdWx);
            }
            if (rawNotify != null) {
                update.set(PayRefund::getRawNotify, clip(rawNotify, 8000));
            }
            payRefundMapper.update(null, update);
            return null;
        });
    }

    private void markRowFailed(PayRefund row, String reason) {
        inTx(() -> {
            payRefundMapper.update(null, new LambdaUpdateWrapper<PayRefund>()
                    .eq(PayRefund::getId, row.getId())
                    .ne(PayRefund::getStatus, STATUS_SUCCESS)
                    .set(PayRefund::getStatus, STATUS_FAILED)
                    .set(PayRefund::getFailReason, clip(reason, 128))
                    .set(PayRefund::getUpdatedAt, LocalDateTime.now()));
            syncRefundStatus(row.getRefundId());
            return null;
        });
    }

    private void markRowFailedById(Long id, String reason) {
        PayRefund row = payRefundMapper.selectById(id);
        if (row != null) {
            markRowFailed(row, reason);
        }
    }

    private void markRowAbnormal(PayRefund row, String reason) {
        inTx(() -> {
            payRefundMapper.update(null, new LambdaUpdateWrapper<PayRefund>()
                    .eq(PayRefund::getId, row.getId())
                    .ne(PayRefund::getStatus, STATUS_SUCCESS)
                    .set(PayRefund::getStatus, STATUS_ABNORMAL)
                    .set(PayRefund::getFailReason, clip(reason, 128))
                    .set(PayRefund::getUpdatedAt, LocalDateTime.now()));
            syncRefundStatus(row.getRefundId());
            return null;
        });
    }

    /**
     * 按该退费单下所有 pay_refund 行汇总 edu_refund 状态：
     * 有处理中 → PROCESSING；否则有异常 → ABNORMAL；否则 FAILED；全部成功由权益回收置 DONE。
     */
    private void syncRefundStatus(Long refundId) {
        List<PayRefund> rows = rowsOfRefund(refundId);
        if (rows.isEmpty()) {
            return;
        }
        if (rows.stream().allMatch(r -> STATUS_SUCCESS.equals(r.getStatus()))) {
            return;
        }
        String next;
        if (rows.stream().anyMatch(r -> STATUS_PROCESSING.equals(r.getStatus()))) {
            next = "PROCESSING";
        } else if (rows.stream().anyMatch(r -> STATUS_ABNORMAL.equals(r.getStatus()))) {
            next = "ABNORMAL";
        } else {
            next = "FAILED";
        }
        EduRefund refund = refundMapper.selectById(refundId);
        if (refund == null || "DONE".equals(refund.getStatus())) {
            return;
        }
        String prev = refund.getStatus();
        if (!next.equals(prev)) {
            refundMapper.update(null, new LambdaUpdateWrapper<EduRefund>()
                    .eq(EduRefund::getId, refundId)
                    .ne(EduRefund::getStatus, "DONE")
                    .set(EduRefund::getStatus, next));
        }
        if (List.of("FAILED", "ABNORMAL").contains(next) && !next.equals(prev)) {
            String reason = rows.stream().map(PayRefund::getFailReason)
                    .filter(Objects::nonNull).filter(s -> !s.isBlank()).findFirst()
                    .orElse("渠道退款失败");
            todoService.createIfAbsent(refund.getOrgId(), null, "PAY_REFUND_FAILED",
                    "退款失败待处理：" + (refund.getOrderNo() == null ? refundId : refund.getOrderNo()),
                    "退款单失败：" + reason + "。课时与合同均未变更，可在退费台账重试或改为线下退款。",
                    "REFUND", refundId, financeOf(refund.getOrgId()), LocalDateTime.now().plusDays(2));
            Map<String, String> failVars = new LinkedHashMap<>();
            failVars.put("orderNo", refund.getOrderNo() == null ? String.valueOf(refundId) : String.valueOf(refund.getOrderNo()));
            failVars.put("amount", EnrollmentService.nz(refund.getApprovedAmount() == null ? refund.getAmount() : refund.getApprovedAmount()).toPlainString());
            failVars.put("failReason", reason);
            try {
                messageService.sendByBiz("REFUND_FAILED", "REFUND", refundId, "STAFF", 0L,
                        null, null, failVars);
            } catch (Exception e) {
                log.debug("refund failed message skipped: {}", e.getMessage());
            }
        }
    }

    /**
     * 退款补偿：
     * 1) 主动查询微信 PROCESSING 退款单状态（回调丢失也能补齐）；
     * 2) 重放「退款单已成功但权益回收未完成」的退费单；
     * 3) 超过 24 小时仍无结果的标记 ABNORMAL。
     */
    public Map<String, Object> compensate() {
        int queried = 0;
        int fixed = 0;
        int abnormal = 0;
        int recovered = 0;
        List<PayRefund> processing = payRefundMapper.selectList(new LambdaQueryWrapper<PayRefund>()
                .eq(PayRefund::getStatus, STATUS_PROCESSING)
                .lt(PayRefund::getUpdatedAt, LocalDateTime.now().minusMinutes(1))
                .orderByAsc(PayRefund::getId).last("limit 20"));
        for (PayRefund row : processing) {
            PayOrder pay = payOrderMapper.selectById(row.getPayOrderId());
            if (pay == null || PayOrderService.PROVIDER_ALIPAY.equals(PayOrderService.providerOf(pay))) {
                continue;
            }
            PayConfigService.PayConfig cfg = payConfigService.config(row.getOrgId(), pay.getCampusId());
            if (!cfg.ready() && !cfg.mockEnabled()) {
                continue;
            }
            try {
                queried++;
                String st = queryWechatStatus(cfg, row.getOutRefundNo());
                if ("SUCCESS".equals(st)) {
                    markRowSuccess(row, row.getRefundIdWx(), null);
                    fixed++;
                } else if ("CLOSED".equals(st)) {
                    markRowFailed(row, "微信退款已关闭，可重试");
                    abnormal++;
                } else if ("ABNORMAL".equals(st)) {
                    markRowAbnormal(row, "微信退款异常，请到微信商户平台处理");
                    abnormal++;
                } else if ("NOT_FOUND".equals(st) && row.getUpdatedAt() != null
                        && row.getUpdatedAt().isBefore(LocalDateTime.now().minusMinutes(5))) {
                    markRowFailed(row, "微信侧未找到退款记录，请重试");
                    abnormal++;
                }
            } catch (Exception e) {
                log.warn("refund query failed outRefundNo={}: {}", row.getOutRefundNo(), e.getMessage());
            }
        }
        List<EduRefund> pendingRefunds = refundMapper.selectList(new LambdaQueryWrapper<EduRefund>()
                .in(EduRefund::getStatus, List.of("APPROVED", "PROCESSING", "FAILED", "ABNORMAL"))
                .orderByDesc(EduRefund::getId).last("limit 100"));
        for (EduRefund refund : pendingRefunds) {
            List<PayRefund> rows = rowsOfRefund(refund.getId());
            if (rows.isEmpty() || rows.stream().anyMatch(r -> !STATUS_SUCCESS.equals(r.getStatus()))) {
                continue;
            }
            try {
                if (applyRefundSuccess(refund.getId())) {
                    recovered++;
                }
            } catch (Exception e) {
                log.warn("refund recycle retry failed refundId={}: {}", refund.getId(), e.getMessage());
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("queried", queried);
        result.put("fixed", fixed);
        result.put("abnormal", abnormal);
        result.put("recovered", recovered);
        return result;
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
            inTx(() -> {
                int rows = payRefundMapper.update(null, new LambdaUpdateWrapper<PayRefund>()
                        .eq(PayRefund::getId, payRefund.getId())
                        .eq(PayRefund::getStatus, STATUS_PROCESSING)
                        .set(PayRefund::getStatus, STATUS_ABNORMAL)
                        .set(PayRefund::getFailReason, "退款超 24 小时未收到结果回调")
                        .set(PayRefund::getUpdatedAt, LocalDateTime.now()));
                if (rows > 0) {
                    syncRefundStatus(payRefund.getRefundId());
                }
                return rows;
            });
            PayRefund fresh = payRefundMapper.selectById(payRefund.getId());
            if (fresh != null && STATUS_ABNORMAL.equals(fresh.getStatus())) {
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

    public List<Map<String, Object>> listByRefundId(Long refundId) {
        return rowsOfRefund(refundId).stream().map(this::view).toList();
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

    private List<PayRefund> rowsOfRefund(Long refundId) {
        return payRefundMapper.selectList(new LambdaQueryWrapper<PayRefund>()
                .eq(PayRefund::getRefundId, refundId).orderByAsc(PayRefund::getId));
    }

    private String aggregateStatus(List<PayRefund> rows) {
        if (rows.isEmpty()) {
            return STATUS_FAILED;
        }
        if (rows.stream().allMatch(r -> STATUS_SUCCESS.equals(r.getStatus()))) {
            return STATUS_SUCCESS;
        }
        if (rows.stream().anyMatch(r -> STATUS_PROCESSING.equals(r.getStatus()))) {
            return STATUS_PROCESSING;
        }
        if (rows.stream().anyMatch(r -> STATUS_ABNORMAL.equals(r.getStatus()))) {
            return STATUS_ABNORMAL;
        }
        return STATUS_FAILED;
    }

    private String reasonOf(PayRefund row) {
        EduRefund refund = refundMapper.selectById(row.getRefundId());
        return refund == null || refund.getReason() == null || refund.getReason().isBlank()
                ? "学员退费" : refund.getReason();
    }

    private <T> T inTx(Supplier<T> action) {
        return new TransactionTemplate(txManager).execute(status -> action.get());
    }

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

    private static boolean notBlank(String text) {
        return text != null && !text.isBlank();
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
