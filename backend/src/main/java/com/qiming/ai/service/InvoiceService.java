package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.EduInvoice;
import com.qiming.ai.entity.EduOrder;
import com.qiming.ai.entity.Student;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.EduInvoiceMapper;
import com.qiming.ai.mapper.EduOrderMapper;
import com.qiming.ai.mapper.StudentMapper;
import com.qiming.ai.mapper.SysUserMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * P0-4 电子发票：家长 / 前台申请，校方填发票号与 PDF 后开具，或驳回并说明原因。
 * 发票金额不得超过订单实收，避免开票金额与收费口径不一致。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class InvoiceService {

    public static final String STATUS_APPLIED = "APPLIED";
    public static final String STATUS_ISSUED = "ISSUED";
    public static final String STATUS_REJECTED = "REJECTED";
    /** 订单退费后发票红冲：已申请 / 已开具都不再有效 */
    public static final String STATUS_VOIDED = "VOIDED";

    private final EduInvoiceMapper invoiceMapper;
    private final EduOrderMapper orderMapper;
    private final StudentMapper studentMapper;
    private final SysUserMapper userMapper;
    private final ScopeService scopeService;

    /**
     * 申请开票：一张订单同时只允许一条待开具申请，重复提交会被挡回
     */
    @Transactional
    public Map<String, Object> apply(Long orderId, String title, String taxNo, BigDecimal amount, String remark) {
        // 锁订单使同一订单的并发申请串行，后一个请求能看到前一条 APPLIED / ISSUED
        EduOrder order = requireOrderForUpdate(orderId);
        long pending = invoiceMapper.selectCount(new LambdaQueryWrapper<EduInvoice>()
                .eq(EduInvoice::getOrgId, UserContext.orgId())
                .eq(EduInvoice::getOrderId, order.getId())
                .eq(EduInvoice::getStatus, STATUS_APPLIED));
        if (pending > 0) {
            throw new BizException("该订单已提交发票申请，请等待校区开具");
        }
        long issued = invoiceMapper.selectCount(new LambdaQueryWrapper<EduInvoice>()
                .eq(EduInvoice::getOrgId, UserContext.orgId())
                .eq(EduInvoice::getOrderId, order.getId())
                .eq(EduInvoice::getStatus, STATUS_ISSUED));
        if (issued > 0) {
            throw new BizException("该订单已开具发票，不能重复申请");
        }
        BigDecimal paid = EnrollmentService.nz(order.getPaid());
        if (paid.compareTo(BigDecimal.ZERO) <= 0) {
            throw new BizException("该订单还没有收款，暂不能开票");
        }
        BigDecimal requested = amount == null ? paid : amount;
        if (requested.compareTo(BigDecimal.ZERO) <= 0) {
            throw new BizException("开票金额需大于 0");
        }
        if (requested.compareTo(paid) > 0) {
            throw new BizException("开票金额不能超过订单实收 " + paid.setScale(2, RoundingMode.HALF_UP) + " 元");
        }
        Student student = order.getStudentId() == null ? null : studentMapper.selectById(order.getStudentId());
        EduInvoice invoice = new EduInvoice();
        invoice.setOrgId(UserContext.orgId());
        invoice.setOrderId(order.getId());
        invoice.setStudentId(order.getStudentId());
        invoice.setTitle(blankTo(title, student == null ? "学员家长" : defaultIfBlank(student.getParentName(), "学员家长")));
        invoice.setTaxNo(taxNo == null ? null : taxNo.trim());
        invoice.setAmount(requested.setScale(2, RoundingMode.HALF_UP));
        invoice.setStatus(STATUS_APPLIED);
        invoice.setRemark(remark);
        invoice.setAppliedAt(LocalDateTime.now());
        invoice.setCreatedAt(LocalDateTime.now());
        invoiceMapper.insert(invoice);
        return view(invoice);
    }

    /**
     * 校方发票列表：可按状态 / 订单筛选，家长端不调这个接口
     */
    public List<Map<String, Object>> list(String status, Long orderId) {
        LambdaQueryWrapper<EduInvoice> query = new LambdaQueryWrapper<EduInvoice>()
                .eq(EduInvoice::getOrgId, UserContext.orgId());
        if (status != null && !status.isBlank() && !"ALL".equalsIgnoreCase(status)) {
            query.eq(EduInvoice::getStatus, status.trim().toUpperCase());
        }
        if (orderId != null) {
            query.eq(EduInvoice::getOrderId, orderId);
        }
        List<EduInvoice> invoices = invoiceMapper.selectList(query.orderByDesc(EduInvoice::getId).last("limit 200"));
        List<Map<String, Object>> items = new ArrayList<>();
        for (EduInvoice invoice : invoices) {
            requireStudentAccess(invoice.getStudentId());
            items.add(view(invoice));
        }
        return items;
    }

    /**
     * 家长端：只看自己孩子的发票
     */
    public List<Map<String, Object>> parentInvoices() {
        Long studentId = parentStudentId();
        List<EduInvoice> invoices = invoiceMapper.selectList(new LambdaQueryWrapper<EduInvoice>()
                .eq(EduInvoice::getOrgId, UserContext.orgId())
                .eq(EduInvoice::getStudentId, studentId)
                .orderByDesc(EduInvoice::getId)
                .last("limit 50"));
        List<Map<String, Object>> items = new ArrayList<>();
        invoices.forEach(invoice -> items.add(view(invoice)));
        return items;
    }

    /**
     * 开具发票：填发票号与 PDF 地址，状态 APPLIED → ISSUED
     */
    @Transactional
    public Map<String, Object> issue(Long id, String invoiceNo, String pdfUrl) {
        EduInvoice invoice = requireInvoice(id);
        // 与申请、其它发票开具共用订单锁，累计开票校验不会被并发绕过
        EduOrder order = requireOrderForUpdate(invoice.getOrderId());
        invoice = requireInvoice(id);
        if (!STATUS_APPLIED.equals(invoice.getStatus())) {
            throw new BizException("只有待开具的发票可以开具");
        }
        if (invoiceNo == null || invoiceNo.isBlank()) {
            throw new BizException("请填写发票号");
        }
        BigDecimal issuedAmount = invoiceMapper.selectList(new LambdaQueryWrapper<EduInvoice>()
                        .select(EduInvoice::getAmount)
                        .eq(EduInvoice::getOrgId, order.getOrgId())
                        .eq(EduInvoice::getOrderId, order.getId())
                        .eq(EduInvoice::getStatus, STATUS_ISSUED))
                .stream().map(row -> EnrollmentService.nz(row.getAmount()))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal invoiceAmount = EnrollmentService.nz(invoice.getAmount());
        BigDecimal paid = EnrollmentService.nz(order.getPaid());
        if (issuedAmount.add(invoiceAmount).compareTo(paid) > 0) {
            throw new BizException("累计开票金额不能超过订单实收；已开票 "
                    + issuedAmount.setScale(2, RoundingMode.HALF_UP) + " 元，订单实收 "
                    + paid.setScale(2, RoundingMode.HALF_UP) + " 元");
        }
        int rows = invoiceMapper.update(null, new LambdaUpdateWrapper<EduInvoice>()
                .eq(EduInvoice::getId, invoice.getId())
                .eq(EduInvoice::getStatus, STATUS_APPLIED)
                .set(EduInvoice::getStatus, STATUS_ISSUED)
                .set(EduInvoice::getInvoiceNo, invoiceNo.trim())
                .set(EduInvoice::getPdfUrl, pdfUrl == null ? null : pdfUrl.trim())
                .set(EduInvoice::getIssuedAt, LocalDateTime.now()));
        if (rows == 0) {
            throw new BizException("该发票已被处理，请刷新后重试");
        }
        return view(invoiceMapper.selectById(invoice.getId()));
    }

    /**
     * 驳回开票申请：需要说明原因，家长端能看到备注
     */
    @Transactional
    public Map<String, Object> reject(Long id, String remark) {
        EduInvoice invoice = requireInvoice(id);
        if (!STATUS_APPLIED.equals(invoice.getStatus())) {
            throw new BizException("只有待开具的发票可以驳回");
        }
        int rows = invoiceMapper.update(null, new LambdaUpdateWrapper<EduInvoice>()
                .eq(EduInvoice::getId, invoice.getId())
                .eq(EduInvoice::getStatus, STATUS_APPLIED)
                .set(EduInvoice::getStatus, STATUS_REJECTED)
                .set(EduInvoice::getRemark, blankTo(remark, "校方驳回，请联系校区确认开票信息"))
                .set(EduInvoice::getIssuedAt, LocalDateTime.now()));
        if (rows == 0) {
            throw new BizException("该发票已被处理，请刷新后重试");
        }
        return view(invoiceMapper.selectById(invoice.getId()));
    }

    /**
     * 订单整单退费：该订单下待开具 / 已开具的发票统一红冲，避免重复报销
     */
    @Transactional
    public int voidByOrder(Long orgId, Long orderId, String reason) {
        if (orgId == null || orderId == null) {
            return 0;
        }
        return invoiceMapper.update(null, new LambdaUpdateWrapper<EduInvoice>()
                .eq(EduInvoice::getOrgId, orgId)
                .eq(EduInvoice::getOrderId, orderId)
                .in(EduInvoice::getStatus, List.of(STATUS_APPLIED, STATUS_ISSUED))
                .set(EduInvoice::getStatus, STATUS_VOIDED)
                .set(EduInvoice::getRemark, blankTo(reason, "订单退费，发票红冲"))
                .set(EduInvoice::getIssuedAt, LocalDateTime.now()));
    }

    private Map<String, Object> view(EduInvoice invoice) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", invoice.getId());
        view.put("orderId", invoice.getOrderId());
        view.put("studentId", invoice.getStudentId());
        view.put("title", invoice.getTitle());
        view.put("taxNo", invoice.getTaxNo());
        view.put("amount", EnrollmentService.nz(invoice.getAmount()));
        view.put("status", invoice.getStatus());
        view.put("statusLabel", STATUS_ISSUED.equals(invoice.getStatus()) ? "已开具"
                : STATUS_REJECTED.equals(invoice.getStatus()) ? "已驳回"
                : STATUS_VOIDED.equals(invoice.getStatus()) ? "已红冲" : "待开具");
        view.put("invoiceNo", invoice.getInvoiceNo());
        view.put("pdfUrl", invoice.getPdfUrl());
        view.put("remark", invoice.getRemark());
        view.put("appliedAt", invoice.getAppliedAt());
        view.put("issuedAt", invoice.getIssuedAt());
        Student student = invoice.getStudentId() == null ? null : studentMapper.selectById(invoice.getStudentId());
        view.put("studentName", student == null ? "" : student.getName());
        EduOrder order = invoice.getOrderId() == null ? null : orderMapper.selectById(invoice.getOrderId());
        view.put("orderNo", order == null ? "" : order.getOrderNo());
        return view;
    }

    private EduInvoice requireInvoice(Long id) {
        EduInvoice invoice = id == null ? null : invoiceMapper.selectById(id);
        if (invoice == null || !Objects.equals(invoice.getOrgId(), UserContext.orgId())) {
            throw new BizException("发票记录不存在");
        }
        requireStudentAccess(invoice.getStudentId());
        return invoice;
    }

    private EduOrder requireOrder(Long orderId) {
        EduOrder order = orderId == null ? null : orderMapper.selectById(orderId);
        if (order == null || !Objects.equals(order.getOrgId(), UserContext.orgId())) {
            throw new BizException("订单不存在");
        }
        requireStudentAccess(order.getStudentId());
        return order;
    }

    private EduOrder requireOrderForUpdate(Long orderId) {
        Long orgId = UserContext.orgId();
        EduOrder order = orderId == null ? null : orderMapper.selectOne(new LambdaQueryWrapper<EduOrder>()
                .eq(EduOrder::getId, orderId)
                .eq(EduOrder::getOrgId, orgId)
                .last("FOR UPDATE"));
        if (order == null) {
            throw new BizException("订单不存在");
        }
        requireStudentAccess(order.getStudentId());
        return order;
    }

    /**
     * 家长只能操作自己孩子的发票；其它角色按数据权限范围判断
     */
    private void requireStudentAccess(Long studentId) {
        if (studentId == null) {
            return;
        }
        Student student = studentMapper.selectById(studentId);
        if (student == null || !Objects.equals(student.getOrgId(), UserContext.orgId())) {
            throw new BizException("学员不存在");
        }
        if (!scopeService.canAccessStudent(student)) {
            throw new BizException(403, "无权操作该学员的发票");
        }
    }

    private Long parentStudentId() {
        SysUser user = userMapper.selectById(UserContext.userId());
        if (user == null || user.getStudentId() == null) {
            throw new BizException(403, "家长账号未绑定学员，请联系校区");
        }
        return user.getStudentId();
    }

    private String blankTo(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim();
    }

    private String defaultIfBlank(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim();
    }
}
