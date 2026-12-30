package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.Attendance;
import com.qiming.ai.entity.EduClass;
import com.qiming.ai.entity.EduOrder;
import com.qiming.ai.entity.EduPayment;
import com.qiming.ai.entity.EduRefund;
import com.qiming.ai.entity.EduStudentChange;
import com.qiming.ai.entity.LeaveRequest;
import com.qiming.ai.entity.Lesson;
import com.qiming.ai.entity.PayOrder;
import com.qiming.ai.entity.Student;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.AttendanceMapper;
import com.qiming.ai.mapper.EduClassMapper;
import com.qiming.ai.mapper.EduOrderMapper;
import com.qiming.ai.mapper.EduPaymentMapper;
import com.qiming.ai.mapper.EduRefundMapper;
import com.qiming.ai.mapper.EduStudentChangeMapper;
import com.qiming.ai.mapper.LeaveRequestMapper;
import com.qiming.ai.mapper.LessonMapper;
import com.qiming.ai.mapper.PayOrderMapper;
import com.qiming.ai.mapper.StudentMapper;
import com.qiming.ai.mapper.SysUserMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 审批中心：把请假、退费、学员异动三类待审批单据聚合成一张列表。
 * 审批动作不重写业务，请假与退费复用本类里的公共方法（原有 Controller 也改为调用这里），
 * 学员异动直接转调 {@link StudentChangeService#review}。
 */
@Service
@RequiredArgsConstructor
public class ApprovalCenterService {

    public static final String TYPE_LEAVE = "LEAVE";
    public static final String TYPE_REFUND = "REFUND";
    public static final String TYPE_CHANGE = "CHANGE";

    private static final List<String> PENDING = List.of("PENDING");
    private static final List<String> LEAVE_DONE = List.of("APPROVED", "REJECTED");
    private static final List<String> REFUND_DONE = List.of("DONE", "REJECTED", "APPROVED", "PROCESSING", "FAILED", "ABNORMAL");
    private static final List<String> CHANGE_DONE = List.of("APPROVED", "REJECTED");
    private static final Map<String, String> CHANGE_LABELS = Map.of(
            "TRANSFER", "转班",
            "QUIT", "退班",
            "SUSPEND", "休学",
            "RESUME", "复学");

    private static final int DONE_LIMIT = 200;
    /** 部分退费按课时比例校验时允许的金额容差（手续费 / 抹零），超出即判为金额与课时不匹配 */
    private static final BigDecimal REFUND_TOLERANCE = new BigDecimal("400");

    private final LeaveRequestMapper leaveMapper;
    private final EduRefundMapper refundMapper;
    private final EduPaymentMapper paymentMapper;
    private final EduStudentChangeMapper changeMapper;
    private final StudentMapper studentMapper;
    private final SysUserMapper userMapper;
    private final LessonMapper lessonMapper;
    private final AttendanceMapper attendanceMapper;
    private final EduOrderMapper orderMapper;
    private final EduClassMapper classMapper;
    private final ScopeService scopeService;
    private final MakeupService makeupService;
    private final EnrollmentService enrollmentService;
    private final StudentChangeService studentChangeService;
    private final PromotionService promotionService;
    private final InvoiceService invoiceService;
    private final ContractService contractService;
    private final ShopSeatService shopSeatService;
    private final MonthCloseService monthCloseService;
    private final PayOrderMapper payOrderMapper;

    // ==================== 列表 ====================

    /**
     * 聚合列表：status 为空或 PENDING 只查待审批；DONE 查最近 200 条已处理记录（按时间倒序）。
     * type 为空返回三类，否则按 LEAVE / REFUND / CHANGE 过滤。
     */
    public List<Map<String, Object>> list(String status, String type) {
        boolean done = "DONE".equalsIgnoreCase(safe(status));
        String kind = safe(type).toUpperCase();
        boolean all = kind.isBlank() || "ALL".equals(kind);
        List<Map<String, Object>> items = new ArrayList<>();
        if (all || TYPE_LEAVE.equals(kind)) {
            items.addAll(leaveItems(done));
        }
        if (all || TYPE_REFUND.equals(kind)) {
            items.addAll(refundItems(done));
        }
        if (all || TYPE_CHANGE.equals(kind)) {
            items.addAll(changeItems(done));
        }
        items.sort((left, right) -> {
            LocalDateTime a = (LocalDateTime) left.get("createdAt");
            LocalDateTime b = (LocalDateTime) right.get("createdAt");
            if (a == null && b == null) {
                return 0;
            }
            if (a == null) {
                return 1;
            }
            if (b == null) {
                return -1;
            }
            return b.compareTo(a);
        });
        return items.size() > DONE_LIMIT ? new ArrayList<>(items.subList(0, DONE_LIMIT)) : items;
    }

    // ==================== 统计 ====================

    public Map<String, Object> stats() {
        LocalDateTime todayStart = LocalDate.now().atStartOfDay();
        long pendingLeave = leaveCount(PENDING, null);
        long pendingRefund = refundCount(PENDING, null);
        long pendingChange = changeCount(PENDING, null);
        long todayApproved = leaveCount(List.of("APPROVED"), todayStart)
                + refundCount(List.of("DONE"), todayStart)
                + changeCount(List.of("APPROVED"), todayStart);
        long todayRejected = leaveCount(List.of("REJECTED"), todayStart)
                + refundCount(List.of("REJECTED"), todayStart)
                + changeCount(List.of("REJECTED"), todayStart);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("pendingTotal", pendingLeave + pendingRefund + pendingChange);
        result.put("pendingLeave", pendingLeave);
        result.put("pendingRefund", pendingRefund);
        result.put("pendingChange", pendingChange);
        result.put("todayApproved", todayApproved);
        result.put("todayRejected", todayRejected);
        return result;
    }

    // ==================== 统一审批 ====================

    /**
     * 统一审批入口：不管来自审批中心还是原业务页面，都走同一套服务端逻辑。
     * lessonId 仅在请假审批时使用：审批人在通过前补选的课次。
     * 退费通过时可带退款方式 / 流水号 / 实退金额与课时，缺省沿用申请单上的值。
     */
    @Transactional
    public Map<String, Object> review(String type, Long id, boolean approve, String remark, Long lessonId,
                                      String refundMethod, String refundNo,
                                      BigDecimal amount, Integer refundLessons) {
        String kind = safe(type).toUpperCase();
        return switch (kind) {
            case TYPE_LEAVE -> reviewLeave(id, approve, remark, lessonId);
            case TYPE_REFUND -> reviewRefund(id, approve ? "DONE" : "REJECTED",
                    refundMethod, refundNo, amount, refundLessons, remark, null);
            case TYPE_CHANGE -> studentChangeService.review(id, approve, remark);
            default -> throw new BizException("审批类型不合法");
        };
    }

    /**
     * 请假审批（可带补选课次）：通过后先把来源课次落到请假单上，再交给 MakeupService 建补课单。
     * 请假没绑课次时：能按「学员 + 日期」唯一匹配就自动补齐绑定并建单；
     * 匹配不到或匹配到多节不静默失败，回传提示让审批人补选（已绑定的不会重复建单）。
     */
    @Transactional
    public Map<String, Object> reviewLeave(Long id, boolean approve, String remark, Long lessonId) {
        LeaveRequest leave = requireLeave(id);
        requireLeaveReviewer();
        if (!"PENDING".equals(leave.getStatus())) {
            throw new BizException("该请假申请已处理");
        }
        Student student = requireLeaveStudent(leave);
        if (approve && lessonId != null) {
            // 审批人在通过前补选了课次：先绑定，后面就能带上来源课次建补课单
            leave.setLessonId(requireLesson(lessonId).getId());
        }
        leave.setStatus(approve ? "APPROVED" : "REJECTED");
        leave.setReviewerId(UserContext.userId());
        leave.setReviewedAt(LocalDateTime.now());
        if (remark != null && !remark.isBlank()) {
            leave.setReason(appendRemark(leave.getReason(), "审批备注：" + remark));
        }
        // 条件更新兜住并发重复审批：只有仍处于 PENDING 的那一次能改成功，重复提交直接提示已处理
        int updated = leaveMapper.update(null, new LambdaUpdateWrapper<LeaveRequest>()
                .eq(LeaveRequest::getId, leave.getId())
                .eq(LeaveRequest::getOrgId, UserContext.orgId())
                .eq(LeaveRequest::getStatus, "PENDING")
                .set(LeaveRequest::getStatus, leave.getStatus())
                .set(LeaveRequest::getLessonId, leave.getLessonId())
                .set(LeaveRequest::getReviewerId, leave.getReviewerId())
                .set(LeaveRequest::getReviewedAt, leave.getReviewedAt())
                .set(LeaveRequest::getReason, leave.getReason()));
        if (updated == 0) {
            throw new BizException("该请假申请已处理");
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", leave.getId());
        result.put("status", leave.getStatus());
        if (approve) {
            // 请假通过即生成补课单，形成「请假—补课—结课」闭环；唯一匹配时会回填来源课次
            MakeupService.LeaveMakeupResult makeup = makeupService.applyFromLeave(leave);
            markLeaveAttendance(student.getId(), leave.getLessonId(), leave.getLeaveDate());
            result.put("lessonId", leave.getLessonId());
            result.put("needsLesson", leave.getLessonId() == null);
            result.put("needLessonSelection", makeup.needLessonSelection());
            result.put("makeupId", makeup.makeup() == null ? null : makeup.makeup().getId());
            result.put("makeupStatus", makeup.makeup() == null ? null : makeup.makeup().getStatus());
            result.put("makeupCreated", makeup.makeup() != null);
            result.put("notice", makeup.message());
        }
        return result;
    }

    /**
     * 审批详情用：请假未绑定课次时，返回该学员当天及近期可补选的课次
     */
    public Map<String, Object> leaveLessonOptions(Long id) {
        LeaveRequest leave = requireLeave(id);
        requireLeaveReviewer();
        Student student = requireLeaveStudent(leave);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("leaveId", leave.getId());
        result.put("studentId", student.getId());
        result.put("studentName", student.getName());
        result.put("leaveDate", leave.getLeaveDate());
        result.put("lessonId", leave.getLessonId());
        result.put("needsLesson", leave.getLessonId() == null);
        result.put("status", leave.getStatus());
        result.put("options", makeupService.lessonOptions(leave));
        return result;
    }

    /**
     * 补选课次：待审批的先绑定，审批通过后自动建补课单；
     * 已通过的补选后立即补建补课单（MakeupService 幂等，不会出现第二张）
     */
    @Transactional
    public Map<String, Object> bindLeaveLesson(Long id, Long lessonId) {
        LeaveRequest leave = requireLeave(id);
        requireLeaveReviewer();
        if ("REJECTED".equals(leave.getStatus())) {
            throw new BizException("已驳回的请假不能补选课次");
        }
        Student student = requireLeaveStudent(leave);
        Lesson lesson = requireLesson(lessonId);
        leave.setLessonId(lesson.getId());
        leaveMapper.updateById(leave);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("leaveId", leave.getId());
        result.put("lessonId", lesson.getId());
        result.put("lessonDate", lesson.getLessonDate());
        result.put("status", leave.getStatus());
        result.put("needsLesson", false);
        if ("APPROVED".equals(leave.getStatus())) {
            markLeaveAttendance(student.getId(), lesson.getId(), leave.getLeaveDate());
            MakeupService.LeaveMakeupResult makeup = makeupService.applyFromLeave(leave);
            result.put("makeupId", makeup.makeup() == null ? null : makeup.makeup().getId());
            result.put("makeupCreated", makeup.makeup() != null);
            result.put("notice", makeup.message());
        } else {
            result.put("notice", "已补选课次，审批通过后自动生成补课单");
        }
        return result;
    }

    /**
     * 退费审批：通过时登记退款方式与流水号，并扣回课时；驳回则订单保持原状
     */
    @Transactional
    public Map<String, Object> reviewRefund(Long id, String status, String refundMethod, String refundNo,
                                            BigDecimal amount, Integer refundLessons, String reviewRemark,
                                            String voucherUrl) {
        EduRefund refund = id == null ? null : refundMapper.selectById(id);
        if (refund == null || !Objects.equals(refund.getOrgId(), UserContext.orgId())) {
            throw new BizException("退费申请不存在");
        }
        if (!"PENDING".equals(refund.getStatus())) {
            throw new BizException("该退费申请已处理");
        }
        String nextStatus = safe(status);
        if (!List.of("DONE", "REJECTED").contains(nextStatus)) {
            throw new BizException("审批结果不合法");
        }
        if ("REJECTED".equals(nextStatus)) {
            // 条件更新：并发重复提交时只有仍处于 PENDING 的那一次能生效
            int rejected = refundMapper.update(null, new LambdaUpdateWrapper<EduRefund>()
                    .eq(EduRefund::getId, refund.getId())
                    .eq(EduRefund::getOrgId, UserContext.orgId())
                    .eq(EduRefund::getStatus, "PENDING")
                    .set(EduRefund::getStatus, nextStatus)
                    .set(EduRefund::getReviewerId, UserContext.userId())
                    .set(EduRefund::getReviewedAt, LocalDateTime.now())
                    .set(EduRefund::getReviewRemark, reviewRemark));
            if (rejected == 0) {
                throw new BizException("该退费申请已处理");
            }
            Map<String, Object> rejectedView = new LinkedHashMap<>();
            rejectedView.put("id", refund.getId());
            rejectedView.put("status", nextStatus);
            return rejectedView;
        }

        // 订单行锁：同一订单的并发退费在这里串行，「累计已退」读取不会被两个请求同时读到旧值
        EduOrder order = orderMapper.selectOne(new LambdaQueryWrapper<EduOrder>()
                .eq(EduOrder::getId, refund.getOrderId())
                .eq(EduOrder::getOrgId, UserContext.orgId())
                .last("for update"));
        if (order == null) {
            throw new BizException("退费申请对应的订单不存在");
        }
        if ("REFUNDED".equals(order.getStatus())) {
            throw new BizException("该订单已退费");
        }
        // 剩余实收 = 实收 − 累计已退：并发下第二次审批读到的是第一次已累加后的值，重复审批必然超退被拦
        BigDecimal refundedBefore = nzMoney(order.getRefunded());
        BigDecimal remainingPaid = nzMoney(order.getPaid()).subtract(refundedBefore);
        BigDecimal finalAmount = amount == null ? nzMoney(refund.getAmount()) : nzMoney(amount);
        // 退款金额必须是正数：负数会反向冲减 refunded，0 元退款没有业务含义，一律在审批入口拦截
        if (finalAmount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new BizException(400, "退款金额必须大于 0");
        }
        if (remainingPaid.compareTo(BigDecimal.ZERO) <= 0) {
            throw new BizException("该订单已无剩余实收可退（累计已退 " + refundedBefore + " 元）");
        }
        if (finalAmount.compareTo(remainingPaid) > 0) {
            throw new BizException("退款金额不能超过剩余实收金额 " + remainingPaid + " 元");
        }
        // 退款方式与凭证号按方式条件必填：电子渠道必须有凭证号，现金至少要有方式；
        // 未回填的旧退费单在台账里单列「待回填」，补齐前不允许进入日结
        // 财务/销售发起的退费不能自己审批，必须由校长或平台管理员复核
        if (refund.getApplicantId() != null && refund.getApplicantId().equals(UserContext.userId())
                && !scopeService.isBoss() && !scopeService.isPlatformAdmin()) {
            throw new BizException(403, "不能审批自己提交的退费申请，请由校长或平台管理员审批");
        }
        String finalMethod = normalizeRefundMethod(refundMethod, refund.getRefundMethod());
        String finalNo = safe(refundNo).isBlank() ? safe(refund.getRefundNo()).trim() : safe(refundNo).trim();
        if ("-".equals(finalNo)) {
            finalNo = "";
        }
        if (finalAmount.compareTo(BigDecimal.ZERO) > 0) {
            if (finalMethod.isBlank()) {
                throw new BizException("请登记退款方式后再完成退费");
            }
            // 原路退回由支付通道生成退款单号，无需人工填凭证号
            if (!"CASH".equals(finalMethod) && !"WECHAT_ONLINE".equals(finalMethod) && finalNo.isBlank()) {
                throw new BizException("退款方式为 " + finalMethod + " 时，必须填写退款凭证号 / 流水号");
            }
        }
        String finalVoucher = safe(voucherUrl).isBlank() ? refund.getRefundVoucherUrl() : safe(voucherUrl).trim();
        int finalLessons = refundLessons == null ? nz(refund.getLessons()) : refundLessons;
        // 课时入参同样不能为负：负数会让课包反向加课时
        if (finalLessons < 0) {
            throw new BizException(400, "退费课时不能为负");
        }
        // 可退课时上限 = 课包剩余（total − used），已消课时不能重复退；没有课包才回落到订单课时
        int refundableLessons = enrollmentService.refundableLessons(order);
        if (finalLessons > refundableLessons) {
            throw new BizException("退费课时不能超过剩余可退课时（最多 " + refundableLessons + " 节）");
        }
        if (finalLessons == 0) {
            // 纯金额退费：不受 400 元容差封顶，但必须填写退款原因并走审批留痕
            String reasonText = safe(refund.getReason()).isBlank() ? safe(reviewRemark) : safe(refund.getReason());
            if (reasonText.isBlank()) {
                throw new BizException(400, "纯金额退费必须填写退款原因");
            }
            // 纯金额退满实收会被判定整单退并回收全部剩余课时，必须走显式的「整单退费（退课时）」路径
            if (finalAmount.compareTo(remainingPaid) == 0) {
                throw new BizException(400, "退款金额已等于剩余实收，请改走整单退费（将回收剩余课时）");
            }
        }
        validateRefundAmountWithLessons(refundableLessons, finalLessons, remainingPaid, finalAmount);
        // 归属期在审批时最终确认：申请后该月可能已月结，审批时改走调整期入账
        MonthCloseService.RefundAttribution attribution = monthCloseService.resolveRefundAttribution(order);
        // 原路退回（微信 / 支付宝由原支付单自动识别）：审批只锁单（APPROVED），
        // 课时回收 / 合同 / 座位放到退款成功回调或同步退款成功后执行；失败不改业务状态，置 FAILED 可重试
        if ("WECHAT_ONLINE".equals(finalMethod)) {
            PayOrder successPay = payOrderMapper.selectOne(new LambdaQueryWrapper<PayOrder>()
                    .eq(PayOrder::getOrgId, order.getOrgId())
                    .eq(PayOrder::getOrderId, order.getId())
                    .eq(PayOrder::getStatus, "SUCCESS")
                    .orderByDesc(PayOrder::getId).last("limit 1"));
            if (successPay == null) {
                throw new BizException(400, "该订单没有成功的线上支付记录（微信/支付宝），不能原路退回，请选择线下退款方式");
            }
            int approved = refundMapper.update(null, new LambdaUpdateWrapper<EduRefund>()
                    .eq(EduRefund::getId, refund.getId())
                    .eq(EduRefund::getOrgId, UserContext.orgId())
                    .eq(EduRefund::getStatus, "PENDING")
                    .set(EduRefund::getStatus, "APPROVED")
                    .set(EduRefund::getReviewerId, UserContext.userId())
                    .set(EduRefund::getReviewedAt, LocalDateTime.now())
                    .set(EduRefund::getReviewRemark, reviewRemark)
                    .set(EduRefund::getRefundVoucherUrl, finalVoucher)
                    .set(EduRefund::getSourceMonth, attribution.sourceMonth())
                    .set(EduRefund::getEntryMonth, attribution.entryMonth())
                    .set(EduRefund::getIsAdjustment, attribution.adjustment() ? 1 : 0)
                    .set(EduRefund::getRefundMethod, finalMethod)
                    .set(EduRefund::getAppliedAmount,
                            refund.getAppliedAmount() == null ? nzMoney(refund.getAmount()) : refund.getAppliedAmount())
                    .set(EduRefund::getAmount, finalAmount)
                    .set(EduRefund::getApprovedAmount, finalAmount)
                    .set(EduRefund::getLessons, finalLessons));
            if (approved == 0) {
                throw new BizException("该退费申请已处理");
            }
            Map<String, Object> pending = new LinkedHashMap<>();
            pending.put("id", refund.getId());
            pending.put("status", "APPROVED");
            pending.put("refundPending", true);
            pending.put("amount", finalAmount);
            pending.put("lessons", finalLessons);
            pending.put("orderStatus", order.getStatus());
            return pending;
        }
        // 条件更新退费单：状态必须仍是 PENDING，影响行数 0 说明已被其他请求处理，直接返回不再执行退款
        int updated = refundMapper.update(null, new LambdaUpdateWrapper<EduRefund>()
                .eq(EduRefund::getId, refund.getId())
                .eq(EduRefund::getOrgId, UserContext.orgId())
                .eq(EduRefund::getStatus, "PENDING")
                .set(EduRefund::getStatus, nextStatus)
                .set(EduRefund::getReviewerId, UserContext.userId())
                .set(EduRefund::getReviewedAt, LocalDateTime.now())
                .set(EduRefund::getReviewRemark, reviewRemark)
                .set(EduRefund::getSourceMonth, attribution.sourceMonth())
                .set(EduRefund::getEntryMonth, attribution.entryMonth())
                .set(EduRefund::getIsAdjustment, attribution.adjustment() ? 1 : 0)
                .set(EduRefund::getRefundMethod, finalMethod.isBlank() ? refund.getRefundMethod() : finalMethod)
                .set(EduRefund::getRefundNo, finalNo.isBlank() ? refund.getRefundNo() : finalNo)
                .set(EduRefund::getRefundVoucherUrl, finalVoucher)
                .set(EduRefund::getAppliedAmount,
                        refund.getAppliedAmount() == null ? nzMoney(refund.getAmount()) : refund.getAppliedAmount())
                .set(EduRefund::getAmount, finalAmount)
                .set(EduRefund::getApprovedAmount, finalAmount)
                .set(EduRefund::getLessons, finalLessons));
        if (updated == 0) {
            throw new BizException("该退费申请已处理");
        }
        // 原子累加：refunded = refunded + 本次退款，避免并发下后写覆盖先写
        orderMapper.update(null, new LambdaUpdateWrapper<EduOrder>()
                .eq(EduOrder::getId, order.getId())
                .eq(EduOrder::getOrgId, UserContext.orgId())
                .setSql("refunded = COALESCE(refunded, 0) + " + finalAmount.toPlainString()));
        BigDecimal cumulativeRefunded = refundedBefore.add(finalAmount);
        order.setRefunded(cumulativeRefunded);
        enrollmentService.executeRefund(order, finalLessons, finalAmount,
                cumulativeRefunded, refund.getReason());

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", refund.getId());
        result.put("status", nextStatus);
        result.put("amount", finalAmount);
        result.put("lessons", finalLessons);
        result.put("refundedTotal", cumulativeRefunded);
        // 返回订单真实状态：部分退费仍是 PAID，整单退才是 REFUNDED
        EduOrder latest = orderMapper.selectById(order.getId());
        result.put("orderStatus", latest == null ? order.getStatus() : latest.getStatus());
        result.put("orderLessons", latest == null ? null : latest.getLessons());
        // 整单退费后做完整级联：支付单退款、优惠回滚、发票红冲、合同作废
        if (latest != null && "REFUNDED".equals(latest.getStatus())) {
            paymentMapper.update(null, new LambdaUpdateWrapper<EduPayment>()
                    .eq(EduPayment::getOrderId, order.getId())
                    .eq(EduPayment::getStatus, "PAID")
                    .set(EduPayment::getStatus, "REFUNDED")
                    .set(EduPayment::getUpdatedAt, LocalDateTime.now()));
            promotionService.revokeApply(latest.getOrgId(), latest.getId());
            invoiceService.voidByOrder(latest.getOrgId(), latest.getId(), "订单整单退费，发票红冲");
            contractService.voidByOrder(latest.getOrgId(), latest.getId());
            // 整单退费释放座位：释放后该座位可以立即被其他家长购买（机构可关闭）
            if (shopSeatService.config(latest.getOrgId()).releaseSeatOnRefund()) {
                int released = shopSeatService.releaseByOrder(latest.getId(), "整单退费释放座位");
                result.put("releasedSeats", released);
            }
        } else if (latest != null) {
            // 部分退费：主合同保持 SIGNED，生成补充协议并自动提交家长签署；
            // 生成失败直接抛出，让整笔退费回滚，避免出现「钱退了、协议没留痕」
            Map<String, Object> supplement = contractService.createSupplement(latest.getId(),
                    "部分退费 " + finalAmount.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString()
                            + " 元、退 " + finalLessons + " 课时", "REFUND");
            result.put("supplement", supplement);
            result.put("supplementId", supplement.get("id"));
            result.put("supplementStatus", supplement.get("status"));
        }
        return result;
    }

    /**
     * 退费金额与课时互校：
     * 1) 退满剩余课时 ⇔ 金额必须退满剩余实收，避免「退满课时只退一点钱」；
     * 2) 退部分课时按比例校验，允许 400 元容差覆盖手续费 / 抹零；
     * 3) 无课时的零售单只校验金额上限。
     */
    private void validateRefundAmountWithLessons(int refundableLessons, int refundLessons,
                                                 BigDecimal remainingPaid, BigDecimal amount) {
        if (remainingPaid.compareTo(BigDecimal.ZERO) <= 0) {
            return;
        }
        if (refundableLessons <= 0) {
            // 没有可退课时（纯金额退费 / 零售单）：只校验金额上限，不看课时比例
            return;
        }
        if (refundLessons <= 0) {
            // 纯金额退费：金额上限只需不超过剩余实收，不再用 400 元容差封顶
            return;
        }
        if (refundLessons >= refundableLessons) {
            if (amount.compareTo(remainingPaid) != 0) {
                throw new BizException(400, "退满剩余 " + refundableLessons + " 课时必须退满剩余实收 "
                        + remainingPaid.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString()
                        + " 元，当前申请 " + amount.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString() + " 元");
            }
            return;
        }
        BigDecimal proportional = remainingPaid
                .multiply(BigDecimal.valueOf(Math.max(refundLessons, 0)))
                .divide(BigDecimal.valueOf(refundableLessons), 2, java.math.RoundingMode.HALF_UP);
        BigDecimal allowedMax = proportional.add(REFUND_TOLERANCE).min(remainingPaid);
        if (amount.compareTo(allowedMax) > 0) {
            throw new BizException(400, "退费金额与课时不匹配：退 " + refundLessons + " / " + refundableLessons
                    + " 课时最多可退 " + allowedMax.toPlainString() + " 元（含 " + REFUND_TOLERANCE.toPlainString()
                    + " 元容差），当前 " + amount.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString() + " 元");
        }
    }

    /**
     * 审批通过后：该节课点名记为请假（不扣课时）；没指定课程则把当天该学员的课都标记请假
     */
    private void markLeaveAttendance(Long studentId, Long lessonId, LocalDate leaveDate) {
        List<Lesson> targets = new ArrayList<>();
        if (lessonId != null) {
            Lesson lesson = lessonMapper.selectById(lessonId);
            if (lesson != null && Objects.equals(lesson.getOrgId(), UserContext.orgId())) {
                targets.add(lesson);
            }
        } else if (leaveDate != null) {
            Student student = studentMapper.selectById(studentId);
            if (student != null && student.getClassId() != null) {
                targets.addAll(lessonMapper.selectList(new LambdaQueryWrapper<Lesson>()
                        .eq(Lesson::getOrgId, UserContext.orgId())
                        .eq(Lesson::getClassId, student.getClassId())
                        .eq(Lesson::getLessonDate, leaveDate)));
            }
        }
        for (Lesson lesson : targets) {
            Attendance existing = attendanceMapper.selectOne(new LambdaQueryWrapper<Attendance>()
                    .eq(Attendance::getLessonId, lesson.getId())
                    .eq(Attendance::getStudentId, studentId).last("limit 1"));
            if (existing == null) {
                existing = new Attendance();
                existing.setLessonId(lesson.getId());
                existing.setStudentId(studentId);
                existing.setStatus("LEAVE");
                existing.setCheckedAt(LocalDateTime.now());
                attendanceMapper.insert(existing);
            } else {
                existing.setStatus("LEAVE");
                existing.setCheckedAt(LocalDateTime.now());
                attendanceMapper.updateById(existing);
            }
        }
    }

    // ==================== 请假列表 ====================

    private List<Map<String, Object>> leaveItems(boolean done) {
        LambdaQueryWrapper<LeaveRequest> query = leaveQuery(done);
        if (query == null) {
            return List.of();
        }
        List<LeaveRequest> records = leaveMapper.selectList(query.last("limit " + DONE_LIMIT));
        if (records.isEmpty()) {
            return List.of();
        }
        Map<Long, String> students = studentNames(records.stream().map(LeaveRequest::getStudentId).toList());
        Map<Long, String> reviewers = userNames(records.stream().map(LeaveRequest::getReviewerId).toList());
        List<Map<String, Object>> items = new ArrayList<>();
        for (LeaveRequest leave : records) {
            String studentName = students.getOrDefault(leave.getStudentId(), "学员");
            Map<String, Object> extra = new LinkedHashMap<>();
            extra.put("leaveDate", leave.getLeaveDate());
            extra.put("lessonId", leave.getLessonId());
            // 未绑定课次的请假，审批通过前要么自动唯一匹配，要么需要审批人补选
            extra.put("needsLesson", leave.getLessonId() == null);
            extra.put("applyBy", leave.getApplyBy());
            extra.put("reason", leave.getReason());
            extra.put("reviewerName", reviewers.getOrDefault(leave.getReviewerId(), ""));
            extra.put("reviewedAt", leave.getReviewedAt());
            items.add(item(leave.getId(), TYPE_LEAVE, "请假",
                    leave.getStudentId(), studentName,
                    "请假申请",
                    "请假日期 " + (leave.getLeaveDate() == null ? "-" : leave.getLeaveDate())
                            + " · " + text(leave.getReason(), "未填写原因"),
                    null,
                    "PARENT".equals(leave.getApplyBy()) ? "家长" : "教务",
                    leave.getStatus(), leave.getCreatedAt(), extra));
        }
        return items;
    }

    private LambdaQueryWrapper<LeaveRequest> leaveQuery(boolean done) {
        if (!canSeeLeaves()) {
            return null;
        }
        LambdaQueryWrapper<LeaveRequest> query = new LambdaQueryWrapper<LeaveRequest>()
                .eq(LeaveRequest::getOrgId, UserContext.orgId());
        if (done) {
            query.in(LeaveRequest::getStatus, LEAVE_DONE)
                    .orderByDesc(LeaveRequest::getReviewedAt);
        } else {
            query.eq(LeaveRequest::getStatus, "PENDING")
                    .orderByDesc(LeaveRequest::getCreatedAt);
        }
        query.orderByDesc(LeaveRequest::getId);
        return applyLeaveScope(query) ? query : null;
    }

    // ==================== 退费列表 ====================

    private List<Map<String, Object>> refundItems(boolean done) {
        LambdaQueryWrapper<EduRefund> query = refundQuery(done);
        if (query == null) {
            return List.of();
        }
        List<EduRefund> records = refundMapper.selectList(query.last("limit " + DONE_LIMIT));
        if (records.isEmpty()) {
            return List.of();
        }
        Map<Long, String> students = studentNames(records.stream().map(EduRefund::getStudentId).toList());
        List<Long> userIds = new ArrayList<>();
        records.forEach(r -> {
            userIds.add(r.getApplicantId());
            userIds.add(r.getReviewerId());
        });
        Map<Long, String> users = userNames(userIds);
        List<Map<String, Object>> items = new ArrayList<>();
        for (EduRefund refund : records) {
            String studentName = students.getOrDefault(refund.getStudentId(),
                    text(refund.getStudentName(), "学员"));
            Map<String, Object> extra = new LinkedHashMap<>();
            extra.put("orderId", refund.getOrderId());
            extra.put("orderNo", refund.getOrderNo());
            extra.put("amount", nzMoney(refund.getAmount()));
            extra.put("lessons", nz(refund.getLessons()));
            extra.put("refundMethod", refund.getRefundMethod());
            extra.put("refundNo", refund.getRefundNo());
            extra.put("reason", refund.getReason());
            extra.put("reviewRemark", refund.getReviewRemark());
            extra.put("reviewerName", users.getOrDefault(refund.getReviewerId(), ""));
            extra.put("reviewedAt", refund.getReviewedAt());
            items.add(item(refund.getId(), TYPE_REFUND, "退费",
                    refund.getStudentId(), studentName,
                    "退费申请",
                    "订单 " + text(refund.getOrderNo(), "-")
                            + " · 退款 ¥" + nzMoney(refund.getAmount()).setScale(2, RoundingMode.HALF_UP)
                            + " · 退回 " + nz(refund.getLessons()) + " 课时"
                            + (refund.getReason() == null || refund.getReason().isBlank()
                            ? "" : " · " + refund.getReason()),
                    refund.getApplicantId(), users.getOrDefault(refund.getApplicantId(), ""),
                    "DONE".equals(refund.getStatus()) ? "APPROVED" : refund.getStatus(),
                    refund.getCreatedAt(), extra));
        }
        return items;
    }

    private LambdaQueryWrapper<EduRefund> refundQuery(boolean done) {
        LambdaQueryWrapper<EduRefund> query = new LambdaQueryWrapper<EduRefund>()
                .eq(EduRefund::getOrgId, UserContext.orgId());
        if (done) {
            query.in(EduRefund::getStatus, REFUND_DONE)
                    .orderByDesc(EduRefund::getReviewedAt);
        } else {
            query.eq(EduRefund::getStatus, "PENDING")
                    .orderByDesc(EduRefund::getCreatedAt);
        }
        query.orderByDesc(EduRefund::getId);
        if (isManager()) {
            return applyRefundScope(query) ? query : null;
        }
        // 非校长只看自己提交的单据
        query.eq(EduRefund::getApplicantId, UserContext.userId());
        return query;
    }

    // ==================== 异动列表 ====================

    private List<Map<String, Object>> changeItems(boolean done) {
        LambdaQueryWrapper<EduStudentChange> query = changeQuery(done);
        if (query == null) {
            return List.of();
        }
        List<EduStudentChange> records = changeMapper.selectList(query.last("limit " + DONE_LIMIT));
        if (records.isEmpty()) {
            return List.of();
        }
        Map<Long, String> students = studentNames(records.stream().map(EduStudentChange::getStudentId).toList());
        Map<Long, String> classes = classNames(records);
        List<Long> userIds = new ArrayList<>();
        records.forEach(c -> {
            userIds.add(c.getApplicantId());
            userIds.add(c.getReviewerId());
        });
        Map<Long, String> users = userNames(userIds);
        List<Map<String, Object>> items = new ArrayList<>();
        for (EduStudentChange change : records) {
            String studentName = students.getOrDefault(change.getStudentId(), "学员");
            String typeLabel = CHANGE_LABELS.getOrDefault(change.getType(), change.getType());
            String fromName = change.getFromClassId() == null ? "未分班"
                    : classes.getOrDefault(change.getFromClassId(), "未知班级");
            String toName = change.getToClassId() == null ? "未选班级"
                    : classes.getOrDefault(change.getToClassId(), "未知班级");
            String summary = "TRANSFER".equals(change.getType())
                    ? fromName + " → " + toName
                    : fromName;
            summary = summary + " · 生效 " + (change.getEffectiveDate() == null ? "-" : change.getEffectiveDate())
                    + (change.getReason() == null || change.getReason().isBlank() ? "" : " · " + change.getReason());
            Map<String, Object> extra = new LinkedHashMap<>();
            extra.put("changeType", change.getType());
            extra.put("fromClassId", change.getFromClassId());
            extra.put("fromClassName", fromName);
            extra.put("toClassId", change.getToClassId());
            extra.put("toClassName", toName);
            extra.put("effectiveDate", change.getEffectiveDate());
            extra.put("reason", change.getReason());
            extra.put("reviewRemark", change.getReviewRemark());
            extra.put("reviewerName", users.getOrDefault(change.getReviewerId(), ""));
            extra.put("reviewedAt", change.getReviewedAt());
            items.add(item(change.getId(), TYPE_CHANGE, "学员异动",
                    change.getStudentId(), studentName,
                    typeLabel + "申请", summary,
                    change.getApplicantId(), users.getOrDefault(change.getApplicantId(), ""),
                    change.getStatus(), change.getCreatedAt(), extra));
        }
        return items;
    }

    private LambdaQueryWrapper<EduStudentChange> changeQuery(boolean done) {
        LambdaQueryWrapper<EduStudentChange> query = new LambdaQueryWrapper<EduStudentChange>()
                .eq(EduStudentChange::getOrgId, UserContext.orgId());
        if (done) {
            query.in(EduStudentChange::getStatus, CHANGE_DONE)
                    .orderByDesc(EduStudentChange::getReviewedAt);
        } else {
            query.eq(EduStudentChange::getStatus, "PENDING")
                    .orderByDesc(EduStudentChange::getCreatedAt);
        }
        query.orderByDesc(EduStudentChange::getId);
        if (isManager()) {
            return applyChangeScope(query) ? query : null;
        }
        query.eq(EduStudentChange::getApplicantId, UserContext.userId());
        return query;
    }

    // ==================== 统计计数 ====================

    private long leaveCount(List<String> statuses, LocalDateTime reviewedFrom) {
        if (!canSeeLeaves()) {
            return 0;
        }
        LambdaQueryWrapper<LeaveRequest> query = new LambdaQueryWrapper<LeaveRequest>()
                .eq(LeaveRequest::getOrgId, UserContext.orgId())
                .in(LeaveRequest::getStatus, statuses)
                .ge(reviewedFrom != null, LeaveRequest::getReviewedAt, reviewedFrom);
        if (!applyLeaveScope(query)) {
            return 0;
        }
        Long count = leaveMapper.selectCount(query);
        return count == null ? 0 : count;
    }

    private long refundCount(List<String> statuses, LocalDateTime reviewedFrom) {
        LambdaQueryWrapper<EduRefund> query = new LambdaQueryWrapper<EduRefund>()
                .eq(EduRefund::getOrgId, UserContext.orgId())
                .in(EduRefund::getStatus, statuses)
                .ge(reviewedFrom != null, EduRefund::getReviewedAt, reviewedFrom);
        if (isManager()) {
            if (!applyRefundScope(query)) {
                return 0;
            }
        } else {
            query.eq(EduRefund::getApplicantId, UserContext.userId());
        }
        Long count = refundMapper.selectCount(query);
        return count == null ? 0 : count;
    }

    private long changeCount(List<String> statuses, LocalDateTime reviewedFrom) {
        LambdaQueryWrapper<EduStudentChange> query = new LambdaQueryWrapper<EduStudentChange>()
                .eq(EduStudentChange::getOrgId, UserContext.orgId())
                .in(EduStudentChange::getStatus, statuses)
                .ge(reviewedFrom != null, EduStudentChange::getReviewedAt, reviewedFrom);
        if (isManager()) {
            if (!applyChangeScope(query)) {
                return 0;
            }
        } else {
            query.eq(EduStudentChange::getApplicantId, UserContext.userId());
        }
        Long count = changeMapper.selectCount(query);
        return count == null ? 0 : count;
    }

    // ==================== 公共小工具 ====================

    private boolean isManager() {
        return scopeService.isBoss() || scopeService.isPlatformAdmin();
    }

    /**
     * 请假没有申请人字段：校长看全企业（含校区切换），老师看自己班级学员，其余角色看不到请假单
     */
    private boolean canSeeLeaves() {
        return isManager() || scopeService.isTeacher();
    }

    /**
     * 按可见学员收窄；返回 false 表示当前账号没有任何可见学员，调用方直接返回空结果
     */
    private boolean applyLeaveScope(LambdaQueryWrapper<LeaveRequest> query) {
        List<Long> visible = scopeService.visibleStudentIds();
        if (visible == null) {
            return true;
        }
        if (visible.isEmpty()) {
            return false;
        }
        query.in(LeaveRequest::getStudentId, visible);
        return true;
    }

    private boolean applyRefundScope(LambdaQueryWrapper<EduRefund> query) {
        List<Long> visible = scopeService.visibleStudentIds();
        if (visible == null) {
            return true;
        }
        if (visible.isEmpty()) {
            return false;
        }
        query.in(EduRefund::getStudentId, visible);
        return true;
    }

    private boolean applyChangeScope(LambdaQueryWrapper<EduStudentChange> query) {
        List<Long> visible = scopeService.visibleStudentIds();
        if (visible == null) {
            return true;
        }
        if (visible.isEmpty()) {
            return false;
        }
        query.in(EduStudentChange::getStudentId, visible);
        return true;
    }

    private Map<String, Object> item(Long id, String type, String typeLabel, Long studentId, String studentName,
                                     String title, String summary, Long applicantId, String applicantName,
                                     String status, LocalDateTime createdAt, Map<String, Object> extra) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", id);
        view.put("type", type);
        view.put("typeLabel", typeLabel);
        view.put("studentId", studentId);
        view.put("studentName", studentName);
        view.put("title", title);
        view.put("summary", summary);
        view.put("applicantId", applicantId);
        view.put("applicantName", applicantName);
        view.put("status", status);
        view.put("createdAt", createdAt);
        view.put("extra", extra);
        return view;
    }

    private Map<Long, String> studentNames(Collection<Long> ids) {
        Set<Long> valid = ids.stream().filter(Objects::nonNull).collect(Collectors.toSet());
        if (valid.isEmpty()) {
            return new HashMap<>();
        }
        return studentMapper.selectBatchIds(valid).stream()
                .collect(Collectors.toMap(Student::getId, s -> text(s.getName(), "学员"), (a, b) -> a));
    }

    private Map<Long, String> userNames(Collection<Long> ids) {
        Set<Long> valid = ids.stream().filter(Objects::nonNull).collect(Collectors.toSet());
        if (valid.isEmpty()) {
            return new HashMap<>();
        }
        return userMapper.selectBatchIds(valid).stream()
                .collect(Collectors.toMap(SysUser::getId, u -> text(u.getName(), ""), (a, b) -> a));
    }

    private Map<Long, String> classNames(Collection<EduStudentChange> records) {
        Set<Long> ids = new HashSet<>();
        for (EduStudentChange change : records) {
            if (change.getFromClassId() != null) {
                ids.add(change.getFromClassId());
            }
            if (change.getToClassId() != null) {
                ids.add(change.getToClassId());
            }
        }
        if (ids.isEmpty()) {
            return Map.of();
        }
        return classMapper.selectBatchIds(ids).stream()
                .collect(Collectors.toMap(EduClass::getId, EduClass::getName, (a, b) -> a));
    }

    private EduOrder requireOrder(Long id) {
        EduOrder order = id == null ? null : orderMapper.selectById(id);
        if (order == null || !Objects.equals(order.getOrgId(), UserContext.orgId())) {
            throw new BizException("订单不存在");
        }
        return order;
    }

    private LeaveRequest requireLeave(Long id) {
        LeaveRequest leave = id == null ? null : leaveMapper.selectById(id);
        if (leave == null || !Objects.equals(leave.getOrgId(), UserContext.orgId())) {
            throw new BizException("请假申请不存在");
        }
        return leave;
    }

    private Student requireLeaveStudent(LeaveRequest leave) {
        Student student = leave.getStudentId() == null ? null : studentMapper.selectById(leave.getStudentId());
        if (student == null) {
            throw new BizException("学员不存在");
        }
        if (!scopeService.canAccessStudent(student)) {
            throw new BizException(403, "该学员不在你负责的班级");
        }
        return student;
    }

    private Lesson requireLesson(Long lessonId) {
        Lesson lesson = lessonId == null ? null : lessonMapper.selectById(lessonId);
        if (lesson == null || !Objects.equals(lesson.getOrgId(), UserContext.orgId())) {
            throw new BizException("课次不存在");
        }
        return lesson;
    }

    /**
     * 家长与招生顾问不能审批请假，也不能替请假补选课次
     */
    private void requireLeaveReviewer() {
        if (scopeService.isParent() || scopeService.isSales()) {
            throw new BizException(403, "无权限审批请假");
        }
    }

    private static String safe(String value) {
        return value == null ? "" : value.trim();
    }

    private static String text(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private static int nz(Integer value) {
        return value == null ? 0 : value;
    }

    private static BigDecimal nzMoney(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    /**
     * 已完成的退费单补填退款方式 / 凭证号：财务回填后即可进入日结，
     * 回填同样校验「电子渠道必须有凭证号」。
     */
    @Transactional
    public Map<String, Object> backfillRefund(Long id, String refundMethod, String refundNo, String voucherUrl) {
        EduRefund refund = id == null ? null : refundMapper.selectById(id);
        if (refund == null || !Objects.equals(refund.getOrgId(), UserContext.orgId())) {
            throw new BizException("退费申请不存在");
        }
        if (!"DONE".equals(refund.getStatus())) {
            throw new BizException("只有已完成的退费单可以回填退款信息");
        }
        String method = normalizeRefundMethod(refundMethod, null);
        String no = safe(refundNo).trim();
        if (method.isBlank()) {
            throw new BizException("请选择退款方式");
        }
        if (!"CASH".equals(method) && no.isBlank()) {
            throw new BizException("退款方式为 " + method + " 时，必须填写退款凭证号 / 流水号");
        }
        refund.setRefundMethod(method);
        refund.setRefundNo(no.isBlank() ? null : no);
        if (!safe(voucherUrl).isBlank()) {
            refund.setRefundVoucherUrl(safe(voucherUrl).trim());
        }
        refundMapper.updateById(refund);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", refund.getId());
        result.put("refundMethod", refund.getRefundMethod());
        result.put("refundNo", refund.getRefundNo());
        result.put("voucherUrl", refund.getRefundVoucherUrl());
        result.put("backfilled", true);
        return result;
    }

    private static String normalizeRefundMethod(String primary, String fallback) {
        String value = safe(primary).isBlank() ? safe(fallback) : safe(primary);
        String method = value.toUpperCase();
        // 兼容不同入口传入的线上原路退回别名，统一落 WECHAT_ONLINE（实际渠道按原支付单 provider 识别）
        if (List.of("ONLINE", "ONLINE_ORIGINAL", "ALIPAY_ONLINE", "WECHAT_ONLINE").contains(method)) {
            return "WECHAT_ONLINE";
        }
        return method;
    }

    private static String appendRemark(String origin, String extra) {
        if (origin == null || origin.isBlank()) {
            return extra;
        }
        return origin + " · " + extra;
    }
}
