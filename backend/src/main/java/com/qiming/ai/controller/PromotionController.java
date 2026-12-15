package com.qiming.ai.controller;

import com.qiming.ai.common.BizException;
import com.qiming.ai.common.PageSlice;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.config.OperationLogInterceptor;
import com.qiming.ai.service.PromotionService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Map;

/**
 * P0-5 优惠方案与价格策略：满减 / 满折 / 满赠 / 限时
 * <p>
 * 方案维护与审批只对校长 / 平台管理员开放；下单页试算老师与招生顾问也可用（只读），
 * 订单实际使用优惠走 /api/orders（开单）/api/orders/{id}/pay（收款）的 promotionId 参数。
 */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class PromotionController {

    private final PromotionService promotionService;
    private final ScopeService scopeService;

    public record PromotionRequest(String name, String type, BigDecimal thresholdAmount,
                                   BigDecimal discountAmount, BigDecimal discountRate,
                                   String giftDesc, String startAt, String endAt) {
    }

    public record ReviewRequest(String status, String remark) {
    }

    public record PreviewRequest(Long studentId, BigDecimal amount, String date) {
    }

    @GetMapping("/promotions")
    public Result<Map<String, Object>> list(@RequestParam(required = false) String status,
                                            @RequestParam(required = false) String keyword,
                                            @RequestParam(required = false) Integer page,
                                            @RequestParam(required = false) Integer size) {
        requireManager();
        PageSlice.validate(page, size, 200);
        Map<String, Object> data = promotionService.list(UserContext.orgId(), status, keyword);
        if (page != null && data.get("items") instanceof java.util.List<?> items) {
            data.put("items", PageSlice.slice(items, page, size));
            data.put("page", page);
            data.put("size", size == null ? 20 : size);
            data.put("total", items.size());
        }
        return Result.ok(data);
    }

    @GetMapping("/promotions/{id}")
    public Result<Map<String, Object>> detail(@PathVariable Long id) {
        requireManager();
        return Result.ok(promotionService.detail(UserContext.orgId(), id));
    }

    @PostMapping("/promotions")
    public Result<Map<String, Object>> create(@RequestBody PromotionRequest request, HttpServletRequest http) {
        requireManager();
        Map<String, Object> view = promotionService.create(UserContext.orgId(), UserContext.userId(),
                command(request));
        http.setAttribute(OperationLogInterceptor.AUDIT_DETAIL_ATTR,
                "新建优惠方案「" + view.get("name") + "」：" + view.get("ruleText") + "，待审批");
        return Result.ok(view);
    }

    @PutMapping("/promotions/{id}")
    public Result<Map<String, Object>> update(@PathVariable Long id, @RequestBody PromotionRequest request,
                                             HttpServletRequest http) {
        requireManager();
        Map<String, Object> view = promotionService.update(UserContext.orgId(), id, command(request));
        http.setAttribute(OperationLogInterceptor.AUDIT_DETAIL_ATTR,
                "修改优惠方案「" + view.get("name") + "」：" + view.get("ruleText") + "，重新进入待审批");
        return Result.ok(view);
    }

    /**
     * 审批：通过后才可用于订单；驳回的方案修改后可重新提交
     */
    @PostMapping("/promotions/{id}/review")
    public Result<Map<String, Object>> review(@PathVariable Long id, @RequestBody ReviewRequest request,
                                              HttpServletRequest http) {
        requireManager();
        String status = request == null || request.status() == null ? "" : request.status().trim().toUpperCase();
        Map<String, Object> view = promotionService.review(UserContext.orgId(), id, status,
                UserContext.userId());
        String result = "APPROVED".equals(status) ? "审批通过" : "已驳回";
        http.setAttribute(OperationLogInterceptor.AUDIT_DETAIL_ATTR,
                "优惠方案「" + view.get("name") + "」" + result
                        + (request == null || request.remark() == null || request.remark().isBlank()
                        ? "" : "，备注：" + request.remark()));
        return Result.ok(view);
    }

    /**
     * 停用：已经用过的方案不能删除，只能停用，停用后立即不能再用于新订单
     */
    @PostMapping("/promotions/{id}/stop")
    public Result<Map<String, Object>> stop(@PathVariable Long id, HttpServletRequest http) {
        requireManager();
        Map<String, Object> view = promotionService.stop(UserContext.orgId(), id);
        http.setAttribute(OperationLogInterceptor.AUDIT_DETAIL_ATTR,
                "停用优惠方案「" + view.get("name") + "」");
        return Result.ok(view);
    }

    @DeleteMapping("/promotions/{id}")
    public Result<Void> remove(@PathVariable Long id, HttpServletRequest http) {
        requireManager();
        Map<String, Object> view = promotionService.detail(UserContext.orgId(), id);
        promotionService.remove(UserContext.orgId(), id);
        http.setAttribute(OperationLogInterceptor.AUDIT_DETAIL_ATTR,
                "删除优惠方案「" + view.get("name") + "」");
        return Result.ok();
    }

    /**
     * 下单页试算：给定学员与订单原价，返回可用优惠列表、最优优惠与折后应付
     */
    @PostMapping("/promotions/preview")
    public Result<Map<String, Object>> preview(@RequestBody PreviewRequest request) {
        requireStaff();
        return Result.ok(promotionService.preview(UserContext.orgId(),
                request == null ? null : request.studentId(),
                request == null ? BigDecimal.ZERO : request.amount(),
                parseDate(request == null ? null : request.date())));
    }

    /**
     * 订单优惠明细：订单详情展示用了哪条优惠、减了多少、送了什么
     */
    @GetMapping("/promotions/applies")
    public Result<Map<String, Object>> applies(@RequestParam Long orderId) {
        requireStaff();
        return Result.ok(promotionService.applies(UserContext.orgId(), orderId));
    }

    private PromotionService.PromotionCommand command(PromotionRequest request) {
        if (request == null) {
            throw new BizException("请填写优惠方案");
        }
        return new PromotionService.PromotionCommand(request.name(), request.type(),
                request.thresholdAmount(), request.discountAmount(), request.discountRate(),
                request.giftDesc(), request.startAt(), request.endAt());
    }

    private LocalDate parseDate(String raw) {
        if (raw == null || raw.isBlank()) {
            return LocalDate.now();
        }
        String text = raw.trim().replace('T', ' ');
        if (text.length() > 10) {
            text = text.substring(0, 10);
        }
        try {
            return LocalDate.parse(text);
        } catch (DateTimeParseException e) {
            throw new BizException("日期格式不正确，请用 yyyy-MM-dd");
        }
    }

    private void requireManager() {
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin()) {
            throw new BizException(403, "仅校长或平台管理员可维护优惠方案");
        }
    }

    private void requireStaff() {
        if (scopeService.isParent()) {
            throw new BizException(403, "家长账号无权查看优惠方案");
        }
    }
}
