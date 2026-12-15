package com.qiming.ai.controller;

import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.config.OperationLogInterceptor;
import com.qiming.ai.service.PurchaseService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 采购单：采购单 → 入库 → 库存流水，入库后库存数量与流水走现有 inv_item / inv_record
 */
@RestController
@RequestMapping("/api/purchase")
@RequiredArgsConstructor
public class PurchaseController {

    private final PurchaseService purchaseService;
    private final ScopeService scopeService;

    @GetMapping
    public Result<Map<String, Object>> list(@RequestParam(required = false) String status,
                                            @RequestParam(required = false) String from,
                                            @RequestParam(required = false) String to,
                                            @RequestParam(defaultValue = "1") long page,
                                            @RequestParam(defaultValue = "20") long size) {
        requireView();
        if (page < 1) {
            throw new com.qiming.ai.common.BizException(400, "页码从 1 开始");
        }
        if (size < 1 || size > 100) {
            throw new com.qiming.ai.common.BizException(400, "每页数量需在 1~100 之间");
        }
        return Result.ok(purchaseService.list(status, from, to, page, size));
    }

    @GetMapping("/{id}")
    public Result<Map<String, Object>> detail(@PathVariable Long id) {
        requireView();
        return Result.ok(purchaseService.detail(id));
    }

    @PostMapping
    public Result<Map<String, Object>> create(@RequestBody PurchaseService.SaveRequest request,
                                              HttpServletRequest http) {
        requireView();
        Map<String, Object> view = purchaseService.create(request);
        // 审计详情写明单号、供应商与金额，操作审计里能直接看懂
        audit(http, "新建采购单 " + view.get("orderNo") + "，供应商：" + view.get("supplierName")
                + "，金额：" + view.get("totalAmount"));
        return Result.ok(view);
    }

    @PutMapping("/{id}")
    public Result<Map<String, Object>> update(@PathVariable Long id,
                                              @RequestBody PurchaseService.SaveRequest request,
                                              HttpServletRequest http) {
        requireView();
        Map<String, Object> view = purchaseService.update(id, request);
        audit(http, "修改采购单 " + view.get("orderNo") + "，金额：" + view.get("totalAmount"));
        return Result.ok(view);
    }

    @PostMapping("/{id}/submit")
    public Result<Map<String, Object>> submit(@PathVariable Long id, HttpServletRequest http) {
        requireView();
        Map<String, Object> view = purchaseService.submit(id);
        audit(http, "提交采购单 " + view.get("orderNo"));
        return Result.ok(view);
    }

    /**
     * 入库：幂等，重复提交不会重复加库存，返回里的 totalQty 是本次实际入库数量
     */
    @PostMapping("/{id}/receive")
    public Result<Map<String, Object>> receive(@PathVariable Long id, HttpServletRequest http) {
        requireView();
        Map<String, Object> view = purchaseService.receive(id);
        int itemCount = view.get("receivedItems") instanceof List<?> received ? received.size() : 0;
        if (Boolean.TRUE.equals(view.get("received"))) {
            audit(http, "采购单 " + view.get("orderNo") + " 入库，共 " + itemCount
                    + " 项，库存增量 " + view.get("totalQty"));
        } else {
            audit(http, "采购单 " + view.get("orderNo") + " 已入库过，本次未重复增加库存");
        }
        return Result.ok(view);
    }

    @PostMapping("/{id}/cancel")
    public Result<Map<String, Object>> cancel(@PathVariable Long id, HttpServletRequest http) {
        requireView();
        Map<String, Object> view = purchaseService.cancel(id);
        audit(http, "取消采购单 " + view.get("orderNo"));
        return Result.ok(view);
    }

    /**
     * 已入库采购单付款登记：应付状态 UNPAID → PAID
     */
    @PostMapping("/{id}/pay")
    public Result<Map<String, Object>> pay(@PathVariable Long id, HttpServletRequest http) {
        requireView();
        Map<String, Object> view = purchaseService.markPaid(id);
        audit(http, "登记采购付款 " + view.get("orderNo") + "，金额：" + view.get("totalAmount"));
        return Result.ok(view);
    }

    /**
     * 已入库采购单作废红冲：库存按明细减回，写 OUT 流水；已付款单据需财务线下处理
     */
    @PostMapping("/{id}/void")
    public Result<Map<String, Object>> voidOrder(@PathVariable Long id, HttpServletRequest http) {
        requireView();
        Map<String, Object> view = purchaseService.voidOrder(id);
        audit(http, "作废红冲采购单 " + view.get("orderNo") + "，金额：" + view.get("totalAmount"));
        return Result.ok(view);
    }

    @GetMapping("/suppliers")
    public Result<List<Map<String, Object>>> suppliers() {
        requireView();
        return Result.ok(purchaseService.suppliers());
    }

    @PostMapping("/suppliers")
    public Result<Map<String, Object>> saveSupplier(@RequestBody PurchaseService.SupplierRequest request,
                                                    HttpServletRequest http) {
        requireManager();
        Map<String, Object> view = purchaseService.saveSupplier(request);
        audit(http, "维护供应商 " + view.get("name"));
        return Result.ok(view);
    }

    private void audit(HttpServletRequest http, String detail) {
        http.setAttribute(OperationLogInterceptor.AUDIT_DETAIL_ATTR, detail);
    }

    /**
     * 采购单包含供应商与采购金额，属于经营数据：与供应商档案同口径，仅校长 / 平台管理员可访问。
     * 老师仍可在「教具库存」查看库存，但看不到采购单与供应商价格。
     */
    private void requireView() {
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin()) {
            throw new BizException(403, "仅校长或平台管理员可管理采购单");
        }
    }

    /**
     * 供应商档案属于基础资料，只给校长与平台管理员维护
     */
    private void requireManager() {
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin()) {
            throw new BizException(403, "仅校长或平台管理员可维护供应商");
        }
    }
}
