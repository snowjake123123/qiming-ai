package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.CampusContext;
import com.qiming.ai.common.LoginUser;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.EduOrder;
import com.qiming.ai.entity.PayOrder;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.EduOrderMapper;
import com.qiming.ai.mapper.PayOrderMapper;
import com.qiming.ai.mapper.SysUserMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * 微信支付下单 / 回调 / 查单 / 关单（规格 1.4）。
 *
 * <p>回调处理顺序固定：验签（控制器）→ 时间戳 → 解密 → 校验 mchid/appid → 查单
 * → 状态条件更新 → 金额校验 → 业务联动。任何一步失败都不改变订单状态；
 * 状态条件更新是回调幂等的核心，重复推送只会执行业务一次。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PayOrderService {

    public static final String STATUS_CREATED = "CREATED";
    public static final String STATUS_PREPAID = "PREPAID";
    public static final String STATUS_SUCCESS = "SUCCESS";
    public static final String STATUS_CLOSED = "CLOSED";
    public static final String STATUS_FAILED = "FAILED";

    public static final String CHANNEL_JSAPI = "JSAPI";
    public static final String CHANNEL_H5 = "H5";
    public static final String CHANNEL_NATIVE = "NATIVE";

    public static final String PROVIDER_WECHAT = "WECHAT";
    public static final String PROVIDER_ALIPAY = "ALIPAY";

    /** 预支付有效期 2 小时（规格 1.9） */
    private static final int EXPIRE_HOURS = 2;

    private final PayOrderMapper payOrderMapper;
    private final EduOrderMapper orderMapper;
    private final SysUserMapper userMapper;
    private final com.qiming.ai.mapper.StudentMapper studentMapper;
    private final PayAlertService payAlertService;
    private final PayConfigService payConfigService;
    private final AlipayConfigService alipayConfigService;
    private final WechatPayV3Client client;
    private final AlipayClient alipayClient;
    private final QrCodeService qrCodeService;
    private final EnrollmentService enrollmentService;
    private final ShopSeatService shopSeatService;
    private final MonthCloseService monthCloseService;
    private final NotificationService notificationService;
    private final MessageService messageService;
    private final ObjectMapper objectMapper;

    // ==================== 预下单 ====================

    /**
     * 预下单（规格 1.4.1）。校验顺序与规格一致：
     * 支付开通 → 订单可收 → 金额 > 0 → JSAPI 必须有 openid → 已有 SUCCESS 幂等返回
     * → 未过期 PREPAID 同渠道复用 / 跨渠道关旧单。
     */
    public Map<String, Object> prepay(Long orgId, Long orderId, String channel, String scene,
                                      String openid, String clientIp) {
        return prepay(orgId, orderId, channel, scene, openid, clientIp, PROVIDER_WECHAT);
    }

    /**
     * 预下单（多渠道）：provider = WECHAT（微信 APIv3）/ ALIPAY（支付宝）。
     * 微信走 JSAPI / H5 / NATIVE；支付宝走 NATIVE（当面付预下单二维码）/ H5（手机网站支付跳转）。
     */
    public Map<String, Object> prepay(Long orgId, Long orderId, String channel, String scene,
                                      String openid, String clientIp, String provider) {
        String pv = normalizeProvider(provider);
        String ch = normalizeChannel(channel, pv);
        EduOrder order = orderId == null ? null : orderMapper.selectOne(new LambdaQueryWrapper<EduOrder>()
                .eq(EduOrder::getId, orderId).eq(EduOrder::getOrgId, orgId).last("limit 1"));
        if (order == null) {
            throw new BizException(404, "订单不存在");
        }
        // 按订单 / 学员所属校区取商户配置；校区未配置直接 PAY_DISABLED
        Long campusId = resolveCampusId(orgId, order);
        if (PROVIDER_ALIPAY.equals(pv)) {
            alipayConfigService.requireOnlinePay(orgId, campusId);
        } else {
            payConfigService.requireOnlinePay(orgId, campusId);
        }
        if ("PAID".equals(order.getStatus()) || "REFUNDED".equals(order.getStatus())) {
            throw new BizException(400, "该订单已收清，无需再支付");
        }
        if ("CANCELLED".equals(order.getStatus())) {
            throw new BizException(400, "该订单已取消，不能支付");
        }
        if ("PENDING_PRICING".equals(order.getStatus())) {
            throw new BizException(400, "该订单待校区确认价格，暂不能在线支付");
        }
        // 锁定月禁止再发起收款（线上与线下同一口径）
        monthCloseService.assertCollectable(order);
        BigDecimal net = EnrollmentService.nz(order.getAmount())
                .subtract(EnrollmentService.nz(order.getDiscount())).max(BigDecimal.ZERO);
        BigDecimal unpaid = net.subtract(EnrollmentService.nz(order.getPaid())).max(BigDecimal.ZERO);
        if (unpaid.compareTo(BigDecimal.ZERO) <= 0) {
            throw new BizException(400, "该订单已收清，无需再支付");
        }
        if (PROVIDER_WECHAT.equals(pv) && CHANNEL_JSAPI.equals(ch)
                && (openid == null || openid.isBlank())) {
            throw new BizException(400, "公众号支付缺少 openid，请重新进入商城");
        }

        PayOrder success = latestByStatus(orgId, orderId, STATUS_SUCCESS);
        if (success != null && unpaid.compareTo(BigDecimal.ZERO) <= 0) {
            // 幂等：订单已收清（无欠费）时直接回已有成功支付单；部分收款仍需为剩余欠费新建支付单
            return view(success, false);
        }
        PayOrder pending = latestPending(orgId, orderId);
        if (pending != null) {
            boolean expired = pending.getExpireAt() != null && pending.getExpireAt().isBefore(LocalDateTime.now());
            // 补录改价 / 收款时补选优惠后欠费会变：金额不一致的旧待支付单不能复用，否则二维码还是旧金额
            boolean sameAmount = EnrollmentService.nz(pending.getAmount()).compareTo(unpaid) == 0;
            if (!expired && sameAmount && pv.equals(providerOf(pending)) && ch.equals(pending.getChannel())
                    && pending.getPrepayId() != null) {
                // W15：重复点击「立即支付」复用同一 PREPAID 单，不产生多笔预支付；JSAPI 需重新带回调起参数
                return view(pending, CHANNEL_JSAPI.equals(ch));
            }
            closeInternal(pending, "MANUAL", false);
        }

        String outTradeNo = nextOutTradeNo();
        PayOrder payOrder = new PayOrder();
        payOrder.setOrgId(orgId);
        payOrder.setCampusId(campusId);
        payOrder.setProvider(pv);
        payOrder.setOrderId(order.getId());
        payOrder.setOutTradeNo(outTradeNo);
        payOrder.setChannel(ch);
        payOrder.setScene(scene == null || scene.isBlank() ? defaultScene(ch) : scene.trim().toUpperCase());
        payOrder.setAmount(unpaid);
        payOrder.setStatus(STATUS_CREATED);
        payOrder.setPayerOpenid(openid);
        payOrder.setExpireAt(LocalDateTime.now().plusHours(EXPIRE_HOURS));
        payOrder.setCreatedAt(LocalDateTime.now());
        payOrder.setUpdatedAt(LocalDateTime.now());
        if (PROVIDER_ALIPAY.equals(pv)) {
            AlipayConfigService.AlipayConfig acfg = alipayConfigService.config(orgId, campusId);
            payOrder.setMchId(acfg.appId());
            payOrderMapper.insert(payOrder);
            try {
                AlipayClient.PrepayResult result = alipayClient.prepay(acfg, outTradeNo,
                        order.getCourseName() == null ? "课程报名" : order.getCourseName(), ch, unpaid);
                payOrder.setPrepayId(PROVIDER_ALIPAY);
                payOrder.setCodeUrl(CHANNEL_H5.equals(ch) ? result.h5Url() : result.qrCode());
                payOrder.setStatus(STATUS_PREPAID);
                payOrder.setUpdatedAt(LocalDateTime.now());
                payOrderMapper.updateById(payOrder);
            } catch (AlipayClient.AlipayApiException e) {
                payOrder.setStatus(STATUS_FAILED);
                payOrder.setCloseReason(clip(e.getCode(), 32));
                payOrder.setUpdatedAt(LocalDateTime.now());
                payOrderMapper.updateById(payOrder);
                log.warn("alipay prepay failed order={} code={} msg={}", order.getId(), e.getCode(), e.getMessage());
                throw new BizException(400, "PAY_PREPAY_FAILED 发起支付失败：" + e.getMessage());
            }
            return view(payOrder, true);
        }
        PayConfigService.PayConfig cfg = payConfigService.config(orgId, campusId);
        payOrder.setMchId(cfg.mchId());
        payOrderMapper.insert(payOrder);
        try {
            WechatPayV3Client.PrepayResult result = client.prepay(cfg, outTradeNo,
                    order.getCourseName() == null ? "课程报名" : order.getCourseName(),
                    ch, payOrder.getScene(), openid, unpaid, clientIp);
            payOrder.setPrepayId(result.prepayId());
            // H5 存跳转地址，Native 存二维码内容；两者共用 code_url 列，按渠道解释
            payOrder.setCodeUrl(CHANNEL_H5.equals(ch) ? result.h5Url() : result.codeUrl());
            payOrder.setStatus(STATUS_PREPAID);
            payOrder.setUpdatedAt(LocalDateTime.now());
            payOrderMapper.updateById(payOrder);
        } catch (WechatPayV3Client.PayApiException e) {
            payOrder.setStatus(STATUS_FAILED);
            payOrder.setCloseReason(clip(e.getCode(), 32));
            payOrder.setUpdatedAt(LocalDateTime.now());
            payOrderMapper.updateById(payOrder);
            log.warn("wechat prepay failed order={} code={} msg={}", order.getId(), e.getCode(), e.getMessage());
            throw new BizException(400, "PAY_PREPAY_FAILED 发起支付失败：" + e.getMessage());
        }
        return view(payOrder, true);
    }

    /**
     * 商城 / 家长端预下单：有 openid 走 JSAPI，手机浏览器走 H5，PC 走 Native 扫码
     */
    public Map<String, Object> prepayForShop(Long orgId, Long orderId, String clientType, String openid, String ip) {
        String channel;
        if (openid != null && !openid.isBlank()) {
            channel = CHANNEL_JSAPI;
        } else if ("H5".equalsIgnoreCase(clientType)) {
            channel = CHANNEL_H5;
        } else {
            channel = CHANNEL_NATIVE;
        }
        String scene = CHANNEL_JSAPI.equals(channel) ? "MP" : ("H5".equals(channel) ? "H5" : "PC");
        return prepay(orgId, orderId, channel, scene, openid, ip);
    }

    public boolean onlineReady(Long orgId) {
        return payConfigService.onlineReady(orgId);
    }

    public boolean onlineReady(Long orgId, Long campusId) {
        return payConfigService.onlineReady(orgId, campusId);
    }

    /**
     * 订单归属校区：优先订单自己的 campus_id，其次学员所属校区，都没有按总部处理。
     * 这样历史订单（未落校区）仍能用总部商户号收款，其他校区默认不串到总部。
     */
    public Long resolveCampusId(Long orgId, EduOrder order) {
        if (order == null) {
            return PayConfigService.HQ_CAMPUS_ID;
        }
        if (order.getCampusId() != null) {
            return order.getCampusId();
        }
        if (order.getStudentId() != null) {
            com.qiming.ai.entity.Student student = studentMapper.selectById(order.getStudentId());
            if (student != null && student.getCampusId() != null) {
                return student.getCampusId();
            }
        }
        return PayConfigService.HQ_CAMPUS_ID;
    }

    // ==================== 支付回调 ====================

    /**
     * 微信支付成功回调（已验签解密）。返回 true 表示业务已处理或幂等重复，false 表示未知单。
     * 校验失败抛 PayApiException / BizException，由控制器映射 HTTP 状态码。
     */
    public void handleNotify(PayConfigService.PayConfig cfg, String plainJson,
                             com.fasterxml.jackson.databind.JsonNode json) {
        String mchId = json.path("mchid").asText("");
        if (!mchId.isBlank() && !mchId.equals(cfg.mchId())) {
            throw new BizException(400, "回调商户号与本机构配置不一致");
        }
        String appId = json.path("appid").asText("");
        if (!appId.isBlank() && cfg.appId() != null && !cfg.appId().isBlank() && !appId.equals(cfg.appId())) {
            throw new BizException(400, "回调 appid 与本机构配置不一致");
        }
        String outTradeNo = json.path("out_trade_no").asText("");
        String transactionId = json.path("transaction_id").asText("");
        String state = json.path("trade_state").asText("");
        BigDecimal amount = EnrollmentService.nz(BigDecimal.valueOf(json.path("amount").path("total").asLong(0))
                .movePointLeft(2));
        PayOrder payOrder = findByOutTradeNo(outTradeNo);
        if (payOrder == null) {
            // 未知单回调：返回 200 避免微信重推风暴，同时进对账差异
            Long orgId = payConfigService.findOrgByMchId(mchId);
            PayConfigService.PayConfig matched = payConfigService.findConfigByMchId(mchId);
            recordDiff(orgId, matched == null ? null : matched.campusId(), mchId, "LONG", outTradeNo,
                    transactionId, null, amount, null, "未知单回调：本地无对应支付单，请对账核实");
            log.error("wechat notify unknown out_trade_no={} txn={} mchid={}", outTradeNo, transactionId, mchId);
            return;
        }
        // 回调商户号必须与该支付单下单时使用的校区商户号一致，错配直接拒绝入账
        if (!mchId.isBlank() && payOrder.getMchId() != null && !payOrder.getMchId().isBlank()
                && !mchId.equals(payOrder.getMchId())) {
            recordDiff(payOrder.getOrgId(), payOrder.getCampusId(), payOrder.getMchId(), "LONG",
                    outTradeNo, transactionId, payOrder.getOrderId(), amount, payOrder.getAmount(),
                    "回调商户号与支付单商户号不一致，已拒绝入账，请核实是否跨商户回调");
            throw new BizException(400, "回调商户号与支付单商户号不一致，已拒绝");
        }
        if (!"SUCCESS".equals(state)) {
            log.info("wechat notify non-success outTradeNo={} state={}", outTradeNo, state);
            return;
        }
        handlePaidSuccess(payOrder.getOutTradeNo(), transactionId, amount, plainJson, "NOTIFY");
    }

    /**
     * 支付宝支付成功回调（已验签）。支付宝通知是 form 表单参数：
     * trade_status = TRADE_SUCCESS / TRADE_FINISHED 才算成功；app_id 必须与校区配置一致。
     * 未知单 / 跨应用回调与微信一致：记录差异证据，不改变业务状态。
     */
    public void handleAlipayNotify(AlipayConfigService.AlipayConfig cfg, Map<String, String> params) {
        if (params == null) {
            throw new BizException(400, "支付宝回调参数为空");
        }
        String appId = params.getOrDefault("app_id", "");
        if (!appId.isBlank() && cfg != null && cfg.appId() != null && !cfg.appId().isBlank()
                && !appId.equals(cfg.appId())) {
            throw new BizException(400, "回调 app_id 与校区配置不一致");
        }
        String outTradeNo = params.getOrDefault("out_trade_no", "");
        String tradeNo = params.getOrDefault("trade_no", "");
        String tradeStatus = params.getOrDefault("trade_status", "");
        BigDecimal amount = parseYuan(params.get("total_amount"));
        PayOrder payOrder = findByOutTradeNo(outTradeNo);
        if (payOrder == null) {
            String matchedAppId = appId.isBlank() && cfg != null ? cfg.appId() : appId;
            AlipayConfigService.AlipayConfig matched = cfg != null ? cfg
                    : alipayConfigService.findConfigByAppId(matchedAppId);
            Long orgId = matched == null ? null : matched.orgId();
            Long campusId = matched == null ? null : matched.campusId();
            recordDiff(orgId, campusId, matchedAppId, "LONG", outTradeNo, tradeNo, null, amount, null,
                    "支付宝未知单回调：本地无对应支付单，请对账核实");
            log.error("alipay notify unknown out_trade_no={} tradeNo={} appId={}", outTradeNo, tradeNo, matchedAppId);
            return;
        }
        if (!PROVIDER_ALIPAY.equals(providerOf(payOrder))) {
            throw new BizException(400, "非支付宝支付单收到支付宝回调，已拒绝");
        }
        if (!appId.isBlank() && payOrder.getMchId() != null && !payOrder.getMchId().isBlank()
                && !appId.equals(payOrder.getMchId())) {
            recordDiff(payOrder.getOrgId(), payOrder.getCampusId(), payOrder.getMchId(), "LONG",
                    outTradeNo, tradeNo, payOrder.getOrderId(), amount, payOrder.getAmount(),
                    "支付宝回调 app_id 与支付单不一致，已拒绝入账，请核实是否跨应用回调");
            throw new BizException(400, "回调 app_id 与支付单不一致，已拒绝");
        }
        if (!"TRADE_SUCCESS".equals(tradeStatus) && !"TRADE_FINISHED".equals(tradeStatus)) {
            log.info("alipay notify non-success outTradeNo={} status={}", outTradeNo, tradeStatus);
            return;
        }
        String raw;
        try {
            raw = objectMapper.writeValueAsString(params);
        } catch (Exception e) {
            raw = params.toString();
        }
        handlePaidSuccess(payOrder.getOutTradeNo(), tradeNo, amount, raw, "NOTIFY");
    }

    /**
     * 支付成功入账（回调 / 主动查单 / 对账补单共用）。
     * 状态条件更新 + 金额校验 + 业务联动在同一事务内，重复调用只生效一次。
     */
    @Transactional
    public void handlePaidSuccess(String outTradeNo, String transactionId, BigDecimal notifyAmount,
                                  String rawJson, String source) {
        PayOrder payOrder = findByOutTradeNo(outTradeNo);
        if (payOrder == null) {
            throw new BizException(404, "支付单不存在：" + outTradeNo);
        }
        withSystem(payOrder.getOrgId(), () -> {
            if (STATUS_SUCCESS.equals(payOrder.getStatus())) {
                if (Objects.equals(payOrder.getTransactionId(), transactionId)) {
                    // W5：重复回调直接成功，业务不重复执行
                    log.info("duplicate pay notify outTradeNo={}", outTradeNo);
                    return null;
                }
                recordDiff(payOrder, "AMOUNT", outTradeNo, transactionId, payOrder.getOrderId(),
                        notifyAmount, payOrder.getAmount(), "同一支付单收到不同微信单号，疑似串单");
                throw new BizException(500, "同一支付单收到不同微信支付单号，已记录告警");
            }
            if (STATUS_CLOSED.equals(payOrder.getStatus()) || STATUS_FAILED.equals(payOrder.getStatus())) {
                recordDiff(payOrder, "LONG", outTradeNo, transactionId, payOrder.getOrderId(),
                        notifyAmount, payOrder.getAmount(), "已关单 / 失败的支付单收到成功回调，请人工处理");
                return null;
            }
            LocalDateTime now = LocalDateTime.now();
            int updated = payOrderMapper.update(null, new LambdaUpdateWrapper<PayOrder>()
                    .eq(PayOrder::getId, payOrder.getId())
                    .in(PayOrder::getStatus, List.of(STATUS_CREATED, STATUS_PREPAID))
                    .set(PayOrder::getStatus, STATUS_SUCCESS)
                    .set(PayOrder::getTransactionId, transactionId)
                    .set(PayOrder::getPaidAt, now)
                    .set(PayOrder::getUpdatedAt, now)
                    .set(PayOrder::getRawNotify, sanitize(rawJson)));
            if (updated == 0) {
                PayOrder fresh = payOrderMapper.selectById(payOrder.getId());
                if (fresh != null && STATUS_SUCCESS.equals(fresh.getStatus())
                        && Objects.equals(fresh.getTransactionId(), transactionId)) {
                    return null;
                }
                throw new BizException(500, "支付单状态已被其它请求修改，请稍后重试");
            }
            // 金额校验：回调金额必须等于支付单金额（W7），不一致不置订单 PAID 并生成差异
            if (notifyAmount != null && notifyAmount.compareTo(EnrollmentService.nz(payOrder.getAmount())) != 0) {
                recordDiff(payOrder, "AMOUNT", outTradeNo, transactionId, payOrder.getOrderId(),
                        notifyAmount, payOrder.getAmount(), "回调金额与支付单金额不一致");
                throw new BizException(400, "回调金额与支付单金额不一致");
            }
            applyPaidBusiness(payOrder, source);
            return null;
        });
    }

    /**
     * 支付成功业务联动（规格 1.4.2 第 9 步 / 1.6 联动矩阵）：
     * 订单 PAID、座位 SOLD、课时发放、商城单自动合同 + 待办、报名成功消息。
     */
    private void applyPaidBusiness(PayOrder payOrder, String source) {
        EduOrder order = orderMapper.selectOne(new LambdaQueryWrapper<EduOrder>()
                .eq(EduOrder::getId, payOrder.getOrderId())
                .eq(EduOrder::getOrgId, payOrder.getOrgId())
                .last("for update"));
        if (order == null) {
            throw new BizException(404, "支付单关联订单不存在：" + payOrder.getOrderId());
        }
        if ("REFUNDED".equals(order.getStatus()) || "CANCELLED".equals(order.getStatus())) {
            recordDiff(payOrder, "LONG", payOrder.getOutTradeNo(), payOrder.getTransactionId(),
                    order.getId(), EnrollmentService.nz(payOrder.getAmount()), EnrollmentService.nz(order.getPaid()),
                    "订单已" + ("REFUNDED".equals(order.getStatus()) ? "退费" : "取消") + "后收到支付成功，请人工退款");
            return;
        }
        BigDecimal paidBefore = EnrollmentService.nz(order.getPaid());
        BigDecimal net = EnrollmentService.nz(order.getAmount())
                .subtract(EnrollmentService.nz(order.getDiscount())).max(BigDecimal.ZERO);
        BigDecimal incoming = EnrollmentService.nz(payOrder.getAmount());
        BigDecimal paidAfter = paidBefore.add(incoming);
        if (paidAfter.compareTo(net) > 0) {
            recordDiff(payOrder, "AMOUNT", payOrder.getOutTradeNo(), payOrder.getTransactionId(),
                    order.getId(), incoming, net.subtract(paidBefore).max(BigDecimal.ZERO),
                    "支付金额超过订单欠费，未入账，请人工核对");
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        String payMethod = PROVIDER_ALIPAY.equals(providerOf(payOrder)) ? "ALIPAY" : "WECHAT";
        order.setPaid(paidAfter);
        order.setPayMethod(payMethod);
        order.setPaidAt(now);
        order.setStatus(EnrollmentService.orderStatus(order));
        int rows = orderMapper.update(null, new LambdaUpdateWrapper<EduOrder>()
                .eq(EduOrder::getId, order.getId())
                .eq(EduOrder::getPaid, paidBefore)
                .set(EduOrder::getPaid, paidAfter)
                .set(EduOrder::getPayMethod, payMethod)
                .set(EduOrder::getPaidAt, now)
                .set(EduOrder::getStatus, order.getStatus()));
        if (rows == 0) {
            throw new BizException(500, "订单收款金额已变化，支付结果未入账，请人工核对");
        }
        // 同订单其它未支付的支付单关掉，避免家长重复付款
        payOrderMapper.update(null, new LambdaUpdateWrapper<PayOrder>()
                .eq(PayOrder::getOrderId, order.getId())
                .ne(PayOrder::getId, payOrder.getId())
                .in(PayOrder::getStatus, List.of(STATUS_CREATED, STATUS_PREPAID))
                .set(PayOrder::getStatus, STATUS_CLOSED)
                .set(PayOrder::getCloseReason, "MANUAL")
                .set(PayOrder::getUpdatedAt, now));
        if ("PAID".equals(order.getStatus())) {
            enrollmentService.activateOrderIfPaid(order);
            shopSeatService.onOrderPaid(order);
            notificationService.notifyStudent(order.getOrgId(), order.getStudentId(), "PAYMENT",
                    "报名成功", "订单 " + order.getOrderNo() + " 已支付 " + incoming.setScale(2,
                            java.math.RoundingMode.HALF_UP).toPlainString() + " 元，课时已到账。",
                    "ORDER", order.getId());
            // 报名成功通知：微信 → 短信 → 站内信，失败只落日志，不影响入账
            Map<String, String> vars = new LinkedHashMap<>();
            vars.put("courseName", order.getCourseName() == null ? "课程" : order.getCourseName());
            vars.put("lessons", String.valueOf(order.getLessons() == null ? 0 : order.getLessons()));
            vars.put("amount", incoming.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString());
            vars.put("campusName", "");
            vars.put("teacherName", "");
            messageService.sendToStudent("ENROLL_SUCCESS", order.getStudentId(), "ORDER", order.getId(), vars);
        }
        log.info("pay success applied outTradeNo={} order={} amount={} source={}",
                payOrder.getOutTradeNo(), order.getId(), incoming, source);
    }

    // ==================== 查单 / 关单 / 补偿 ====================

    public Map<String, Object> query(Long orgId, String outTradeNo, boolean activeQuery) {
        PayOrder payOrder = payOrderMapper.selectOne(new LambdaQueryWrapper<PayOrder>()
                .eq(PayOrder::getOrgId, orgId)
                .eq(PayOrder::getOutTradeNo, outTradeNo == null ? "" : outTradeNo.trim())
                .last("limit 1"));
        if (payOrder == null) {
            throw new BizException(404, "支付单不存在");
        }
        if (activeQuery && STATUS_PREPAID.equals(payOrder.getStatus())) {
            try {
                if (PROVIDER_ALIPAY.equals(providerOf(payOrder))) {
                    AlipayConfigService.AlipayConfig acfg = alipayConfigService.config(orgId, payOrder.getCampusId());
                    AlipayClient.QueryResult result = alipayClient.queryOrder(acfg, payOrder.getOutTradeNo());
                    if (result.success()) {
                        handlePaidSuccess(payOrder.getOutTradeNo(), result.tradeNo(), result.amount(),
                                result.raw(), "QUERY");
                        payOrder = payOrderMapper.selectById(payOrder.getId());
                    }
                } else {
                    PayConfigService.PayConfig cfg = payConfigService.config(orgId, payOrder.getCampusId());
                    WechatPayV3Client.QueryResult result = client.queryOrder(cfg, payOrder.getOutTradeNo());
                    if (result.success()) {
                        handlePaidSuccess(payOrder.getOutTradeNo(), result.transactionId(), result.amount(),
                                result.raw(), "QUERY");
                        payOrder = payOrderMapper.selectById(payOrder.getId());
                    }
                }
            } catch (Exception e) {
                log.warn("active query failed outTradeNo={} reason={}", outTradeNo, e.getMessage());
            }
        }
        return view(payOrder, false);
    }

    public Map<String, Object> close(Long orgId, String outTradeNo, String reason) {
        PayOrder payOrder = payOrderMapper.selectOne(new LambdaQueryWrapper<PayOrder>()
                .eq(PayOrder::getOrgId, orgId)
                .eq(PayOrder::getOutTradeNo, outTradeNo == null ? "" : outTradeNo.trim())
                .last("limit 1"));
        if (payOrder == null) {
            throw new BizException(404, "支付单不存在");
        }
        if (STATUS_SUCCESS.equals(payOrder.getStatus())) {
            throw new BizException(400, "支付已成功，不能关单");
        }
        String closeReason = reason == null || reason.isBlank() ? "USER_CANCEL" : reason.trim().toUpperCase();
        closeInternal(payOrder, closeReason, true);
        return view(payOrderMapper.selectById(payOrder.getId()), false);
    }

    /**
     * 关单：先调微信关单（失败不阻断本地状态），再条件更新本地状态；
     * 超时 / 释放座位场景同时取消未支付订单并释放座位。
     */
    private void closeInternal(PayOrder payOrder, String reason, boolean releaseOrder) {
        try {
            if (PROVIDER_ALIPAY.equals(providerOf(payOrder))) {
                AlipayConfigService.AlipayConfig acfg = alipayConfigService.config(payOrder.getOrgId(),
                        payOrder.getCampusId());
                alipayClient.closeOrder(acfg, payOrder.getOutTradeNo());
            } else {
                PayConfigService.PayConfig cfg = payConfigService.config(payOrder.getOrgId(), payOrder.getCampusId());
                client.closeOrder(cfg, payOrder.getOutTradeNo());
            }
        } catch (Exception e) {
            log.warn("close order failed provider={} outTradeNo={} reason={}",
                    providerOf(payOrder), payOrder.getOutTradeNo(), e.getMessage());
        }
        int rows = payOrderMapper.update(null, new LambdaUpdateWrapper<PayOrder>()
                .eq(PayOrder::getId, payOrder.getId())
                .in(PayOrder::getStatus, List.of(STATUS_CREATED, STATUS_PREPAID))
                .set(PayOrder::getStatus, STATUS_CLOSED)
                .set(PayOrder::getCloseReason, reason)
                .set(PayOrder::getUpdatedAt, LocalDateTime.now()));
        if (rows > 0 && releaseOrder && ("TIMEOUT".equals(reason) || "SEAT_RELEASE".equals(reason))) {
            withSystem(payOrder.getOrgId(), () -> {
                EduOrder order = orderMapper.selectById(payOrder.getOrderId());
                if (order != null && EnrollmentService.nz(order.getPaid()).compareTo(BigDecimal.ZERO) == 0) {
                    shopSeatService.releaseByOrder(order.getId(), "支付超时释放座位");
                    try {
                        enrollmentService.cancelUnpaidOrder(order, null);
                    } catch (Exception e) {
                        log.warn("cancel unpaid order after pay timeout failed order={} reason={}",
                                order.getId(), e.getMessage());
                    }
                }
                return null;
            });
        }
    }

    /**
     * 主动查单补偿：支付成功但回调丢失时，2 分钟内拉齐业务状态（W8）。
     * 只查 30 分钟内的 PREPAID 单；mock 联调可传 immediate 跳过 1 分钟间隔。
     */
    public Map<String, Object> compensate() {
        return compensate(false);
    }

    public Map<String, Object> compensateForMock() {
        return compensate(true);
    }

    private Map<String, Object> compensate(boolean immediate) {
        LocalDateTime now = LocalDateTime.now();
        List<PayOrder> pending = payOrderMapper.selectList(new LambdaQueryWrapper<PayOrder>()
                .eq(PayOrder::getStatus, STATUS_PREPAID)
                .ge(PayOrder::getCreatedAt, now.minusMinutes(30))
                .le(PayOrder::getUpdatedAt, immediate ? now : now.minusMinutes(1))
                .orderByAsc(PayOrder::getId).last("limit 50"));
        int checked = 0;
        int fixed = 0;
        for (PayOrder payOrder : pending) {
            checked++;
            try {
                if (PROVIDER_ALIPAY.equals(providerOf(payOrder))) {
                    AlipayConfigService.AlipayConfig acfg = alipayConfigService.config(payOrder.getOrgId(),
                            payOrder.getCampusId());
                    if (!acfg.payReady()) {
                        checked--;
                        continue;
                    }
                    AlipayClient.QueryResult result = alipayClient.queryOrder(acfg, payOrder.getOutTradeNo());
                    if (result.success()) {
                        handlePaidSuccess(payOrder.getOutTradeNo(), result.tradeNo(), result.amount(),
                                result.raw(), "COMPENSATE");
                        fixed++;
                    }
                } else {
                    PayConfigService.PayConfig cfg = payConfigService.config(payOrder.getOrgId(), payOrder.getCampusId());
                    if (!cfg.ready() && !cfg.mockEnabled()) {
                        checked--;
                        continue;
                    }
                    WechatPayV3Client.QueryResult result = client.queryOrder(cfg, payOrder.getOutTradeNo());
                    if (result.success()) {
                        handlePaidSuccess(payOrder.getOutTradeNo(), result.transactionId(), result.amount(),
                                result.raw(), "COMPENSATE");
                        fixed++;
                    }
                }
            } catch (Exception e) {
                log.warn("compensate query failed outTradeNo={} reason={}", payOrder.getOutTradeNo(), e.getMessage());
            }
        }
        return Map.of("checked", checked, "fixed", fixed);
    }

    /**
     * 预支付过期关单：PREPAID 超过 2 小时且仍未支付，关单并释放座位
     */
    public Map<String, Object> expirePrepaid() {
        List<PayOrder> expired = payOrderMapper.selectList(new LambdaQueryWrapper<PayOrder>()
                .eq(PayOrder::getStatus, STATUS_PREPAID)
                .isNotNull(PayOrder::getExpireAt)
                .lt(PayOrder::getExpireAt, LocalDateTime.now())
                .orderByAsc(PayOrder::getId).last("limit 50"));
        int closed = 0;
        for (PayOrder payOrder : expired) {
            closeInternal(payOrder, "TIMEOUT", true);
            closed++;
        }
        return Map.of("closed", closed);
    }

    // ==================== 查询 / 工具 ====================

    public PayOrder findByOutTradeNo(String outTradeNo) {
        if (outTradeNo == null || outTradeNo.isBlank()) {
            return null;
        }
        return payOrderMapper.selectOne(new LambdaQueryWrapper<PayOrder>()
                .eq(PayOrder::getOutTradeNo, outTradeNo.trim()).last("limit 1"));
    }

    public List<PayOrder> listByOrder(Long orgId, Long orderId) {
        if (orderId == null) {
            return List.of();
        }
        return payOrderMapper.selectList(new LambdaQueryWrapper<PayOrder>()
                .eq(PayOrder::getOrgId, orgId)
                .eq(PayOrder::getOrderId, orderId)
                .orderByDesc(PayOrder::getId));
    }

    public PayOrder latestSuccess(Long orgId, Long orderId) {
        return latestByStatus(orgId, orderId, STATUS_SUCCESS);
    }

    public PayOrder latestOfOrder(Long orgId, Long orderId) {
        return payOrderMapper.selectOne(new LambdaQueryWrapper<PayOrder>()
                .eq(PayOrder::getOrgId, orgId)
                .eq(PayOrder::getOrderId, orderId)
                .orderByDesc(PayOrder::getId).last("limit 1"));
    }

    private PayOrder latestByStatus(Long orgId, Long orderId, String status) {
        return payOrderMapper.selectOne(new LambdaQueryWrapper<PayOrder>()
                .eq(PayOrder::getOrgId, orgId)
                .eq(PayOrder::getOrderId, orderId)
                .eq(PayOrder::getStatus, status)
                .orderByDesc(PayOrder::getId).last("limit 1"));
    }

    private PayOrder latestPending(Long orgId, Long orderId) {
        return payOrderMapper.selectOne(new LambdaQueryWrapper<PayOrder>()
                .eq(PayOrder::getOrgId, orgId)
                .eq(PayOrder::getOrderId, orderId)
                .in(PayOrder::getStatus, List.of(STATUS_CREATED, STATUS_PREPAID))
                .orderByDesc(PayOrder::getId).last("limit 1"));
    }

    public Map<String, Object> view(PayOrder payOrder, boolean withPayParams) {
        String provider = providerOf(payOrder);
        boolean alipay = PROVIDER_ALIPAY.equals(provider);
        PayConfigService.PayConfig cfg = alipay ? null
                : payConfigService.config(payOrder.getOrgId(), payOrder.getCampusId());
        boolean mock = alipay
                ? alipayConfigService.mockEnabled(payOrder.getOrgId(), payOrder.getCampusId())
                : cfg.mockEnabled();
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("payOrderId", payOrder.getId());
        view.put("provider", provider);
        view.put("orderId", payOrder.getOrderId());
        view.put("campusId", payOrder.getCampusId());
        view.put("campusName", payConfigService.campusLabel(payOrder.getOrgId(), payOrder.getCampusId()));
        view.put("mchId", payOrder.getMchId());
        view.put("outTradeNo", payOrder.getOutTradeNo());
        view.put("transactionId", payOrder.getTransactionId());
        view.put("channel", payOrder.getChannel());
        view.put("scene", payOrder.getScene());
        view.put("amount", EnrollmentService.nz(payOrder.getAmount()));
        view.put("refunded", EnrollmentService.nz(payOrder.getRefunded()));
        view.put("status", payOrder.getStatus());
        view.put("prepayId", payOrder.getPrepayId());
        view.put("codeUrl", payOrder.getCodeUrl());
        view.put("expireAt", payOrder.getExpireAt());
        view.put("createdAt", payOrder.getCreatedAt());
        view.put("paidAt", payOrder.getPaidAt());
        view.put("mock", mock);
        boolean fullyRefunded = STATUS_SUCCESS.equals(payOrder.getStatus())
                && EnrollmentService.nz(payOrder.getRefunded()).compareTo(EnrollmentService.nz(payOrder.getAmount())) >= 0;
        view.put("refundStatus", fullyRefunded ? "REFUNDED"
                : (EnrollmentService.nz(payOrder.getRefunded()).compareTo(BigDecimal.ZERO) > 0 ? "PARTIAL_REFUNDED" : "NONE"));
        view.put("tip", fullyRefunded ? "该笔支付已全额退款"
                : switch (payOrder.getStatus() == null ? "" : payOrder.getStatus()) {
            case STATUS_SUCCESS -> "支付已完成，课时已到账";
            case STATUS_PREPAID -> "请尽快完成支付，超时后支付单将关闭";
            case STATUS_CLOSED -> "支付已关闭，可重新发起支付";
            case STATUS_FAILED -> "支付未完成，可重新发起支付";
            default -> "支付结果确认中";
        });
        String qrImage = null;
        if (CHANNEL_NATIVE.equals(payOrder.getChannel())
                && payOrder.getCodeUrl() != null && !payOrder.getCodeUrl().isBlank()) {
            try {
                String qrContent = payOrder.getCodeUrl();
                // 支付宝电脑网站支付收银台链接很长（带签名），直接编进二维码会过密难扫；改用短链 302 跳转
                if (alipay && qrContent.startsWith("https://openapi.alipay.com/gateway.do")) {
                    qrContent = alipayConfigService.publicBaseUrl() + "/api/pay/alipay/redirect/" + payOrder.getOutTradeNo();
                }
                byte[] png = qrCodeService.png(qrContent, 360);
                qrImage = "data:image/png;base64," + Base64.getEncoder().encodeToString(png);
            } catch (Exception e) {
                log.warn("pay qr image failed: {}", e.getMessage());
            }
        }
        view.put("qrImage", qrImage);
        view.put("h5Url", CHANNEL_H5.equals(payOrder.getChannel()) ? payOrder.getCodeUrl() : null);
        if (withPayParams && !alipay && CHANNEL_JSAPI.equals(payOrder.getChannel()) && payOrder.getPrepayId() != null) {
            try {
                view.put("jsapi", client.jsapiParams(cfg, payOrder.getPrepayId()));
            } catch (Exception e) {
                view.put("jsapi", null);
            }
        }
        return view;
    }

    // ==================== 内部工具 ====================

    private void recordDiff(PayOrder payOrder, String diffType, String outTradeNo, String transactionId,
                            Long orderId, BigDecimal wechatAmount, BigDecimal localAmount, String remark) {
        // 独立事务：金额不一致会回滚业务事务，但差异证据必须落库
        payAlertService.recordDiff(payOrder.getOrgId(), payOrder.getCampusId(), payOrder.getMchId(),
                diffType, outTradeNo, transactionId, orderId, wechatAmount, localAmount, remark);
    }

    private void recordDiff(Long orgId, Long campusId, String mchId, String diffType, String outTradeNo,
                            String transactionId, Long orderId, BigDecimal wechatAmount,
                            BigDecimal localAmount, String remark) {
        payAlertService.recordDiff(orgId, campusId, mchId, diffType, outTradeNo, transactionId,
                orderId, wechatAmount, localAmount, remark);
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

    private String sanitize(String raw) {
        if (raw == null) {
            return null;
        }
        // 脱敏：去掉 openid 明文，保留其余字段（合规要求，规格 1.7 日志）
        String value = raw.replaceAll("(\"openid\"\\s*:\\s*\")[^\"]*(\")", "$1****$2");
        value = value.replaceAll("(\"payer_openid\"\\s*:\\s*\")[^\"]*(\")", "$1****$2");
        return value.length() <= 8000 ? value : value.substring(0, 8000);
    }

    private <T> T withSystem(Long orgId, Supplier<T> action) {
        LoginUser previous = null;
        try {
            previous = UserContext.get();
        } catch (BizException ignored) {
            previous = null;
        }
        Long previousCampus = CampusContext.get();
        Long operator = financeOf(orgId);
        UserContext.set(new LoginUser(operator, orgId, "支付回调", "SYSTEM"));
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

    private String normalizeChannel(String channel, String provider) {
        String value = channel == null ? "" : channel.trim().toUpperCase();
        if (!List.of(CHANNEL_JSAPI, CHANNEL_H5, CHANNEL_NATIVE).contains(value)) {
            throw new BizException(400, "支付方式只支持 JSAPI / H5 / NATIVE");
        }
        if (PROVIDER_ALIPAY.equals(provider) && CHANNEL_JSAPI.equals(value)) {
            throw new BizException(400, "支付宝暂不支持公众号 JSAPI 支付，请使用扫码（NATIVE）或手机浏览器（H5）");
        }
        return value;
    }

    private static String normalizeProvider(String provider) {
        String value = provider == null ? "" : provider.trim().toUpperCase();
        if (value.isBlank() || PROVIDER_WECHAT.equals(value)) {
            return PROVIDER_WECHAT;
        }
        if (PROVIDER_ALIPAY.equals(value)) {
            return PROVIDER_ALIPAY;
        }
        throw new BizException(400, "支付渠道只支持 WECHAT / ALIPAY");
    }

    /** 支付单渠道：历史数据 provider 为空按 WECHAT 处理 */
    public static String providerOf(PayOrder payOrder) {
        if (payOrder == null || payOrder.getProvider() == null || payOrder.getProvider().isBlank()) {
            return PROVIDER_WECHAT;
        }
        return payOrder.getProvider().trim().toUpperCase();
    }

    private static BigDecimal parseYuan(String text) {
        try {
            return new BigDecimal(text == null || text.isBlank() ? "0" : text.trim());
        } catch (Exception e) {
            return BigDecimal.ZERO;
        }
    }

    private String defaultScene(String channel) {
        return switch (channel) {
            case CHANNEL_JSAPI -> "MP";
            case CHANNEL_H5 -> "H5";
            default -> "PC";
        };
    }

    private static String nextOutTradeNo() {
        return "P" + LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMddHHmmss"))
                + String.format("%04d", new java.util.Random().nextInt(10000));
    }

    private static String clip(String text, int max) {
        if (text == null) {
            return null;
        }
        return text.length() <= max ? text : text.substring(0, max);
    }

    /** 供对账 / 补偿任务读取待处理支付单 */
    public List<PayOrder> pendingBetween(LocalDateTime from, LocalDateTime to) {
        return new ArrayList<>(payOrderMapper.selectList(new LambdaQueryWrapper<PayOrder>()
                .in(PayOrder::getStatus, List.of(STATUS_CREATED, STATUS_PREPAID))
                .ge(PayOrder::getCreatedAt, from).le(PayOrder::getCreatedAt, to)));
    }

    /** mock：标记渠道侧已收款（仅本地联调），按支付单渠道落到微信 / 支付宝 mock */
    public void mockMarkPaid(String outTradeNo, BigDecimal amount) {
        PayOrder payOrder = findByOutTradeNo(outTradeNo);
        if (payOrder != null && PROVIDER_ALIPAY.equals(providerOf(payOrder))) {
            alipayClient.markMockPaid(outTradeNo, amount);
            return;
        }
        client.markMockPaid(outTradeNo, amount);
    }
}
