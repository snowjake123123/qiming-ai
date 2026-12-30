package com.qiming.ai.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.EduOrder;
import com.qiming.ai.entity.PayOrder;
import com.qiming.ai.entity.Student;
import com.qiming.ai.mapper.EduOrderMapper;
import com.qiming.ai.mapper.StudentMapper;
import com.qiming.ai.service.AlipayClient;
import com.qiming.ai.service.AlipayConfigService;
import com.qiming.ai.service.PayConfigService;
import com.qiming.ai.service.PayOrderService;
import com.qiming.ai.service.PayRefundService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 微信支付：配置、下单、查单、关单与本地 mock 联调入口（规格 1.2 / 1.4）。
 * 密钥只写不读，配置视图只回显掩码。
 */
@RestController
@RequestMapping("/api/pay")
@RequiredArgsConstructor
public class PayController {

    private final PayConfigService payConfigService;
    private final AlipayConfigService alipayConfigService;
    private final PayOrderService payOrderService;
    private final PayRefundService payRefundService;
    private final com.qiming.ai.service.PayReconcileService payReconcileService;
    private final ScopeService scopeService;
    private final EduOrderMapper orderMapper;
    private final StudentMapper studentMapper;
    private final com.fasterxml.jackson.databind.ObjectMapper objectMapper;

    public record PrepayRequest(Long orderId, String channel, String scene, String openid, String provider) {
    }

    public record MockPayRequest(String outTradeNo, BigDecimal amount, String mchid) {
    }

    public record MockRefundRequest(String outRefundNo, Boolean success, String reason) {
    }

    /**
     * 支付配置：仅校长 / 平台管理员可维护。campusId 不传时取请求头校区，再回退总部。
     */
    @GetMapping("/config")
    public Result<Map<String, Object>> config(@org.springframework.web.bind.annotation.RequestParam(required = false) Long campusId) {
        requireManager();
        return Result.ok(payConfigService.view(UserContext.orgId(), resolveCampus(campusId)));
    }

    @PutMapping("/config")
    public Result<Map<String, Object>> saveConfig(@RequestBody Map<String, Object> body) {
        requireManager();
        Long campusId = body == null || body.get("campusId") == null
                ? resolveCampus(null) : Long.parseLong(String.valueOf(body.get("campusId")));
        return Result.ok(payConfigService.save(UserContext.orgId(), campusId, body));
    }

    /**
     * 逐校区自检：不保存配置，只检查该校区当前是否可以下单 / 退款
     */
    @PostMapping("/config/self-check")
    public Result<Map<String, Object>> selfCheckConfig(
            @org.springframework.web.bind.annotation.RequestParam(required = false) Long campusId) {
        requireManager();
        return Result.ok(payConfigService.selfCheckCampus(UserContext.orgId(), resolveCampus(campusId)));
    }

    /**
     * 从总部复制配置到指定校区（密钥按密文复制，不回显）
     */
    @PostMapping("/config/copy-hq")
    public Result<Map<String, Object>> copyFromHq(@RequestBody(required = false) Map<String, Object> body) {
        requireManager();
        Long campusId = body == null || body.get("campusId") == null
                ? resolveCampus(null) : Long.parseLong(String.valueOf(body.get("campusId")));
        return Result.ok(payConfigService.copyFromHq(UserContext.orgId(), campusId));
    }

    /**
     * 刷新平台证书（运维按钮）：下载微信最新平台证书并解密保存
     */
    @PostMapping("/config/refresh-cert")
    public Result<Map<String, Object>> refreshCert(
            @org.springframework.web.bind.annotation.RequestParam(required = false) Long campusId) {
        requireManager();
        return Result.ok(payConfigService.refreshPlatformCert(UserContext.orgId(), resolveCampus(campusId)));
    }

    // ==================== 支付宝校区级配置（新版校区级支付体系） ====================

    @GetMapping("/alipay-config")
    public Result<Map<String, Object>> alipayConfig(
            @org.springframework.web.bind.annotation.RequestParam(required = false) Long campusId) {
        requireManager();
        return Result.ok(alipayConfigService.view(UserContext.orgId(), resolveCampus(campusId)));
    }

    @PutMapping("/alipay-config")
    public Result<Map<String, Object>> saveAlipayConfig(@RequestBody Map<String, Object> body) {
        requireManager();
        Long campusId = body == null || body.get("campusId") == null
                ? resolveCampus(null) : Long.parseLong(String.valueOf(body.get("campusId")));
        return Result.ok(alipayConfigService.save(UserContext.orgId(), campusId, body));
    }

    @PostMapping("/alipay-config/self-check")
    public Result<Map<String, Object>> selfCheckAlipayConfig(
            @org.springframework.web.bind.annotation.RequestParam(required = false) Long campusId) {
        requireManager();
        return Result.ok(alipayConfigService.selfCheckCampus(UserContext.orgId(), resolveCampus(campusId)));
    }

    @PostMapping("/alipay-config/copy-hq")
    public Result<Map<String, Object>> copyAlipayFromHq(@RequestBody(required = false) Map<String, Object> body) {
        requireManager();
        Long campusId = body == null || body.get("campusId") == null
                ? resolveCampus(null) : Long.parseLong(String.valueOf(body.get("campusId")));
        return Result.ok(alipayConfigService.copyFromHq(UserContext.orgId(), campusId));
    }

    /**
     * 可选支付方式：前端据此隐藏未配置的在线支付入口（W1）。
     * 传 orderId 按订单所属校区判断；否则按 campusId / 请求头校区；都没有则取已启用校区并集。
     */
    @GetMapping("/channels")
    public Result<Map<String, Object>> channels(
            @org.springframework.web.bind.annotation.RequestParam(required = false) Long campusId,
            @org.springframework.web.bind.annotation.RequestParam(required = false) Long orderId) {
        if (orderId != null) {
            EduOrder order = orderMapper.selectOne(new LambdaQueryWrapper<EduOrder>()
                    .eq(EduOrder::getId, orderId).eq(EduOrder::getOrgId, UserContext.orgId()).last("limit 1"));
            if (order != null) {
                return Result.ok(payConfigService.channels(UserContext.orgId(),
                        payOrderService.resolveCampusId(UserContext.orgId(), order)));
            }
        }
        Long resolved = campusId != null ? campusId : com.qiming.ai.common.CampusContext.get();
        return Result.ok(payConfigService.channels(UserContext.orgId(), resolved));
    }

    /**
     * 预下单：PC 收银台 Native 扫码，家长端 JSAPI / H5
     */
    @PostMapping("/prepay")
    public Result<Map<String, Object>> prepay(@RequestBody PrepayRequest request) {
        requireOrderAccess(request.orderId());
        return Result.ok(payOrderService.prepay(UserContext.orgId(), request.orderId(),
                request.channel(), request.scene(), request.openid(), null, request.provider()));
    }

    /**
     * 查单：前端支付结果轮询；active=true 时顺带主动查单补偿
     */
    @GetMapping("/orders/{outTradeNo}")
    public Result<Map<String, Object>> query(@PathVariable String outTradeNo) {
        PayOrder payOrder = payOrderService.findByOutTradeNo(outTradeNo);
        if (payOrder == null || !payOrder.getOrgId().equals(UserContext.orgId())) {
            throw new BizException(404, "支付单不存在");
        }
        requireOrderAccess(payOrder.getOrderId());
        return Result.ok(payOrderService.query(UserContext.orgId(), outTradeNo, true));
    }

    @PostMapping("/orders/{outTradeNo}/close")
    public Result<Map<String, Object>> close(@PathVariable String outTradeNo) {
        PayOrder payOrder = payOrderService.findByOutTradeNo(outTradeNo);
        if (payOrder == null || !payOrder.getOrgId().equals(UserContext.orgId())) {
            throw new BizException(404, "支付单不存在");
        }
        requireOrderAccess(payOrder.getOrderId());
        return Result.ok(payOrderService.close(UserContext.orgId(), outTradeNo, "USER_CANCEL"));
    }

    /**
     * 订单的支付 / 退款单：订单详情展示每一次支付尝试
     */
    @GetMapping("/orders")
    public Result<Map<String, Object>> byOrder(@org.springframework.web.bind.annotation.RequestParam Long orderId) {
        requireOrderAccess(orderId);
        Map<String, Object> view = new LinkedHashMap<>();
        List<PayOrder> payOrders = payOrderService.listByOrder(UserContext.orgId(), orderId);
        view.put("payOrders", payOrders.stream().map(item -> payOrderService.view(item, false)).toList());
        view.put("refunds", payRefundService.listByOrder(UserContext.orgId(), orderId));
        return Result.ok(view);
    }

    /**
     * 支付宝电脑网站支付二维码落地页（公开接口，无需登录）：扫码后 302 跳到支付宝收银台。
     * 二维码里只放短链，避免把几百字符的签名收银台 URL 直接编进二维码导致过密扫不出。
     */
    @GetMapping("/alipay/redirect/{outTradeNo}")
    public org.springframework.http.ResponseEntity<String> alipayRedirect(@PathVariable String outTradeNo) {
        PayOrder payOrder = payOrderService.findByOutTradeNo(outTradeNo);
        boolean usable = payOrder != null
                && PayOrderService.PROVIDER_ALIPAY.equals(PayOrderService.providerOf(payOrder))
                && PayOrderService.CHANNEL_NATIVE.equals(payOrder.getChannel())
                && payOrder.getCodeUrl() != null
                && payOrder.getCodeUrl().startsWith("https://openapi.alipay.com/gateway.do?")
                && (PayOrderService.STATUS_CREATED.equals(payOrder.getStatus())
                || PayOrderService.STATUS_PREPAID.equals(payOrder.getStatus()));
        if (!usable) {
            return org.springframework.http.ResponseEntity.status(org.springframework.http.HttpStatus.GONE)
                    .contentType(new org.springframework.http.MediaType("text", "html", java.nio.charset.StandardCharsets.UTF_8))
                    .body("<!doctype html><meta charset=\"utf-8\"><title>支付单已失效</title>"
                            + "<p style=\"font-family:sans-serif;padding:24px\">支付单已失效或已完成支付，请回到校区页面刷新订单状态。</p>");
        }
        return org.springframework.http.ResponseEntity.status(org.springframework.http.HttpStatus.FOUND)
                .location(java.net.URI.create(payOrder.getCodeUrl())).build();
    }

    // ==================== mock（仅本地 profile + 配置开关） ====================

    /** 模拟「家长在微信完成支付」，随后由主动查单补偿或 mock notify 拉齐业务 */
    @PostMapping("/mock/pay")
    public Result<Map<String, Object>> mockPay(@RequestBody MockPayRequest request) {
        requireManager();
        requireMock();
        PayOrder payOrder = requirePayOrder(request.outTradeNo());
        BigDecimal amount = request.amount() == null ? payOrder.getAmount() : request.amount();
        payOrderService.mockMarkPaid(payOrder.getOutTradeNo(), amount);
        return Result.ok(Map.of("outTradeNo", payOrder.getOutTradeNo(), "markedPaid", true));
    }

    /**
     * 模拟支付成功回调（不验签）：用于重复回调 W5、金额不一致 W7、商户号错配的本地验证。
     * 传 mchid 时按该商户号定位校区配置；不传则用支付单自己的校区配置。
     */
    @PostMapping("/mock/notify")
    public Result<Map<String, Object>> mockNotify(@RequestBody MockPayRequest request) {
        requireManager();
        requireMock();
        PayOrder payOrder = requirePayOrder(request.outTradeNo());
        BigDecimal amount = request.amount() == null ? payOrder.getAmount() : request.amount();
        if (PayOrderService.PROVIDER_ALIPAY.equals(PayOrderService.providerOf(payOrder))) {
            AlipayConfigService.AlipayConfig acfg = alipayConfigService.config(payOrder.getOrgId(),
                    payOrder.getCampusId());
            Map<String, String> params = new LinkedHashMap<>();
            params.put("app_id", acfg.appId() == null ? "" : acfg.appId());
            params.put("out_trade_no", payOrder.getOutTradeNo());
            params.put("trade_no", "MOCKALI" + payOrder.getOutTradeNo());
            params.put("trade_status", "TRADE_SUCCESS");
            params.put("total_amount", amount.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString());
            params.put("notify_type", "trade_status_sync");
            payOrderService.handleAlipayNotify(acfg, params);
            return Result.ok(payOrderService.query(payOrder.getOrgId(), payOrder.getOutTradeNo(), false));
        }
        PayConfigService.PayConfig cfg;
        if (request.mchid() == null || request.mchid().isBlank()) {
            cfg = payConfigService.config(payOrder.getOrgId(), payOrder.getCampusId());
        } else {
            cfg = payConfigService.findConfigByMchId(request.mchid().trim());
            if (cfg == null) {
                throw new BizException(400, "回调商户号未匹配任何校区配置，已拒绝");
            }
        }
        String mchid = request.mchid() == null || request.mchid().isBlank() ? cfg.mchId() : request.mchid().trim();
        String plain = "{\"out_trade_no\":\"" + payOrder.getOutTradeNo() + "\",\"mchid\":\"" + mchid
                + "\",\"appid\":\"" + (cfg.appId() == null ? "" : cfg.appId())
                + "\",\"transaction_id\":\"MOCKTXN" + payOrder.getOutTradeNo()
                + "\",\"trade_state\":\"SUCCESS\",\"amount\":{\"total\":"
                + amount.movePointRight(2).setScale(0, java.math.RoundingMode.HALF_UP).longValue() + "}}";
        try {
            payOrderService.handleNotify(cfg, plain, objectMapper.readTree(plain));
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new BizException(500, "模拟回调报文构造失败");
        }
        return Result.ok(payOrderService.query(payOrder.getOrgId(), payOrder.getOutTradeNo(), false));
    }

    /** 模拟退款结果回调（W9 / W10 / W11） */
    @PostMapping("/mock/refund-notify")
    public Result<Map<String, Object>> mockRefundNotify(@RequestBody MockRefundRequest request) {
        requireManager();
        requireMock();
        return Result.ok(payRefundService.mockNotify(request.outRefundNo(),
                !Boolean.FALSE.equals(request.success()), request.reason()));
    }

    /** 立即跑一次主动查单补偿 + 预支付过期关单（W8） */
    @PostMapping("/mock/compensate")
    public Result<Map<String, Object>> mockCompensate() {
        requireManager();
        requireMock();
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("compensate", payOrderService.compensateForMock());
        view.put("expired", payOrderService.expirePrepaid());
        view.put("refundCompensate", payRefundService.compensate());
        return Result.ok(view);
    }

    public record MockBillRequest(String billDate, String outTradeNo, String transactionId,
                                  BigDecimal amount, Long orderId, Long campusId) {
    }

    /** 注入一条「微信侧才有」的账单行，用于复现长款 / 金额不符（仅本地 mock） */
    @PostMapping("/mock/reconcile/bill")
    public Result<Map<String, Object>> mockBill(@RequestBody MockBillRequest request) {
        requireManager();
        requireMock();
        if (request.outTradeNo() == null || request.outTradeNo().isBlank() || request.amount() == null) {
            throw new BizException(400, "请填写商户单号与金额");
        }
        java.time.LocalDate date;
        try {
            date = request.billDate() == null || request.billDate().isBlank()
                    ? java.time.LocalDate.now() : java.time.LocalDate.parse(request.billDate().trim());
        } catch (Exception e) {
            throw new BizException(400, "账单日期格式应为 yyyy-MM-dd");
        }
        payReconcileService.injectMockBillRow(UserContext.orgId(),
                request.campusId() == null ? resolveCampus(null) : request.campusId(), date,
                new com.qiming.ai.service.PayReconcileService.BillRow(request.outTradeNo().trim(),
                        request.transactionId() == null ? "MOCKTXN" + request.outTradeNo().trim()
                                : request.transactionId(),
                        "SUCCESS", request.amount(), BigDecimal.ZERO, request.orderId()));
        return Result.ok(Map.of("injected", true, "billDate", date.toString(),
                "outTradeNo", request.outTradeNo().trim()));
    }

    // ==================== 内部 ====================

    private void requireManager() {
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin()) {
            throw new BizException(403, "仅校长或平台管理员可维护支付配置");
        }
    }

    private void requireMock() {
        boolean any = payConfigService.enabledCampusConfigs().stream()
                .anyMatch(cfg -> cfg.mockEnabled() && java.util.Objects.equals(cfg.orgId(), UserContext.orgId()));
        if (!any) {
            any = alipayConfigService.hasMockEnabled(UserContext.orgId());
        }
        if (!any) {
            throw new BizException(404, "模拟支付未开启");
        }
    }

    /** 未显式传校区时：请求头校区 → 总部 */
    private Long resolveCampus(Long campusId) {
        if (campusId != null) {
            return campusId;
        }
        Long header = com.qiming.ai.common.CampusContext.get();
        return header == null ? PayConfigService.HQ_CAMPUS_ID : header;
    }

    private PayOrder requirePayOrder(String outTradeNo) {
        PayOrder payOrder = payOrderService.findByOutTradeNo(outTradeNo);
        if (payOrder == null || !payOrder.getOrgId().equals(UserContext.orgId())) {
            throw new BizException(404, "支付单不存在");
        }
        return payOrder;
    }

    private void requireOrderAccess(Long orderId) {
        EduOrder order = orderId == null ? null : orderMapper.selectOne(new LambdaQueryWrapper<EduOrder>()
                .eq(EduOrder::getId, orderId).eq(EduOrder::getOrgId, UserContext.orgId()).last("limit 1"));
        if (order == null) {
            throw new BizException(404, "订单不存在");
        }
        if (scopeService.isParent()) {
            Student student = order.getStudentId() == null ? null : studentMapper.selectById(order.getStudentId());
            if (student == null || !scopeService.canAccessStudent(student)) {
                throw new BizException(403, "无权查看该订单");
            }
        }
    }
}
