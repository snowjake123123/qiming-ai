package com.qiming.ai.controller;

import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.RequireAction;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.EduInvoice;
import com.qiming.ai.entity.EduOrder;
import com.qiming.ai.mapper.EduInvoiceMapper;
import com.qiming.ai.mapper.EduOrderMapper;
import com.qiming.ai.service.InvoiceService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * P0-4 电子发票：家长 / 前台申请，校方开具或驳回。
 * 家长可以申请并查看自己孩子的发票，开具与驳回只有校方（非家长账号）能做。
 */
@RestController
@RequestMapping("/api/invoices")
@RequiredArgsConstructor
public class InvoiceController {

    private final InvoiceService invoiceService;
    private final ScopeService scopeService;
    private final EduOrderMapper orderMapper;
    private final EduInvoiceMapper invoiceMapper;

    public record ApplyRequest(Long orderId, String title, String taxNo, BigDecimal amount, String remark) {
    }

    /**
     * 申请开票：金额默认取订单实收，不能超过实收
     */
    @PostMapping("/apply")
    public Result<Map<String, Object>> apply(@RequestBody ApplyRequest request) {
        requireOrderAccess(request.orderId());
        return Result.ok(invoiceService.apply(request.orderId(), request.title(), request.taxNo(),
                request.amount(), request.remark()));
    }

    /**
     * 校方发票列表：可按状态与订单筛选，家长账号走 /api/parent/invoices
     */
    @GetMapping
    public Result<List<Map<String, Object>>> list(@RequestParam(required = false) String status,
                                                  @RequestParam(required = false) Long orderId) {
        requireStaff("查看发票列表");
        if (orderId != null) {
            requireOrderAccess(orderId);
        } else if (!scopeService.isBoss() && !scopeService.isPlatformAdmin()) {
            // 无订单条件会扫描全量发票；非全量角色必须限定到已授权订单
            throw new BizException(403, "请指定订单后查询发票");
        }
        return Result.ok(invoiceService.list(status, orderId));
    }

    public record IssueRequest(String invoiceNo, String pdfUrl) {
    }

    /**
     * 开具发票：填发票号与 PDF 地址
     */
    @RequireAction("invoice.issue")
    @PutMapping("/{id}/issue")
    public Result<Map<String, Object>> issue(@PathVariable Long id, @RequestBody IssueRequest request) {
        requireStaff("开具发票");
        requireInvoiceAccess(id);
        return Result.ok(invoiceService.issue(id, request.invoiceNo(), request.pdfUrl()));
    }

    public record RejectRequest(String remark) {
    }

    /**
     * 驳回开票申请：需要说明原因
     */
    @PutMapping("/{id}/reject")
    public Result<Map<String, Object>> reject(@PathVariable Long id,
                                              @RequestBody(required = false) RejectRequest request) {
        requireStaff("驳回开票申请");
        requireInvoiceAccess(id);
        return Result.ok(invoiceService.reject(id, request == null ? null : request.remark()));
    }

    private void requireOrderAccess(Long orderId) {
        EduOrder order = orderId == null ? null : orderMapper.selectById(orderId);
        if (order == null || !Objects.equals(order.getOrgId(), UserContext.orgId())) {
            throw new BizException("订单不存在");
        }
        requireStudentAccess(order.getStudentId());
    }

    private void requireInvoiceAccess(Long id) {
        EduInvoice invoice = id == null ? null : invoiceMapper.selectById(id);
        if (invoice == null || !Objects.equals(invoice.getOrgId(), UserContext.orgId())) {
            throw new BizException("发票记录不存在");
        }
        Long studentId = invoice.getStudentId();
        if (studentId == null && invoice.getOrderId() != null) {
            EduOrder order = orderMapper.selectById(invoice.getOrderId());
            studentId = order == null ? null : order.getStudentId();
        }
        requireStudentAccess(studentId);
    }

    private void requireStudentAccess(Long studentId) {
        if (!scopeService.canAccessBusinessStudent(studentId)) {
            throw new BizException(403, "无权操作该学员的发票");
        }
    }

    /**
     * 家长账号只能申请与查看自己孩子的发票，开具与驳回必须由校方操作
     */
    private void requireStaff(String action) {
        if (scopeService.isParent()) {
            throw new BizException(403, "家长账号不能" + action);
        }
    }
}
