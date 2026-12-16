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
    private final PayOrderService payOrderService;
    private final PayRefundService payRefundService;
    private final com.qiming.ai.service.PayReconcileService payReconcileService;
    private final ScopeService scopeService;
    private final EduOrderMapper orderMapper;
    private final StudentMapper studentMapper;

    public record PrepayRequest(Long orderId, String channel, String scene, String openid) {
    }

    public record MockPayRequest(String outTradeNo, BigDecimal amount) {
    }

    public record MockRefundRequest(String outRefundNo, Boolean success, String reason) {
    }

    /**
     * 支付配置：仅校长 / 平台管理员可维护
     */
    @GetMapping("/config")
    public Result<Map<String, Object>> config() {
        requireManager();
        return Result.ok(payConfigService.view(UserContext.orgId()));
    }

    @PutMapping("/config")
    public Result<Map<String, Object>> saveConfig(@RequestBody Map<String, Object> body) {
        requireManager();
        return Result.ok(payConfigService.save(UserContext.orgId(), body));
    }

    /**
     * 刷新平台证书（运维按钮）：下载微信最新平台证书并解密保存
     */
    @PostMapping("/config/refresh-cert")
    public Result<Map<String, Object>> refreshCert() {
        requireManager();
        return Result.ok(payConfigService.refreshPlatformCert(UserContext.orgId()));
    }

    /**
     * 可选支付方式：前端据此隐藏未配置的在线支付入口（W1）
     */
    @GetMapping("/channels")
    public Result<Map<String, Object>> channels() {
        return Result.ok(payConfigService.channels(UserContext.orgId()));
    }

    /**
     * 预下单：PC 收银台 Native 扫码，家长端 JSAPI / H5
     */
    @PostMapping("/prepay")
    public Result<Map<String, Object>> prepay(@RequestBody PrepayRequest request) {
        requireOrderAccess(request.orderId());
        return Result.ok(payOrderService.prepay(UserContext.orgId(), request.orderId(),
                request.channel(), request.scene(), request.openid(), null));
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
     * 模拟支付成功回调（不验签）：用于重复回调 W5、金额不一致 W7 的本地验证
     */
    @PostMapping("/mock/notify")
    public Result<Map<String, Object>> mockNotify(@RequestBody MockPayRequest request) {
        requireManager();
        requireMock();
        PayOrder payOrder = requirePayOrder(request.outTradeNo());
        BigDecimal amount = request.amount() == null ? payOrder.getAmount() : request.amount();
        payOrderService.handlePaidSuccess(payOrder.getOutTradeNo(), "MOCKTXN" + payOrder.getOutTradeNo(),
                amount, "{\"source\":\"MOCK_NOTIFY\"}", "MOCK");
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
        return Result.ok(view);
    }

    public record MockBillRequest(String billDate, String outTradeNo, String transactionId,
                                  BigDecimal amount, Long orderId) {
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
        payReconcileService.injectMockBillRow(UserContext.orgId(), date,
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
        if (!payConfigService.mockEnabled(UserContext.orgId())) {
            throw new BizException(404, "模拟支付未开启");
        }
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
