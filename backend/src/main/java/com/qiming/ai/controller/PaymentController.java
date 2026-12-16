package com.qiming.ai.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.PageSlice;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.EduOrder;
import com.qiming.ai.entity.EduPayment;
import com.qiming.ai.mapper.EduOrderMapper;
import com.qiming.ai.mapper.EduPaymentMapper;
import com.qiming.ai.service.PaymentService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * P0-4 家长端在线支付：下单、查单、渠道回调与模拟支付。
 * 回调 /api/payments/notify/{channel} 不需要登录，但必须通过验签才会入账。
 */
@Slf4j
@RestController
@RequestMapping("/api/payments")
@RequiredArgsConstructor
public class PaymentController {

    private final PaymentService paymentService;
    private final ScopeService scopeService;
    private final EduOrderMapper orderMapper;
    private final EduPaymentMapper paymentMapper;

    /**
     * 模拟支付的服务端总开关：默认关闭，只有本地演示环境显式配置
     * qiming.payment.mock-enabled=true 时才允许调用，生产包即使机构配置被误开也不会生效
     */
    @org.springframework.beans.factory.annotation.Value("${qiming.payment.mock-enabled:false}")
    private boolean mockEnabledForEnv;

    public record CreateRequest(Long orderId, String channel, String clientType) {
    }

    /**
     * 发起支付：家长端与前台收银共用，金额一律取订单欠费
     */
    @PostMapping("/create")
    public Result<Map<String, Object>> create(@RequestBody CreateRequest request) {
        requireOrderAccess(request.orderId());
        PaymentService.PayResult pay = paymentService.create(request.orderId(), request.channel(),
                request.clientType() == null ? "PC" : request.clientType());
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("outTradeNo", pay.outTradeNo());
        view.put("channel", pay.channel());
        view.put("payType", pay.payType());
        view.put("qrCode", pay.qrCode());
        view.put("qrImage", pay.qrImage());
        view.put("h5Url", pay.h5Url());
        view.put("amount", pay.amount());
        view.put("status", pay.status());
        view.put("tip", pay.tip());
        return Result.ok(view);
    }

    /**
     * 可选支付方式：只告诉前端哪些渠道配好了，不含任何密钥
     */
    @GetMapping("/channels")
    public Result<Map<String, Object>> channels() {
        return Result.ok(paymentService.channels(UserContext.orgId()));
    }

    /**
     * 支付配置：密钥只回显「是否已填」，仅校长 / 平台管理员可维护
     */
    @GetMapping("/config")
    public Result<Map<String, Object>> config() {
        requireManager();
        return Result.ok(paymentService.configView(UserContext.orgId()));
    }

    @PutMapping("/config")
    public Result<Map<String, Object>> saveConfig(@RequestBody Map<String, Object> body) {
        requireManager();
        return Result.ok(paymentService.saveConfig(UserContext.orgId(), body));
    }

    /**
     * 订单支付记录：PC 订单详情展示每一次支付尝试
     */
    @GetMapping
    public Result<java.util.List<Map<String, Object>>> list(@RequestParam(required = false) Long orderId,
                                                            @RequestParam(required = false) Integer page,
                                                            @RequestParam(required = false) Integer size) {
        PageSlice.validate(page, size, 200);
        if (orderId != null) {
            requireOrderAccess(orderId);
        }
        return Result.ok(PageSlice.slice(paymentService.listByOrder(orderId), page, size));
    }

    /**
     * 查询支付状态：家长端支付后轮询
     */
    @GetMapping("/{outTradeNo}")
    public Result<Map<String, Object>> query(@PathVariable String outTradeNo) {
        requirePaymentAccess(outTradeNo);
        return Result.ok(paymentService.query(outTradeNo));
    }

    public record MockPayRequest(Long orderId, String outTradeNo) {
    }

    /**
     * 模拟支付：仅在机构打开 mockEnabled 时可用，用于演示与验收，不产生真实资金流水
     */
    @PostMapping("/mock-pay")
    public Result<Map<String, Object>> mockPay(@RequestBody MockPayRequest request) {
        // 生产环境默认关闭：未显式开启服务端开关时，任何角色都不能用模拟支付改单
        if (!mockEnabledForEnv) {
            throw new BizException(403, "模拟支付仅在本地演示环境开放，当前环境已禁用");
        }
        // 模拟支付只用于内部演示与验收：仅校长 / 平台管理员可触发，
        // 家长端即使机构误开了 mockEnabled 也不能自行把订单标记为已付
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin()) {
            throw new BizException(403, "仅校长或平台管理员可使用模拟支付");
        }
        if (request.outTradeNo() != null && !request.outTradeNo().isBlank()) {
            requirePaymentAccess(request.outTradeNo());
        } else {
            requireOrderAccess(request.orderId());
        }
        return Result.ok(paymentService.mockPay(request.orderId(), request.outTradeNo()));
    }

    /**
     * 支付回调：公开接口，验签通过才入账，按 out_trade_no 幂等
     */
    @PostMapping(value = "/notify/{channel}", produces = "text/plain;charset=UTF-8")
    public String notify(@PathVariable String channel, HttpServletRequest request) {
        String body = readBody(request);
        Map<String, String> params = new LinkedHashMap<>();
        request.getParameterMap().forEach((key, values) ->
                params.put(key, values != null && values.length > 0 ? values[0] : ""));
        // 微信回调是 XML 报文，支付宝是表单参数，这里两种都兼容
        if (params.isEmpty() && body != null && body.trim().startsWith("<")) {
            params.putAll(parseXml(body));
        }
        try {
            return paymentService.notify(channel, params);
        } catch (Exception e) {
            log.warn("payment notify rejected: channel={} reason={}", channel, e.getMessage());
            String message = e.getMessage() == null ? "回调处理失败" : e.getMessage();
            if ("WECHAT".equalsIgnoreCase(channel)) {
                return "<xml><return_code><![CDATA[FAIL]]></return_code><return_msg><![CDATA["
                        + message.replaceAll("[<>\\[\\]]", "") + "]]></return_msg></xml>";
            }
            return "failure";
        }
    }

    private void requireOrderAccess(Long orderId) {
        EduOrder order = orderId == null ? null : orderMapper.selectById(orderId);
        if (order == null || !Objects.equals(order.getOrgId(), UserContext.orgId())) {
            throw new BizException("订单不存在");
        }
        requireStudentAccess(order.getStudentId(), "订单");
    }

    private void requirePaymentAccess(String outTradeNo) {
        EduPayment payment = paymentMapper.selectOne(new LambdaQueryWrapper<EduPayment>()
                .eq(EduPayment::getOrgId, UserContext.orgId())
                .eq(EduPayment::getOutTradeNo, outTradeNo == null ? "" : outTradeNo.trim())
                .last("limit 1"));
        if (payment == null) {
            throw new BizException("支付单不存在");
        }
        Long studentId = payment.getStudentId();
        if (studentId == null && payment.getOrderId() != null) {
            EduOrder order = orderMapper.selectById(payment.getOrderId());
            studentId = order == null ? null : order.getStudentId();
        }
        requireStudentAccess(studentId, "支付单");
    }

    private void requireStudentAccess(Long studentId, String document) {
        if (!scopeService.canAccessBusinessStudent(studentId)) {
            throw new BizException(403, "无权操作该学员的" + document);
        }
    }

    private void requireManager() {
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin()) {
            throw new BizException(403, "仅校长或平台管理员可管理支付配置");
        }
    }

    private String readBody(HttpServletRequest request) {
        try (InputStream in = request.getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * 微信回调的简单 XML 解析：只取一层标签值，够验签与取单号用
     */
    private Map<String, String> parseXml(String xml) {
        Map<String, String> params = new LinkedHashMap<>();
        // 微信报文根节点就是 <xml>，正则会把整包当成一个参数，必须先剥掉根节点再逐项解析
        String content = xml == null ? "" : xml.trim();
        if (content.startsWith("<xml>")) {
            content = content.substring("<xml>".length());
        }
        if (content.endsWith("</xml>")) {
            content = content.substring(0, content.length() - "</xml>".length());
        }
        Matcher matcher = Pattern.compile("<([A-Za-z0-9_]+)>(?:<!\\[CDATA\\[)?(.*?)(?:\\]\\]>)?</\\1>",
                Pattern.DOTALL).matcher(content);
        while (matcher.find()) {
            params.put(matcher.group(1), matcher.group(2).trim());
        }
        return params;
    }
}
