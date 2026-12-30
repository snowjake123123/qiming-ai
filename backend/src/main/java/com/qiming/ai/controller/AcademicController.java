package com.qiming.ai.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.RequireAction;
import com.qiming.ai.common.RevenueMath;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.service.ActionPermissionService;
import com.qiming.ai.entity.*;
import com.qiming.ai.mapper.*;
import com.qiming.ai.service.ApprovalCenterService;
import com.qiming.ai.service.EnrollmentService;
import com.qiming.ai.service.PermissionService;
import com.qiming.ai.service.PromotionService;
import com.qiming.ai.service.TodoService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 教务经营闭环：课时账户与消课流水、收费订单与收款、请假申请与审批、教师课表、教务报表
 */
@Slf4j
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class AcademicController {

    private final StudentMapper studentMapper;
    private final LessonMapper lessonMapper;
    private final AttendanceMapper attendanceMapper;
    private final EduClassMapper classMapper;
    private final ClassroomMapper classroomMapper;
    private final CourseMapper courseMapper;
    private final SysUserMapper userMapper;
    private final LessonHourLogMapper hourLogMapper;
    private final EduOrderMapper orderMapper;
    private final EduPaymentMapper paymentMapper;
    private final LeaveRequestMapper leaveMapper;
    private final RenewalMapper renewalMapper;
    private final HourPackageMapper packageMapper;
    private final EduRefundMapper refundMapper;
    private final EduGiftLedgerMapper giftLedgerMapper;
    private final TrialMapper trialMapper;
    private final EnrollmentService enrollmentService;
    private final com.qiming.ai.service.ZeroOrderService zeroOrderService;
    private final com.qiming.ai.service.ContractService contractService;
    private final PromotionService promotionService;
    private final ApprovalCenterService approvalCenterService;
    private final com.qiming.ai.service.MakeupService makeupService;
    private final ScopeService scopeService;
    private final ActionPermissionService actionPermissionService;
    private final PermissionService permissionService;
    private final TodoService todoService;
    private final com.qiming.ai.mapper.EduGiftRevokeMapper giftRevokeMapper;
    private final com.qiming.ai.service.MonthCloseService monthCloseService;
    private final com.qiming.ai.service.ShopSeatService shopSeatService;
    private final com.qiming.ai.service.PayRefundService payRefundService;

    private static final Map<String, String> HOUR_LABELS = Map.of(
            "ENROLL", "报名",
            "DEDUCT", "上课消课",
            "GRANT", "赠课",
            "RENEW", "续报",
            "RETAIL", "零售",
            "REFUND", "退费扣减",
            "ADJUST", "手工调整",
            "REFERRAL", "转介绍奖励",
            "REVOKE", "撤销消课",
            "EXPIRE", "课包过期作废");

    // ==================== 课时账户 ====================

    @GetMapping("/lesson-hours/{studentId}")
    public Result<Map<String, Object>> hours(@PathVariable Long studentId) {
        return Result.ok(hourView(requireStudent(studentId)));
    }

    public record AdjustRequest(Long studentId, Integer hours, String type, String remark) {
    }

    @Transactional
    @PostMapping("/lesson-hours/adjust")
    public Result<Map<String, Object>> adjust(@RequestBody AdjustRequest request) {
        requireManager("调整课时");
        if (request.studentId() == null) {
            throw new BizException("请选择学员");
        }
        if (request.hours() == null || request.hours() == 0) {
            throw new BizException("请填写调整课时，正数为增加，负数为扣减");
        }
        Student student = requireStudent(request.studentId());
        String type = request.type() == null || request.type().isBlank() ? "ADJUST" : request.type();
        if (!List.of("GRANT", "ADJUST", "REFUND", "REVOKE").contains(type)) {
            type = "ADJUST";
        }
        applyHours(student, request.hours(), type, request.remark(), null);
        return Result.ok(hourView(student));
    }

    private Map<String, Object> hourView(Student student) {
        List<LessonHourLog> logs = hourLogMapper.selectList(new LambdaQueryWrapper<LessonHourLog>()
                .eq(LessonHourLog::getOrgId, UserContext.orgId())
                .eq(LessonHourLog::getStudentId, student.getId())
                .orderByDesc(LessonHourLog::getCreatedAt)
                .orderByDesc(LessonHourLog::getId)
                .last("limit 200"));
        EduClass clazz = student.getClassId() == null ? null : classMapper.selectById(student.getClassId());
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("studentId", student.getId());
        view.put("studentName", student.getName());
        view.put("className", clazz == null ? "" : clazz.getName());
        view.put("status", student.getStatus());
        view.put("totalLessons", nz(student.getTotalLessons()));
        view.put("usedLessons", nz(student.getUsedLessons()));
        view.put("remaining", Math.max(0, nz(student.getTotalLessons()) - nz(student.getUsedLessons())));
        view.put("owedLessons", nz(student.getOwedLessons()));
        view.put("enrollEndDate", student.getEnrollEndDate());
        view.put("packages", packagesOf(student.getId()));
        view.put("logs", logs.stream().map(l -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", l.getId());
            item.put("type", l.getType());
            item.put("typeLabel", HOUR_LABELS.getOrDefault(l.getType(), l.getType()));
            item.put("hours", l.getHours());
            item.put("balanceAfter", l.getBalanceAfter());
            item.put("remark", l.getRemark());
            item.put("lessonId", l.getLessonId());
            item.put("packageId", l.getPackageId());
            item.put("createdAt", l.getCreatedAt());
            return item;
        }).toList());
        return view;
    }

    /**
     * 统一的课时变更入口：同步 edu_student 余额并写入流水
     */
    private void applyHours(Student student, int delta, String type, String remark, Long lessonId) {
        enrollmentService.applyHours(student, delta, type, remark, lessonId);
    }

    // ==================== 收费订单 ====================

    @GetMapping("/orders")
    public Result<Map<String, Object>> orders(@RequestParam(required = false) String status,
                                              @RequestParam(required = false) Long studentId,
                                              @RequestParam(required = false) String from,
                                              @RequestParam(required = false) String to,
                                              @RequestParam(required = false) Long page,
                                              @RequestParam(required = false) Long size) {
        requireFeeViewRight();
        if (page != null && page < 1) {
            throw new BizException(400, "页码从 1 开始");
        }
        if (size != null && (size < 1 || size > 100)) {
            throw new BizException(400, "每页数量需在 1~100 之间");
        }
        LambdaQueryWrapper<EduOrder> query = new LambdaQueryWrapper<EduOrder>()
                .eq(EduOrder::getOrgId, UserContext.orgId());
        Long campus = scopeService.campusFilter();
        if (campus != null) {
            query.eq(EduOrder::getCampusId, campus);
        }
        if (status != null && !status.isBlank() && !"ALL".equals(status)) {
            query.eq(EduOrder::getStatus, status);
        }
        if (studentId != null) {
            query.eq(EduOrder::getStudentId, studentId);
        }
        LocalDate start = parseDate(from, LocalDate.now().withDayOfMonth(1));
        LocalDate end = parseDate(to, LocalDate.now());
        query.ge(EduOrder::getCreatedAt, start.atStartOfDay())
                .le(EduOrder::getCreatedAt, end.atTime(23, 59, 59));
        List<Long> visible = scopeService.businessVisibleStudentIds();
        if (visible != null) {
            if (visible.isEmpty()) {
                return Result.ok(emptyOrderView());
            }
            query.in(EduOrder::getStudentId, visible);
        }
        List<EduOrder> orders = orderMapper.selectList(query
                .orderByDesc(EduOrder::getCreatedAt).orderByDesc(EduOrder::getId));
        Map<Long, Student> students = studentMapper.selectList(new LambdaQueryWrapper<Student>()
                        .eq(Student::getOrgId, UserContext.orgId())).stream()
                .collect(Collectors.toMap(Student::getId, Function.identity()));
        Map<Long, BigDecimal> refundedByOrder = new HashMap<>();
        if (!orders.isEmpty()) {
            for (EduRefund refund : refundMapper.selectList(new LambdaQueryWrapper<EduRefund>()
                    .eq(EduRefund::getOrgId, UserContext.orgId())
                    .eq(EduRefund::getStatus, "DONE")
                    .in(EduRefund::getOrderId, orders.stream().map(EduOrder::getId).toList()))) {
                refundedByOrder.merge(refund.getOrderId(), nzMoney(refund.getAmount()), BigDecimal::add);
            }
        }
        // 订单优惠明细一次取完：列表里直接标出用了哪条优惠方案
        Map<Long, EduPromotionApply> promotionApplies = promotionService
                .appliesByOrder(UserContext.orgId(), orders.stream().map(EduOrder::getId).toList());

        BigDecimal receivable = BigDecimal.ZERO;
        BigDecimal received = BigDecimal.ZERO;
        BigDecimal unpaid = BigDecimal.ZERO;
        BigDecimal discountTotal = BigDecimal.ZERO;
        BigDecimal refunded = BigDecimal.ZERO;
        List<Map<String, Object>> items = new ArrayList<>();
        for (EduOrder order : orders) {
            BigDecimal paid = nzMoney(order.getPaid());
            BigDecimal orderRefunded = RevenueMath.refundedOf(order, refundedByOrder.get(order.getId()));
            BigDecimal orderReceived = RevenueMath.receivedOf(order, refundedByOrder.get(order.getId()));
            // 应收口径：应收 = 原价 − 优惠 − 退费，保证「应收 − 实收 = 欠费」恒等
            BigDecimal net = nzMoney(order.getAmount()).subtract(nzMoney(order.getDiscount()))
                    .subtract(orderRefunded).max(BigDecimal.ZERO);
            if (!"CANCELLED".equals(order.getStatus())) {
                refunded = refunded.add(orderRefunded);
                received = received.add(orderReceived);
            }
            if (!"REFUNDED".equals(order.getStatus()) && !"CANCELLED".equals(order.getStatus())) {
                receivable = receivable.add(net);
                discountTotal = discountTotal.add(nzMoney(order.getDiscount()));
                unpaid = unpaid.add(net.subtract(orderReceived).max(BigDecimal.ZERO));
            }
            Student student = students.get(order.getStudentId());
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", order.getId());
            item.put("orderNo", order.getOrderNo());
            item.put("studentId", order.getStudentId());
            item.put("studentName", student == null ? "学员" : student.getName());
            item.put("avatarColor", student == null ? "#17524A" : student.getAvatarColor());
            item.put("courseName", order.getCourseName());
            item.put("courseId", order.getCourseId());
            item.put("type", order.getType());
            item.put("lessons", nz(order.getLessons()));
            item.put("amount", nzMoney(order.getAmount()));
            item.put("discount", nzMoney(order.getDiscount()));
            item.put("netAmount", net);
            EduPromotionApply apply = promotionApplies.get(order.getId());
            item.put("promotionId", apply == null ? null : apply.getPromotionId());
            item.put("promotionName", apply == null ? null : apply.getPromotionName());
            item.put("giftDesc", apply == null ? null : apply.getGiftDesc());
            item.put("paid", paid);
            item.put("refunded", orderRefunded);
            // 实收口径统一为「收款 − 退款」：整单退费的订单详情显示 0，部分退费显示剩余实收
            item.put("received", orderReceived);
            item.put("unpaid", net.subtract(orderReceived).max(BigDecimal.ZERO));
            item.put("payMethod", order.getPayMethod());
            item.put("status", order.getStatus());
            item.put("pricingMode", order.getPricingMode());
            item.put("giftApprovedBy", order.getGiftApprovedBy());
            item.put("giftApprovedAt", order.getGiftApprovedAt());
            item.put("standardUnitPrice", order.getStandardUnitPrice());
            item.put("giftCost", order.getGiftCost());
            item.put("pricingNote", order.getPricingNote());
            item.put("remark", order.getRemark());
            item.put("paidAt", order.getPaidAt());
            item.put("createdAt", order.getCreatedAt());
            // 招生顾问可以看学员报名进度，但不能读取订单金额：接口层直接脱敏
            if (scopeService.isSales()) {
                List.of("amount", "discount", "netAmount", "paid", "refunded", "received", "unpaid", "payMethod")
                        .forEach(key -> item.put(key, null));
            }
            items.add(item);
        }
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("count", items.size());
        summary.put("grossAmount", receivable.add(discountTotal).setScale(2, RoundingMode.HALF_UP));
        summary.put("discount", discountTotal.setScale(2, RoundingMode.HALF_UP));
        summary.put("receivable", receivable.setScale(2, RoundingMode.HALF_UP));
        summary.put("received", received.setScale(2, RoundingMode.HALF_UP));
        summary.put("unpaid", unpaid.setScale(2, RoundingMode.HALF_UP));
        summary.put("refunded", refunded.setScale(2, RoundingMode.HALF_UP));
        if (scopeService.isSales()) {
            List.of("grossAmount", "discount", "receivable", "received", "unpaid", "refunded")
                    .forEach(key -> summary.put(key, null));
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("summary", summary);
        result.put("items", items);
        return Result.ok(result);
    }

    /**
     * 订单导出（最小 CSV）：字段与订单列表一致，金额列对招生顾问脱敏。
     * 一次最多 5000 行，避免把整库订单拉进内存。
     */
    @RequireAction("order.export")
    @GetMapping("/orders/export")
    public org.springframework.http.ResponseEntity<byte[]> exportOrders(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Long studentId,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to) {
        requireFeeViewRight();
        permissionService.requireExport(UserContext.orgId(), UserContext.get().role(), "订单");
        // 越数据范围统一 4032：顾问导出别人的订单不返回空文件，直接明确拒绝
        if (studentId != null && !scopeService.canAccessBusinessStudent(studentId)) {
            throw new BizException(4032, "该学员不在你的负责范围内");
        }
        LambdaQueryWrapper<EduOrder> query = new LambdaQueryWrapper<EduOrder>()
                .eq(EduOrder::getOrgId, UserContext.orgId());
        Long campus = scopeService.campusFilter();
        if (campus != null) {
            query.eq(EduOrder::getCampusId, campus);
        }
        if (status != null && !status.isBlank() && !"ALL".equals(status)) {
            query.eq(EduOrder::getStatus, status);
        }
        if (studentId != null) {
            query.eq(EduOrder::getStudentId, studentId);
        }
        LocalDate start = parseDate(from, LocalDate.now().withDayOfMonth(1));
        LocalDate end = parseDate(to, LocalDate.now());
        query.ge(EduOrder::getCreatedAt, start.atStartOfDay())
                .le(EduOrder::getCreatedAt, end.atTime(23, 59, 59));
        List<Long> visible = scopeService.businessVisibleStudentIds();
        if (visible != null) {
            if (visible.isEmpty()) {
                return csv("orders", List.of(List.of("订单号"), List.of("无数据")));
            }
            query.in(EduOrder::getStudentId, visible);
        }
        List<EduOrder> orders = orderMapper.selectList(query
                .orderByDesc(EduOrder::getCreatedAt).orderByDesc(EduOrder::getId).last("limit 5000"));
        Map<Long, Student> students = studentMapper.selectList(new LambdaQueryWrapper<Student>()
                        .eq(Student::getOrgId, UserContext.orgId())).stream()
                .collect(Collectors.toMap(Student::getId, Function.identity()));
        Map<Long, BigDecimal> refundedByOrder = new HashMap<>();
        if (!orders.isEmpty()) {
            for (EduRefund refund : refundMapper.selectList(new LambdaQueryWrapper<EduRefund>()
                    .eq(EduRefund::getOrgId, UserContext.orgId())
                    .eq(EduRefund::getStatus, "DONE")
                    .in(EduRefund::getOrderId, orders.stream().map(EduOrder::getId).toList()))) {
                refundedByOrder.merge(refund.getOrderId(), nzMoney(refund.getAmount()), BigDecimal::add);
            }
        }
        boolean hideMoney = scopeService.isSales();
        List<List<String>> rows = new ArrayList<>();
        rows.add(List.of("订单号", "学员", "课程", "类型", "课时", "原价", "优惠", "应收", "实收", "已退", "状态", "收款方式", "下单时间"));
        for (EduOrder order : orders) {
            Student student = students.get(order.getStudentId());
            BigDecimal orderRefunded = RevenueMath.refundedOf(order, refundedByOrder.get(order.getId()));
            BigDecimal net = nzMoney(order.getAmount()).subtract(nzMoney(order.getDiscount()))
                    .subtract(orderRefunded).max(BigDecimal.ZERO);
            rows.add(List.of(
                    nvl(order.getOrderNo()), student == null ? "学员" : student.getName(),
                    nvl(order.getCourseName()), nvl(order.getType()), String.valueOf(nz(order.getLessons())),
                    hideMoney ? "" : moneyText(order.getAmount()),
                    hideMoney ? "" : moneyText(order.getDiscount()),
                    hideMoney ? "" : moneyText(net),
                    hideMoney ? "" : moneyText(RevenueMath.receivedOf(order, refundedByOrder.get(order.getId()))),
                    hideMoney ? "" : moneyText(orderRefunded),
                    nvl(order.getStatus()), hideMoney ? "" : nvl(order.getPayMethod()),
                    order.getCreatedAt() == null ? "" : order.getCreatedAt().toString().replace('T', ' ')));
        }
        return csv("orders", rows);
    }

    /** 最小 CSV 输出：UTF-8 BOM + 逗号转义，Excel 可直接打开 */
    private org.springframework.http.ResponseEntity<byte[]> csv(String name, List<List<String>> rows) {
        StringBuilder builder = new StringBuilder("\uFEFF");
        for (List<String> row : rows) {
            for (int i = 0; i < row.size(); i++) {
                if (i > 0) {
                    builder.append(',');
                }
                builder.append(csvCell(row.get(i)));
            }
            builder.append("\r\n");
        }
        String fileName = name + "-" + LocalDate.now() + ".csv";
        return org.springframework.http.ResponseEntity.ok()
                .header(org.springframework.http.HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"" + fileName + "\"")
                .contentType(org.springframework.http.MediaType.parseMediaType("text/csv;charset=UTF-8"))
                .body(builder.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private String csvCell(String value) {
        String text = value == null ? "" : value;
        if (text.contains(",") || text.contains("\"") || text.contains("\n")) {
            return "\"" + text.replace("\"", "\"\"") + "\"";
        }
        return text;
    }

    private String moneyText(BigDecimal value) {
        return nzMoney(value).setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    private String nvl(String value) {
        return value == null ? "" : value;
    }

    private Map<String, Object> emptyOrderView() {        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("count", 0);
        summary.put("grossAmount", BigDecimal.ZERO);
        summary.put("discount", BigDecimal.ZERO);
        summary.put("receivable", BigDecimal.ZERO);
        summary.put("received", BigDecimal.ZERO);
        summary.put("unpaid", BigDecimal.ZERO);
        summary.put("refunded", BigDecimal.ZERO);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("summary", summary);
        result.put("items", List.of());
        return result;
    }

    /**
     * 收费单、退费台账只对经营角色开放，老师直接 403，避免看到全机构营收；
     * 可见学员范围与学员档案同一口径（ScopeService.businessVisibleStudentIds）
     */
    private void requireFeeViewRight() {
        if (scopeService.isTeacher()) {
            throw new BizException(403, "老师账号无权查看收费与退费数据");
        }
    }

    /**
     * 开单、收款、退费等涉及资金的写操作只有校长 / 平台管理员可以做，
     * 老师与招生顾问只能查看自己范围内的收费数据
     */
    private void requireFinanceRight(String action) {
        // LOG 模式只记录不拦截（灰度期以动作日志验证账号误判）；DENY 模式动作矩阵放行即通过
        if (actionPermissionService.passThroughLegacy()) {
            return;
        }
        if (scopeService.isTeacher() || scopeService.isSales() || scopeService.isParent()) {
            throw actionPermissionService.legacyDenied(action);
        }
    }

    public record OrderRequest(Long studentId, Long courseId, String type, Integer lessons,
                               BigDecimal amount, BigDecimal discount, BigDecimal paid,
                               String payMethod, String remark, Boolean addLessons, Long promotionId,
                               String pricingMode, BigDecimal standardUnitPrice, String reason) {
    }

    @Transactional
    @RequireAction("order.create")
    @PostMapping("/orders")
    public Result<Map<String, Object>> createOrder(@RequestBody OrderRequest request) {
        requireFinanceRight("开收费单");
        if (request.studentId() == null) {
            throw new BizException("请选择学员");
        }
        Student student = requireStudent(request.studentId());
        BigDecimal amount = nzMoney(request.amount());
        if (amount.compareTo(BigDecimal.ZERO) < 0) {
            throw new BizException("应收金额不能为负");
        }
        BigDecimal discount = nzMoney(request.discount());
        // 手工优惠属于高风险动作：需单独的动作权限与原因，避免开单接口成为绕过口子
        if (discount.compareTo(BigDecimal.ZERO) > 0) {
            actionPermissionService.enforce("order.discount", request.reason(), "ORDER", null,
                    "开单手工优惠 " + discount + " 元");
        }
        BigDecimal net = amount.subtract(discount);
        BigDecimal paid = nzMoney(request.paid());
        String type = request.type() == null || request.type().isBlank() ? "ENROLL" : request.type();
        if (!List.of("ENROLL", "RENEW", "RETAIL").contains(type)) {
            throw new BizException("订单类型不合法");
        }
        int lessons = request.lessons() == null ? 0 : Math.max(0, request.lessons());
        boolean addLessons = request.addLessons() == null ? lessons > 0 : request.addLessons();
        if ("RETAIL".equals(type)) {
            // 零售为教材等商品销售，不计入学员课时
            lessons = 0;
            addLessons = false;
        }
        // 0 元单必须明确是赠课、全额减免还是待定价；待定价冻结课时、不计应收
        String pricingMode = request.pricingMode() == null ? "" : request.pricingMode().trim().toUpperCase();
        if ("DISCOUNT".equals(pricingMode)) {
            // 兼容前端「全额减免」历史取值，统一落 WAIVER
            pricingMode = "WAIVER";
        }
        if (pricingMode.isEmpty()) {
            pricingMode = net.compareTo(BigDecimal.ZERO) <= 0 && lessons > 0 ? "" : "NORMAL";
        }
        if (net.compareTo(BigDecimal.ZERO) <= 0 && lessons > 0
                && !List.of("GIFT", "WAIVER", "PENDING_PRICING").contains(pricingMode)) {
            throw new BizException(400, "0 元订单请选择赠课（GIFT）、全额减免（WAIVER）或待定价（PENDING_PRICING）");
        }
        boolean pendingPricing = "PENDING_PRICING".equals(pricingMode);
        boolean giftOrder = "GIFT".equals(pricingMode);
        boolean waiverOrder = "WAIVER".equals(pricingMode);

        EduOrder order = enrollmentService.createOrder(new EnrollmentService.OrderDraft(
                student.getId(), request.courseId(), null, type,
                // 待定价单先按 0 课时开单，课时不进入学员账户，确认价格或取消时再处理
                pendingPricing ? 0 : lessons, amount, discount, paid,
                request.payMethod(), request.remark(), UserContext.userId(), request.promotionId()),
                !pendingPricing && !giftOrder && addLessons);
        if (pendingPricing) {
            order.setLessons(lessons);
            // 待定价不等于已结清：状态必须是 PENDING_PRICING，补录后才移出待补录列表
            order.setStatus("PENDING_PRICING");
            order.setPricingMode("PENDING_PRICING");
        } else if (giftOrder) {
            // 赠课先挂待审批，审批通过后才发课时；开单时就要把标准价落库，台账成本不能为 0
            order.setStatus("PENDING_GIFT");
            order.setPricingMode("GIFT");
            order.setStandardUnitPrice(resolveGiftUnitPrice(request.standardUnitPrice(), order.getCourseId()));
        } else if (waiverOrder) {
            // 全额减免：保留原价与减免额，直接结清并发课时
            order.setStatus("PAID");
            order.setPricingMode("WAIVER");
        } else {
            order.setPricingMode(pricingMode.isEmpty() ? "NORMAL" : pricingMode);
        }
        orderMapper.updateById(order);
        if (pendingPricing && lessons > 0) {
            enrollmentService.createPackageForOrder(order, student, lessons, "PENDING");
        } else if (giftOrder && lessons > 0) {
            // createOrder 在净额 0 时已建冻结占位包，这里只需保证存在
            Long pendingPackages = packageMapper.selectCount(new LambdaQueryWrapper<HourPackage>()
                    .eq(HourPackage::getOrderId, order.getId())
                    .eq(HourPackage::getStatus, "PENDING"));
            if (pendingPackages == null || pendingPackages == 0) {
                enrollmentService.createPackageForOrder(order, student, lessons, "PENDING");
            }
            zeroOrderService.ensureGiftTodo(order);
        } else if (waiverOrder && lessons > 0) {
            // 减免单需要立即发课时：先移除冻结占位包，再按正常发课时
            packageMapper.delete(new LambdaQueryWrapper<HourPackage>()
                    .eq(HourPackage::getOrderId, order.getId())
                    .eq(HourPackage::getStatus, "PENDING"));
            enrollmentService.grantHours(order, student, lessons);
        }
        return Result.ok(Map.of("id", order.getId(), "orderNo", order.getOrderNo(),
                "discount", nzMoney(order.getDiscount()), "pricingMode", order.getPricingMode(),
                "status", order.getStatus()));
    }

    /**
     * 赠课标准价：优先人工填写，其次取课程标准价；都取不到直接拒绝开单，避免成本为 0
     */
    private BigDecimal resolveGiftUnitPrice(BigDecimal explicit, Long courseId) {
        if (explicit != null && explicit.compareTo(BigDecimal.ZERO) > 0) {
            return explicit.setScale(2, RoundingMode.HALF_UP);
        }
        Course course = courseId == null ? null : courseMapper.selectById(courseId);
        if (course != null && course.getUnitPrice() != null
                && course.getUnitPrice().compareTo(BigDecimal.ZERO) > 0) {
            return course.getUnitPrice().setScale(2, RoundingMode.HALF_UP);
        }
        throw new BizException(400, "赠课需填写标准课时单价（课程标准价未配置时必填）");
    }

    /**
     * 订单收清后激活待发课包；老订单或试听补录单没有课包时补建
     */
    private void activateOrderIfPaid(EduOrder order) {
        enrollmentService.activateOrderIfPaid(order);
    }

    private List<Map<String, Object>> packagesOf(Long studentId) {
        List<HourPackage> packages = packageMapper.selectList(new LambdaQueryWrapper<HourPackage>()
                .eq(HourPackage::getOrgId, UserContext.orgId())
                .eq(HourPackage::getStudentId, studentId)
                .orderByAsc(HourPackage::getExpireDate)
                .orderByAsc(HourPackage::getId));
        return packages.stream().map(p -> {
            int total = nz(p.getTotalHours());
            int used = nz(p.getUsedHours());
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", p.getId());
            item.put("name", p.getName());
            item.put("courseId", p.getCourseId());
            item.put("totalHours", total);
            item.put("usedHours", used);
            item.put("remaining", Math.max(0, total - used));
            item.put("expireDate", p.getExpireDate());
            item.put("status", p.getStatus());
            item.put("orderId", p.getOrderId());
            return item;
        }).toList();
    }

    public record PayRequest(BigDecimal amount, String payMethod, Long promotionId) {
    }

    @Transactional
    @PutMapping("/orders/{id}/pay")
    public Result<Map<String, Object>> pay(@PathVariable Long id, @RequestBody PayRequest request) {
        requireFinanceRight("登记收款");
        EduOrder order = requireOrderForUpdate(id);
        if ("REFUNDED".equals(order.getStatus()) || "CANCELLED".equals(order.getStatus())) {
            throw new BizException("该订单已退费或已取消，不能再收款");
        }
        // 锁定月禁止登记收款（线下），与线上支付、回调同一口径
        monthCloseService.assertCollectable(order);
        // 收款时补选优惠方案：订单还没有优惠时按方案折算应收，并留一条使用记录
        if (request.promotionId() != null) {
            if (nzMoney(order.getDiscount()).compareTo(BigDecimal.ZERO) > 0) {
                throw new BizException("该订单已有优惠，不能再叠加优惠方案");
            }
            PromotionService.Applied applied = promotionService.resolve(UserContext.orgId(),
                    request.promotionId(), nzMoney(order.getAmount()), LocalDate.now(), order.getStudentId());
            order.setDiscount(nzMoney(applied.discountAmount()));
            promotionService.recordApply(order, applied);
        }
        BigDecimal net = nzMoney(order.getAmount()).subtract(nzMoney(order.getDiscount()));
        BigDecimal paid = nzMoney(order.getPaid());
        BigDecimal add = nzMoney(request.amount());
        if (add.compareTo(BigDecimal.ZERO) <= 0) {
            throw new BizException("收款金额需大于 0");
        }
        BigDecimal next = paid.add(add);
        if (next.compareTo(net) > 0) {
            next = net;
        }
        order.setPaid(next);
        if (request.payMethod() != null && !request.payMethod().isBlank()) {
            order.setPayMethod(request.payMethod());
        }
        order.setStatus(orderStatus(order));
        order.setPaidAt(LocalDateTime.now());
        orderMapper.updateById(order);
        // 线下收款也落一条支付单：订单详情的支付记录、退费状态与对账都依赖它
        EduPayment payment = new EduPayment();
        payment.setOrgId(order.getOrgId());
        payment.setOrderId(order.getId());
        payment.setStudentId(order.getStudentId());
        payment.setChannel("OFFLINE");
        payment.setAmount(add);
        payment.setStatus("PAID");
        payment.setOutTradeNo("PAY" + System.currentTimeMillis()
                + String.format("%03d", new java.util.Random().nextInt(1000)));
        payment.setPayType("OFFLINE");
        payment.setRemark("线下收款登记");
        payment.setPaidAt(LocalDateTime.now());
        payment.setCreatedAt(LocalDateTime.now());
        payment.setUpdatedAt(LocalDateTime.now());
        paymentMapper.insert(payment);
        if ("PAID".equals(order.getStatus())) {
            activateOrderIfPaid(order);
            // 商城班期订单：线下收款确认同样触发 座位 SOLD + 自动生成合同
            shopSeatService.onOrderPaid(order);
        }
        return Result.ok(Map.of("id", order.getId(), "paid", order.getPaid(), "status", order.getStatus()));
    }

    public record RefundApplyRequest(BigDecimal amount, Integer refundLessons, String reason,
                                     String refundMethod, String refundNo) {
    }

    public record RefundReviewRequest(String status, String refundMethod, String refundNo,
                                      BigDecimal amount, Integer refundLessons, String reviewRemark,
                                      String reason, String voucherUrl) {
    }

    /**
     * 退费试算：按课时均价自动算出可退课时与建议退款金额
     */
    @GetMapping("/orders/{id}/refund-quote")
    public Result<Map<String, Object>> refundQuote(@PathVariable Long id) {
        requireFinanceRight("查看退费试算");
        EduOrder order = requireOrder(id);
        return Result.ok(enrollmentService.refundQuote(order));
    }

    /**
     * 提交退费申请：不再一步退费，必须经审批后由财务登记退款流水
     */
    @Transactional
    @RequireAction("refund.apply")
    @PostMapping("/orders/{id}/refund")
    public Result<Map<String, Object>> applyRefund(@PathVariable Long id, @RequestBody RefundApplyRequest request) {
        requireFinanceRight("提交退费申请");
        EduOrder order = requireOrder(id);
        if ("REFUNDED".equals(order.getStatus())) {
            throw new BizException("该订单已退费");
        }
        long exists = refundMapper.selectCount(new LambdaQueryWrapper<EduRefund>()
                .eq(EduRefund::getOrgId, UserContext.orgId())
                .eq(EduRefund::getOrderId, order.getId())
                .eq(EduRefund::getStatus, "PENDING"));
        if (exists > 0) {
            throw new BizException("该订单已有待审批的退费申请");
        }
        long pendingRevoke = giftRevokeMapper.selectCount(new LambdaQueryWrapper<com.qiming.ai.entity.EduGiftRevoke>()
                .eq(com.qiming.ai.entity.EduGiftRevoke::getOrgId, UserContext.orgId())
                .eq(com.qiming.ai.entity.EduGiftRevoke::getOrderId, order.getId())
                .eq(com.qiming.ai.entity.EduGiftRevoke::getStatus, "PENDING"));
        if (pendingRevoke > 0) {
            throw new BizException(409, "该订单已有待审批的退费/撤销");
        }
        Map<String, Object> quote = enrollmentService.refundQuote(order);
        BigDecimal paid = nzMoney(order.getPaid());
        BigDecimal amount = request.amount() == null
                ? (BigDecimal) quote.get("suggestedAmount") : nzMoney(request.amount());
        if (amount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new BizException(400, "退款金额必须大于 0");
        }
        if (amount.compareTo(paid) > 0) {
            throw new BizException("退款金额不能超过实收金额 " + paid + " 元");
        }
        int lessons = request.refundLessons() == null
                ? ((Number) quote.get("remainingLessons")).intValue()
                : request.refundLessons();
        if (lessons < 0) {
            throw new BizException(400, "退费课时不能为负");
        }
        if (lessons == 0 && (request.reason() == null || request.reason().isBlank())) {
            throw new BizException(400, "纯金额退费必须填写退款原因");
        }

        EduRefund refund = new EduRefund();
        refund.setOrgId(UserContext.orgId());
        refund.setOrderId(order.getId());
        refund.setOrderNo(order.getOrderNo());
        refund.setStudentId(order.getStudentId());
        refund.setStudentName(String.valueOf(quote.get("studentName")));
        refund.setAmount(amount);
        refund.setAppliedAmount(amount);
        refund.setLessons(lessons);
        refund.setReason(request.reason());
        refund.setStatus("PENDING");
        refund.setRefundMethod(request.refundMethod());
        refund.setRefundNo(request.refundNo());
        refund.setApplicantId(UserContext.userId());
        refund.setCreatedAt(LocalDateTime.now());
        // 归属期：业务归属月 = 订单创建月；该月已月结则申请单先按调整期标记，审批时再最终确认
        com.qiming.ai.service.MonthCloseService.RefundAttribution attribution =
                monthCloseService.resolveRefundAttribution(order);
        refund.setSourceMonth(attribution.sourceMonth());
        refund.setEntryMonth(attribution.entryMonth());
        refund.setIsAdjustment(attribution.adjustment() ? 1 : 0);
        refundMapper.insert(refund);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", refund.getId());
        result.put("status", refund.getStatus());
        result.put("amount", amount);
        result.put("lessons", lessons);
        result.put("message", "退费申请已提交，待校长审批后生效");
        return Result.ok(result);
    }

    /**
     * 后台作废未收款订单：0 实收订单可取消，取消后回收课时、释放名额并关闭待办，
     * 与家长端自助取消共用同一套逻辑（EnrollmentService.cancelUnpaidOrder）。
     */
    @Transactional
    @RequireAction("order.cancel")
    @PostMapping("/orders/{id}/cancel")
    public Result<Map<String, Object>> cancelOrder(@PathVariable Long id,
                                                   @RequestParam(required = false) String reason,
                                                   @RequestBody(required = false) Map<String, Object> body) {
        requireManager("取消订单");
        EduOrder order = requireOrderForUpdate(id);
        // 原因兼容 query 与 JSON body 两种形态，避免只有 body 时被误判为未填写
        String bodyReason = body == null || body.get("reason") == null ? null : String.valueOf(body.get("reason"));
        String finalReason = bodyReason != null && !bodyReason.isBlank() ? bodyReason : reason;
        actionPermissionService.requireBodyReason("order.cancel", finalReason);
        Map<String, Object> result = enrollmentService.cancelUnpaidOrder(order, UserContext.userId());
        // 商城班期订单：取消后立即释放锁定的座位，余位马上回到商城
        int released = shopSeatService.releaseByOrder(order.getId(), "后台取消未支付订单");
        result.put("releasedSeats", released);
        return Result.ok(result);
    }

    /**
     * 退费审批：通过时登记退款方式与流水号；线下退款当次扣回课时，线上原路退回在审批事务提交后再发起渠道退款。
     * 控制器本身不开事务，确保渠道调用发生在审批事务之外，渠道成功不会因后续业务回滚而丢失记录。
     */
    @RequireAction("refund.approve")
    @PutMapping("/refunds/{id}/review")
    public Result<Map<String, Object>> reviewRefund(@PathVariable Long id, @RequestBody RefundReviewRequest request) {
        actionPermissionService.requireBodyReason("refund.approve", request.reason());
        requireManager("退费审批");
        String status = request.status() == null ? "" : request.status();
        if (!List.of("DONE", "REJECTED").contains(status)) {
            throw new BizException("审批结果不合法");
        }
        Map<String, Object> result = approvalCenterService.reviewRefund(id, status, request.refundMethod(),
                request.refundNo(), request.amount(), request.refundLessons(), request.reviewRemark(),
                request.voucherUrl());
        // 原路退回：审批事务已提交（APPROVED），这里再发起渠道退款；失败不撤销审批，退费单置 FAILED 可重试
        if (Boolean.TRUE.equals(result.get("refundPending"))) {
            try {
                Map<String, Object> payRefund = payRefundService.execute(id);
                result.put("payRefund", payRefund);
                String refundStatus = String.valueOf(payRefund.get("status"));
                result.put("refundStatus", refundStatus);
                result.put("status", refundStatus);
                Object recycleError = payRefund.get("recycleError");
                if (recycleError != null && !String.valueOf(recycleError).isBlank()) {
                    result.put("refundError", "退款已成功，但权益回收处理失败：" + recycleError);
                } else if (List.of("FAILED", "ABNORMAL").contains(refundStatus)) {
                    Object failReason = payRefund.get("failReason");
                    result.put("refundError", failReason == null ? "退款发起失败，可在退费台账重试" : String.valueOf(failReason));
                }
            } catch (BizException e) {
                result.put("refundStatus", "FAILED");
                result.put("refundError", e.getMessage());
            }
        }
        return Result.ok(result);
    }

    public record RefundBackfillRequest(String refundMethod, String refundNo, String voucherUrl) {
    }

    /**
     * 发起 / 重试微信原路退款（规格 1.4.3）：审批通过后自动调用，失败也可在退费台账手工重试。
     * 幂等：同一退费单只有一张 pay_refund，已 SUCCESS / PROCESSING 直接返回既有结果。
     */
    @RequireAction("refund.approve")
    @PostMapping("/refunds/{id}/execute")
    public Result<Map<String, Object>> executeRefund(@PathVariable Long id) {
        requireManager("发起退款");
        return Result.ok(payRefundService.execute(id));
    }

    /**
     * 退费台账回填：历史已完成但退款方式 / 凭证号缺失的退费单，
     * 补齐后才能参与日结，回填动作走审批中心服务统一校验。
     */
    @RequireAction("refund.backfill")
    @PutMapping("/refunds/{id}/backfill")
    public Result<Map<String, Object>> backfillRefund(@PathVariable Long id,
                                                      @RequestBody RefundBackfillRequest request) {
        requireManager("回填退费信息");
        return Result.ok(approvalCenterService.backfillRefund(id, request.refundMethod(), request.refundNo(),
                request.voucherUrl()));
    }

    /**
     * 退费台账：按时间与状态查询，含退款笔数、金额与收款方式汇总
     */
    @GetMapping("/refunds")
    public Result<Map<String, Object>> refunds(@RequestParam(required = false) String status,
                                               @RequestParam(required = false) String from,
                                               @RequestParam(required = false) String to,
                                               @RequestParam(defaultValue = "1") long page,
                                               @RequestParam(defaultValue = "20") long size) {
        requireFeeViewRight();
        // 招生顾问可以看退费台账，但只能看自己负责学员的退费（下面按 businessVisibleStudentIds 收窄）
        if (page < 1) {
            throw new BizException(400, "页码从 1 开始");
        }
        if (size < 1 || size > 200) {
            throw new BizException(400, "每页数量需在 1~200 之间");
        }
        LambdaQueryWrapper<EduRefund> query = new LambdaQueryWrapper<EduRefund>()
                .eq(EduRefund::getOrgId, UserContext.orgId());
        if (status != null && !status.isBlank() && !"ALL".equals(status)) {
            query.eq(EduRefund::getStatus, status);
        }
        // 退费台账默认展示全部历史：只有显式传日期时才按申请时间过滤，
        // 否则当前月没有退费会显示 0，而订单列表里仍有已退费金额
        if (from != null && !from.isBlank()) {
            query.ge(EduRefund::getCreatedAt, parseDate(from, LocalDate.now()).atStartOfDay());
        }
        if (to != null && !to.isBlank()) {
            query.le(EduRefund::getCreatedAt, parseDate(to, LocalDate.now()).atTime(23, 59, 59));
        }
        List<Long> visible = scopeService.businessVisibleStudentIds();
        if (visible != null) {
            if (visible.isEmpty()) {
                return Result.ok(emptyRefundView());
            }
            query.in(EduRefund::getStudentId, visible);
        }
        List<EduRefund> records = refundMapper.selectList(query
                .orderByDesc(EduRefund::getCreatedAt).orderByDesc(EduRefund::getId));
        Map<Long, String> users = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getOrgId, UserContext.orgId())).stream()
                .collect(Collectors.toMap(SysUser::getId, SysUser::getName));

        BigDecimal doneAmount = BigDecimal.ZERO;
        BigDecimal pendingAmount = BigDecimal.ZERO;
        // 已退款但缺退款方式 / 凭证号的金额单列「待回填」，未回填前不允许进入日结
        BigDecimal pendingBackfillAmount = BigDecimal.ZERO;
        int pendingBackfillCount = 0;
        Map<String, BigDecimal> byMethod = new LinkedHashMap<>();
        int doneCount = 0;
        List<Map<String, Object>> items = new ArrayList<>();
        for (EduRefund r : records) {
            boolean backfillPending = "DONE".equals(r.getStatus()) && (
                    r.getRefundMethod() == null || r.getRefundMethod().isBlank()
                            || "-".equals(r.getRefundMethod().trim())
                            || (!"CASH".equalsIgnoreCase(r.getRefundMethod())
                            && (r.getRefundNo() == null || r.getRefundNo().isBlank()
                            || "-".equals(r.getRefundNo().trim()))));
            if ("DONE".equals(r.getStatus())) {
                doneCount++;
                doneAmount = doneAmount.add(nzMoney(r.getAmount()));
                if (backfillPending) {
                    pendingBackfillCount++;
                    pendingBackfillAmount = pendingBackfillAmount.add(nzMoney(r.getAmount()));
                }
                String method = r.getRefundMethod() == null || r.getRefundMethod().isBlank()
                        ? "未登记" : r.getRefundMethod();
                byMethod.merge(method, nzMoney(r.getAmount()), BigDecimal::add);
            } else if ("PENDING".equals(r.getStatus())) {
                pendingAmount = pendingAmount.add(nzMoney(r.getAmount()));
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", r.getId());
            item.put("orderId", r.getOrderId());
            item.put("orderNo", r.getOrderNo());
            item.put("studentId", r.getStudentId());
            item.put("studentName", r.getStudentName());
            item.put("amount", nzMoney(r.getAmount()));
            item.put("appliedAmount", r.getAppliedAmount() == null ? nzMoney(r.getAmount()) : r.getAppliedAmount());
            item.put("approvedAmount", r.getApprovedAmount());
            item.put("lessons", nz(r.getLessons()));
            item.put("reason", r.getReason());
            item.put("status", r.getStatus());
            item.put("refundMethod", r.getRefundMethod());
            item.put("refundNo", r.getRefundNo());
            item.put("voucherUrl", r.getRefundVoucherUrl());
            item.put("backfillPending", backfillPending);
            item.put("applicantName", users.getOrDefault(r.getApplicantId(), ""));
            item.put("reviewerName", r.getReviewerId() == null ? "" : users.getOrDefault(r.getReviewerId(), ""));
            item.put("reviewRemark", r.getReviewRemark());
            item.put("reviewedAt", r.getReviewedAt());
            item.put("createdAt", r.getCreatedAt());
            items.add(item);
        }
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("count", items.size());
        summary.put("doneCount", doneCount);
        summary.put("doneAmount", doneAmount.setScale(2, RoundingMode.HALF_UP));
        summary.put("pendingAmount", pendingAmount.setScale(2, RoundingMode.HALF_UP));
        summary.put("pendingBackfillCount", pendingBackfillCount);
        summary.put("pendingBackfillAmount", pendingBackfillAmount.setScale(2, RoundingMode.HALF_UP));
        // 有待回填的退费流水时禁止日结，前端据此禁用日结 / 导出按钮
        summary.put("settleable", pendingBackfillCount == 0);
        summary.put("byMethod", byMethod);
        int fromIndex = (int) Math.min((long) (page - 1) * size, items.size());
        int toIndex = (int) Math.min(fromIndex + size, items.size());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("summary", summary);
        result.put("items", items.subList(fromIndex, toIndex));
        result.put("page", page);
        result.put("size", size);
        result.put("total", items.size());
        return Result.ok(result);
    }

    /**
     * 退费详情：审批页 / 台账行点开时使用，返回申请金额、审批金额与完整流水信息
     */
    @GetMapping("/refunds/{id}")
    public Result<Map<String, Object>> refundDetail(@PathVariable Long id) {
        requireFeeViewRight();
        EduRefund r = refundMapper.selectById(id);
        if (r == null || !Objects.equals(r.getOrgId(), UserContext.orgId())) {
            throw new BizException(404, "退费申请不存在");
        }
        // 顾问只能看自己负责学员的退费，入口可见就保证点开可用，不再整块 403
        if (scopeService.isSales()) {
            List<Long> visible = scopeService.businessVisibleStudentIds();
            if (visible != null && (r.getStudentId() == null || !visible.contains(r.getStudentId()))) {
                throw new BizException(403, "只能查看自己负责学员的退费");
            }
        }
        Map<Long, String> users = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getOrgId, UserContext.orgId())).stream()
                .collect(Collectors.toMap(SysUser::getId, SysUser::getName));
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", r.getId());
        view.put("orderId", r.getOrderId());
        view.put("orderNo", r.getOrderNo());
        view.put("studentId", r.getStudentId());
        view.put("studentName", r.getStudentName());
        view.put("amount", nzMoney(r.getAmount()));
        view.put("appliedAmount", r.getAppliedAmount() == null ? nzMoney(r.getAmount()) : r.getAppliedAmount());
        view.put("approvedAmount", r.getApprovedAmount());
        view.put("lessons", nz(r.getLessons()));
        view.put("reason", r.getReason());
        view.put("status", r.getStatus());
        view.put("refundMethod", r.getRefundMethod());
        view.put("refundNo", r.getRefundNo());
        view.put("voucherUrl", r.getRefundVoucherUrl());
        view.put("refundChannel", r.getRefundChannel());
        view.put("refundTime", r.getRefundTime());
        view.put("payRefunds", payRefundService.listByRefundId(r.getId()));
        view.put("applicantName", users.getOrDefault(r.getApplicantId(), ""));
        view.put("reviewerName", r.getReviewerId() == null ? "" : users.getOrDefault(r.getReviewerId(), ""));
        view.put("reviewRemark", r.getReviewRemark());
        view.put("reviewedAt", r.getReviewedAt());
        view.put("createdAt", r.getCreatedAt());
        return Result.ok(view);
    }

    private Map<String, Object> emptyRefundView() {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("count", 0);
        summary.put("doneCount", 0);
        summary.put("doneAmount", BigDecimal.ZERO);
        summary.put("pendingAmount", BigDecimal.ZERO);
        summary.put("byMethod", Map.of());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("summary", summary);
        result.put("items", List.of());
        return result;
    }

    private String orderStatus(EduOrder order) {
        return EnrollmentService.orderStatus(order);
    }

    private String nextOrderNo() {
        return EnrollmentService.nextOrderNo();
    }

    private EduOrder requireOrder(Long id) {
        EduOrder order = orderMapper.selectById(id);
        if (order == null || !Objects.equals(order.getOrgId(), UserContext.orgId())) {
            throw new BizException("订单不存在");
        }
        requireFinanceRight("操作收费单");
        return order;
    }

    /** 收款与在线支付回调共用订单行锁，避免并发覆盖 paid / 重复触发课时发放 */
    private EduOrder requireOrderForUpdate(Long id) {
        EduOrder order = id == null ? null : orderMapper.selectOne(new LambdaQueryWrapper<EduOrder>()
                .eq(EduOrder::getId, id)
                .eq(EduOrder::getOrgId, UserContext.orgId())
                .last("FOR UPDATE"));
        if (order == null) {
            throw new BizException("订单不存在");
        }
        requireFinanceRight("操作收费单");
        return order;
    }

    // ==================== 续费开单 ====================

    public record RenewRequest(Long courseId, Integer lessons, BigDecimal amount, BigDecimal discount,
                               BigDecimal paid, String payMethod, String remark, Long promotionId) {
    }

    /**
     * 续费任务直接开单：收清自动发课时并完成续费任务，未收清则待激活
     */
    @Transactional
    @PostMapping("/renewals/{id}/renew")
    public Result<Map<String, Object>> renew(@PathVariable Long id, @RequestBody RenewRequest request) {
        requireFinanceRight("办理续费");
        Renewal renewal = renewalMapper.selectById(id);
        if (renewal == null || !Objects.equals(renewal.getOrgId(), UserContext.orgId())) {
            throw new BizException("续费任务不存在");
        }
        if ("DONE".equals(renewal.getStatus())) {
            throw new BizException("该续费任务已完成");
        }
        Student student = requireStudent(renewal.getStudentId());
        Course course = request.courseId() == null ? null : courseMapper.selectById(request.courseId());
        int lessons = request.lessons() == null
                ? (course != null && course.getTotalLessons() != null ? course.getTotalLessons() : 0)
                : Math.max(0, request.lessons());
        if (lessons <= 0) {
            throw new BizException("请填写续报课时");
        }
        BigDecimal amount = nzMoney(request.amount());
        BigDecimal discount = nzMoney(request.discount());
        BigDecimal net = amount.subtract(discount);
        if (net.compareTo(BigDecimal.ZERO) < 0) {
            throw new BizException("应收金额不能为负");
        }
        BigDecimal paid = nzMoney(request.paid()).max(BigDecimal.ZERO);
        if (paid.compareTo(net) > 0) {
            paid = net;
        }

        EduOrder order = enrollmentService.createOrder(new EnrollmentService.OrderDraft(
                student.getId(), request.courseId(), null, "RENEW", lessons, amount, discount, paid,
                request.payMethod(),
                request.remark() == null || request.remark().isBlank() ? "续费任务开单" : request.remark(),
                UserContext.userId(), request.promotionId()), true);

        boolean activated = "PAID".equals(order.getStatus());
        renewal.setOrderId(order.getId());
        renewal.setStatus(activated ? "DONE" : "CONTACTED");
        if (activated) {
            renewal.setDoneLessons(lessons);
            renewal.setDueDate(LocalDate.now());
        }
        renewalMapper.updateById(renewal);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("orderId", order.getId());
        result.put("orderNo", order.getOrderNo());
        result.put("status", order.getStatus());
        result.put("activated", activated);
        result.put("renewalStatus", renewal.getStatus());
        result.put("lessons", lessons);
        return Result.ok(result);
    }

    // ==================== 收费单补录 ====================

    public record OrderEditRequest(Long courseId, Integer lessons, BigDecimal amount, BigDecimal discount, String reason) {
    }

    /**
     * 补录/修改未收清订单的金额与课时（试听转化生成的 0 元单可在这里补全）
     */
    @Transactional
    @PutMapping("/orders/{id}")
    public Result<Map<String, Object>> editOrder(@PathVariable Long id, @RequestBody OrderEditRequest request) {
        EduOrder order = requireOrder(id);
        // 同一个接口承担「待定价补录」与「改金额 / 改课时」两种动作：按订单当前状态分派，权限与原因各自独立
        boolean backfill = "PENDING_PRICING".equals(order.getStatus());
        actionPermissionService.enforce(backfill ? "order.backfill" : "order.editAmount",
                request.reason(), "ORDER", id, backfill ? "待定价补录" : "修改订单金额 / 课时");
        requireFinanceRight("补录或修改收费单");
        // 月结后锁定月的订单禁止补录 / 改金额 / 改课时，避免历史月报表被回改
        monthCloseService.assertOrderEditable(order);
        if (List.of("REFUNDED", "CANCELLED").contains(order.getStatus())) {
            throw new BizException("已退费或已取消的订单不能修改");
        }
        List<HourPackage> packages = packageMapper.selectList(new LambdaQueryWrapper<HourPackage>()
                .eq(HourPackage::getOrgId, UserContext.orgId())
                .eq(HourPackage::getOrderId, order.getId()));
        boolean granted = packages.stream()
                .anyMatch(p -> !"PENDING".equals(p.getStatus()) && !"REFUNDED".equals(p.getStatus()));
        int lessons = request.lessons() == null ? nz(order.getLessons()) : Math.max(0, request.lessons());
        if ("RETAIL".equals(order.getType())) {
            // 零售订单不涉及课时，补录时强制清零
            lessons = 0;
        }
        if (granted && lessons != nz(order.getLessons())) {
            throw new BizException("课时已发放，不能再改课时数，请用课时调整");
        }
        BigDecimal amount = request.amount() == null ? nzMoney(order.getAmount()) : nzMoney(request.amount());
        BigDecimal discount = request.discount() == null ? nzMoney(order.getDiscount()) : nzMoney(request.discount());
        // 优惠金额改动单独走「超阈值优惠」动作，避免只靠改金额动作绕过优惠审批
        if (discount.compareTo(nzMoney(order.getDiscount())) != 0) {
            actionPermissionService.enforce("order.discount", request.reason(), "ORDER", id,
                    "优惠调整 " + nzMoney(order.getDiscount()) + " → " + discount);
        }
        // 用过优惠方案的订单不允许手工改优惠金额，否则订单与优惠使用记录的口径会对不上
        if (discount.compareTo(nzMoney(order.getDiscount())) != 0
                && promotionService.hasApply(UserContext.orgId(), order.getId())) {
            throw new BizException("该订单已使用优惠方案，优惠金额不能手工修改，如需调整请退费后重新开单");
        }
        BigDecimal net = amount.subtract(discount);
        BigDecimal oldNet = nzMoney(order.getAmount()).subtract(nzMoney(order.getDiscount()));
        boolean wasPriced = oldNet.compareTo(BigDecimal.ZERO) > 0 || nzMoney(order.getPaid()).compareTo(BigDecimal.ZERO) > 0;
        // 已定价订单改回 0 元必须走赠课审批，先给出明确指引，不能只报「应收小于已收」
        if (net.compareTo(BigDecimal.ZERO) <= 0 && wasPriced) {
            throw new BizException("已定价订单不能直接改回 0 元，请走「变更为赠课」审批");
        }
        if (net.compareTo(nzMoney(order.getPaid())) < 0) {
            throw new BizException("应收金额不能小于已收金额");
        }
        Long oldCourseId = order.getCourseId();
        int oldLessons = nz(order.getLessons());
        if (request.courseId() != null) {
            Course course = courseMapper.selectById(request.courseId());
            if (course != null && Objects.equals(course.getOrgId(), UserContext.orgId())) {
                order.setCourseId(course.getId());
                order.setCourseName(course.getName());
            }
        }
        order.setAmount(amount);
        order.setDiscount(discount);
        order.setLessons(lessons);
        Student orderStudent = order.getStudentId() == null ? null : studentMapper.selectById(order.getStudentId());
        if (net.compareTo(BigDecimal.ZERO) <= 0) {
            // 已定价 / 已收款 / 已发课时的订单改回 0 元，必须走「变更为赠课」审批留痕
            if (wasPriced || granted) {
                throw new BizException("已定价订单不能直接改回 0 元，请走「变更为赠课」审批");
            }
            if (amount.compareTo(BigDecimal.ZERO) > 0 && discount.compareTo(amount) == 0) {
                // 原价 + 等额减免：保留原价与减免额，课时正常发放
                order.setPricingMode("WAIVER");
                order.setStatus("PAID");
                order.setPricingNote("补录时转为全额减免");
                orderMapper.updateById(order);
                if (!granted && lessons > 0 && orderStudent != null) {
                    HourPackage placeholder = packages.stream()
                            .filter(p -> "PENDING".equals(p.getStatus())).findFirst().orElse(null);
                    if (placeholder != null) {
                        packageMapper.deleteById(placeholder.getId());
                    }
                    enrollmentService.grantHours(order, orderStudent, lessons);
                }
                todoService.closePendingByRef(UserContext.orgId(),
                        EnrollmentService.AMOUNT_PENDING_TYPE, "STUDENT", order.getStudentId(), UserContext.userId());
                return Result.ok(Map.of("id", order.getId(), "status", order.getStatus(),
                        "netAmount", net, "lessons", lessons));
            }
            // 仍未定价：保持待补录，课时继续冻结，补录确认后才移出待补录列表
            order.setPricingMode("PENDING_PRICING");
            order.setStatus("PENDING_PRICING");
            orderMapper.updateById(order);
            HourPackage pending = packages.stream().filter(p -> "PENDING".equals(p.getStatus()))
                    .findFirst().orElse(null);
            if (pending != null) {
                pending.setTotalHours(lessons);
                pending.setCourseId(order.getCourseId());
                pending.setName((order.getCourseName() == null || order.getCourseName().isBlank()
                        ? "报名课包" : order.getCourseName() + " 课包") + " " + lessons + " 课时");
                packageMapper.updateById(pending);
            } else if (!granted && lessons > 0 && orderStudent != null) {
                enrollmentService.createPackageForOrder(order, orderStudent, lessons, "PENDING");
            }
            return Result.ok(Map.of("id", order.getId(), "status", order.getStatus(),
                    "netAmount", net, "lessons", lessons));
        }
        // 正常定价：转 UNPAID / PARTIAL / PAID，并按已收金额决定是否发课时
        order.setPricingMode("NORMAL");
        order.setStatus(orderStatus(order));
        order.setPricingNote("补录确认定价");
        orderMapper.updateById(order);
        HourPackage pending = packages.stream().filter(p -> "PENDING".equals(p.getStatus()))
                .findFirst().orElse(null);
        if (!granted && lessons > 0 && pending != null) {
            pending.setTotalHours(lessons);
            pending.setCourseId(order.getCourseId());
            pending.setName((order.getCourseName() == null || order.getCourseName().isBlank()
                    ? "报名课包" : order.getCourseName() + " 课包") + " " + lessons + " 课时");
            packageMapper.updateById(pending);
        } else if (!granted && lessons > 0 && orderStudent != null) {
            enrollmentService.createPackageForOrder(order, orderStudent, lessons, "PENDING");
        }
        if (nzMoney(order.getPaid()).compareTo(BigDecimal.ZERO) > 0) {
            enrollmentService.activateOrderIfPaid(order);
        }
        // 改课包 / 改课时属于合同变更：主合同不动，生成补充协议留痕
        if ((request.courseId() != null && !Objects.equals(oldCourseId, order.getCourseId()))
                || lessons != oldLessons) {
            try {
                contractService.createSupplement(order.getId(), "改课包 / 课时调整："
                        + oldLessons + " 课时 → " + lessons + " 课时", "PACKAGE_CHANGE");
            } catch (Exception e) {
                // 补充协议失败不阻断补录主流程
                org.slf4j.LoggerFactory.getLogger(AcademicController.class)
                        .warn("supplement contract skipped: {}", e.getMessage());
            }
        }
        // 金额已补录：待补录金额待办关闭，欠费跟进交给收费单列表
        if (order.getStudentId() != null) {
            todoService.closePendingByRef(UserContext.orgId(),
                    EnrollmentService.AMOUNT_PENDING_TYPE, "STUDENT", order.getStudentId(), UserContext.userId());
        }
        return Result.ok(Map.of("id", order.getId(), "status", order.getStatus(),
                "netAmount", net, "lessons", lessons));
    }

    // ==================== 0 元单三分类 ====================

    /**
     * 赠送台账：赠课审批通过后按标准价记成本，供财务核算赠课成本
     */
    @GetMapping("/gift-ledger")
    public Result<Map<String, Object>> giftLedger() {
        requireManager("查看赠送台账");
        List<com.qiming.ai.entity.EduGiftLedger> rows = giftLedgerMapper.selectList(
                new LambdaQueryWrapper<com.qiming.ai.entity.EduGiftLedger>()
                        .eq(com.qiming.ai.entity.EduGiftLedger::getOrgId, UserContext.orgId())
                        .orderByDesc(com.qiming.ai.entity.EduGiftLedger::getId));
        Map<Long, String> studentNames = new LinkedHashMap<>();
        if (!rows.isEmpty()) {
            studentMapper.selectBatchIds(rows.stream()
                            .map(com.qiming.ai.entity.EduGiftLedger::getStudentId)
                            .filter(Objects::nonNull).distinct().toList())
                    .forEach(s -> studentNames.put(s.getId(), s.getName()));
        }
        List<Map<String, Object>> items = new ArrayList<>();
        BigDecimal totalCost = BigDecimal.ZERO;
        BigDecimal totalRevokedCost = BigDecimal.ZERO;
        int totalLessons = 0;
        int totalRevokedLessons = 0;
        for (com.qiming.ai.entity.EduGiftLedger row : rows) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", row.getId());
            item.put("orderId", row.getOrderId());
            item.put("studentId", row.getStudentId());
            item.put("studentName", studentNames.getOrDefault(row.getStudentId(), ""));
            item.put("lessons", row.getLessons());
            item.put("standardUnitPrice", row.getStandardUnitPrice());
            item.put("costAmount", row.getCostAmount());
            // 撤销只做冲销累加，原发放行永久保留：净成本 = 原赠 − 已撤销
            int revokedLessons = row.getRevokedLessons() == null ? 0 : row.getRevokedLessons();
            BigDecimal revokedCost = nzMoney(row.getRevokedCost());
            item.put("revokedLessons", revokedLessons);
            item.put("revokedCost", revokedCost);
            item.put("netLessons", (row.getLessons() == null ? 0 : row.getLessons()) - revokedLessons);
            item.put("netCost", nzMoney(row.getCostAmount()).subtract(revokedCost));
            item.put("revokedAt", row.getRevokedAt());
            item.put("revokeReason", row.getRevokeReason());
            item.put("approvedBy", row.getApprovedBy());
            String approvedName = "";
            if (Long.valueOf(0).equals(row.getApprovedBy())) {
                approvedName = "系统迁移";
            } else if (row.getApprovedBy() != null) {
                SysUser approvedUser = userMapper.selectById(row.getApprovedBy());
                approvedName = approvedUser == null ? "" : approvedUser.getName();
            }
            item.put("approvedByName", approvedName);
            item.put("remark", row.getRemark());
            item.put("createdAt", row.getCreatedAt());
            items.add(item);
            totalCost = totalCost.add(nzMoney(row.getCostAmount()));
            totalRevokedCost = totalRevokedCost.add(nzMoney(row.getRevokedCost()));
            totalLessons += row.getLessons() == null ? 0 : row.getLessons();
            totalRevokedLessons += row.getRevokedLessons() == null ? 0 : row.getRevokedLessons();
        }
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("count", items.size());
        summary.put("lessons", totalLessons);
        summary.put("totalCost", totalCost.setScale(2, RoundingMode.HALF_UP));
        summary.put("revokedLessons", totalRevokedLessons);
        summary.put("revokedCost", totalRevokedCost.setScale(2, RoundingMode.HALF_UP));
        summary.put("originalCost", totalCost.setScale(2, RoundingMode.HALF_UP));
        summary.put("netCost", totalCost.subtract(totalRevokedCost).setScale(2, RoundingMode.HALF_UP));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("summary", summary);
        result.put("items", items);
        return Result.ok(result);
    }

    public record GiftApplyRequest(BigDecimal standardUnitPrice, String remark) {
    }

    public record GiftReviewRequest(Boolean approved, String remark, String reason) {
    }

    public record WaiveRequest(BigDecimal amount, String remark) {
    }

    /** 变更为赠课：进入审批，通过后才发课时 */
    @RequireAction("gift.apply")
    @PostMapping("/orders/{id}/gift-apply")
    public Result<Map<String, Object>> applyGift(@PathVariable Long id, @RequestBody(required = false) GiftApplyRequest request) {
        requireFinanceRight("申请赠课");
        GiftApplyRequest req = request == null ? new GiftApplyRequest(null, null) : request;
        return Result.ok(zeroOrderService.applyGift(id, req.standardUnitPrice(), req.remark()));
    }

    /** 赠课审批：校长 / 财务通过或驳回 */
    @RequireAction("gift.approve")
    @PostMapping("/orders/{id}/gift-review")
    public Result<Map<String, Object>> reviewGift(@PathVariable Long id, @RequestBody GiftReviewRequest request) {
        if (request == null || request.approved() == null) {
            throw new BizException("请选择通过或驳回");
        }
        actionPermissionService.requireBodyReason("gift.approve", request.reason());
        requireManager("赠课审批");
        return Result.ok(zeroOrderService.reviewGift(id, request.approved(), request.remark()));
    }

    /** 转为全额减免：保留原价与减免额，课时正常发放 */
    @PostMapping("/orders/{id}/waive")
    public Result<Map<String, Object>> waiveOrder(@PathVariable Long id, @RequestBody(required = false) WaiveRequest request) {
        requireFinanceRight("转减免");
        WaiveRequest req = request == null ? new WaiveRequest(null, null) : request;
        return Result.ok(zeroOrderService.waive(id, req.amount(), req.remark()));
    }

    // ==================== 请假申请 ====================

    @GetMapping("/leaves")
    public Result<Map<String, Object>> leaves(@RequestParam(required = false) String status) {
        LambdaQueryWrapper<LeaveRequest> query = new LambdaQueryWrapper<LeaveRequest>()
                .eq(LeaveRequest::getOrgId, UserContext.orgId());
        List<Long> visible = scopeService.visibleStudentIds();
        if (visible != null) {
            if (visible.isEmpty()) {
                Map<String, Object> empty = new LinkedHashMap<>();
                empty.put("pending", 0L);
                empty.put("counts", emptyLeaveCounts());
                empty.put("items", List.of());
                return Result.ok(empty);
            }
            query.in(LeaveRequest::getStudentId, visible);
        }
        List<LeaveRequest> scoped = leaveMapper.selectList(query
                .orderByDesc(LeaveRequest::getCreatedAt).orderByDesc(LeaveRequest::getId));
        Map<String, Long> counts = new LinkedHashMap<>();
        counts.put("all", (long) scoped.size());
        counts.put("pending", scoped.stream().filter(l -> "PENDING".equals(l.getStatus())).count());
        counts.put("approved", scoped.stream().filter(l -> "APPROVED".equals(l.getStatus())).count());
        counts.put("rejected", scoped.stream().filter(l -> "REJECTED".equals(l.getStatus())).count());
        List<LeaveRequest> list = scoped.stream()
                .filter(l -> status == null || status.isBlank() || "ALL".equals(status) || status.equals(l.getStatus()))
                .limit(200).toList();
        Map<Long, Student> students = studentMapper.selectList(new LambdaQueryWrapper<Student>()
                        .eq(Student::getOrgId, UserContext.orgId())).stream()
                .collect(Collectors.toMap(Student::getId, Function.identity()));
        Map<Long, Lesson> lessons = lessonMapper.selectList(new LambdaQueryWrapper<Lesson>()
                        .eq(Lesson::getOrgId, UserContext.orgId())).stream()
                .collect(Collectors.toMap(Lesson::getId, Function.identity()));
        List<Map<String, Object>> items = list.stream().map(l -> {
            Student student = students.get(l.getStudentId());
            Lesson lesson = l.getLessonId() == null ? null : lessons.get(l.getLessonId());
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", l.getId());
            item.put("studentId", l.getStudentId());
            item.put("studentName", student == null ? "学员" : student.getName());
            item.put("avatarColor", student == null ? "#17524A" : student.getAvatarColor());
            item.put("className", lesson == null
                    ? classNameOf(student == null ? null : student.getClassId()) : classNameOf(lesson.getClassId()));
            item.put("lessonId", l.getLessonId());
            // 按日期请假没挂到课次的，审批通过后走「待排补课」，列表里直接标出来
            item.put("needsLesson", l.getLessonId() == null);
            item.put("lessonTime", lesson == null ? null : lesson.getStartTime());
            item.put("leaveDate", l.getLeaveDate());
            item.put("reason", l.getReason());
            item.put("status", l.getStatus());
            item.put("applyBy", l.getApplyBy());
            item.put("reviewedAt", l.getReviewedAt());
            item.put("createdAt", l.getCreatedAt());
            return item;
        }).toList();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("pending", counts.get("pending"));
        result.put("counts", counts);
        result.put("items", items);
        return Result.ok(result);
    }

    private Map<String, Long> emptyLeaveCounts() {
        Map<String, Long> counts = new LinkedHashMap<>();
        counts.put("all", 0L);
        counts.put("pending", 0L);
        counts.put("approved", 0L);
        counts.put("rejected", 0L);
        return counts;
    }

    public record LeaveRequestDto(Long studentId, Long lessonId, String leaveDate, String reason) {
    }

    @Transactional
    @PostMapping("/leaves")
    public Result<Map<String, Object>> applyLeave(@RequestBody LeaveRequestDto request) {
        Long studentId = request.studentId();
        String applyBy = "STAFF";
        if (scopeService.isParent()) {
            List<Long> bound = scopeService.visibleStudentIds();
            if (bound == null || bound.isEmpty()) {
                throw new BizException("当前账号未绑定学员");
            }
            studentId = bound.get(0);
            applyBy = "PARENT";
        }
        return Result.ok(createLeave(studentId, request.lessonId(), request.leaveDate(), request.reason(), applyBy));
    }

    /**
     * 家长端提交请假（家长账号只能访问 /api/parent/**）
     */
    @Transactional
    @PostMapping("/parent/leaves")
    public Result<Map<String, Object>> parentApplyLeave(@RequestBody LeaveRequestDto request) {
        List<Long> bound = scopeService.visibleStudentIds();
        if (bound == null || bound.isEmpty()) {
            throw new BizException("当前账号未绑定学员");
        }
        if (request.reason() == null || request.reason().trim().length() < 2) {
            throw new BizException("请填写请假原因，便于老师安排补课");
        }
        return Result.ok(createLeave(bound.get(0), request.lessonId(), request.leaveDate(), request.reason().trim(), "PARENT"));
    }

    private Map<String, Object> createLeave(Long studentId, Long lessonId, String leaveDateText,
                                            String reason, String applyBy) {
        if (studentId == null) {
            throw new BizException("请选择学员");
        }
        Student student = requireStudent(studentId);
        LocalDate leaveDate = parseDate(leaveDateText, null);
        Lesson lesson = null;
        if (lessonId != null) {
            lesson = lessonMapper.selectById(lessonId);
            if (lesson == null || !Objects.equals(lesson.getOrgId(), UserContext.orgId())) {
                throw new BizException("课程不存在");
            }
            leaveDate = lesson.getLessonDate();
        } else if (leaveDate != null) {
            // 按日期请假：尽量挂到当天该班级的课次上，审批通过后就能直接生成补课单
            lesson = matchLessonByDate(student, leaveDate);
        }
        if (leaveDate == null) {
            throw new BizException("请选择请假日期或课程");
        }
        Long exists = leaveMapper.selectCount(new LambdaQueryWrapper<LeaveRequest>()
                .eq(LeaveRequest::getOrgId, UserContext.orgId())
                .eq(LeaveRequest::getStudentId, student.getId())
                .eq(LeaveRequest::getStatus, "PENDING")
                .eq(LeaveRequest::getLeaveDate, leaveDate));
        if (exists != null && exists > 0) {
            throw new BizException("这一天已经提交过请假，等待审批即可");
        }
        LeaveRequest leave = new LeaveRequest();
        leave.setOrgId(UserContext.orgId());
        leave.setStudentId(student.getId());
        leave.setLessonId(lesson == null ? null : lesson.getId());
        leave.setLeaveDate(leaveDate);
        leave.setReason(reason);
        leave.setStatus("PENDING");
        leave.setApplyBy(applyBy);
        leave.setCreatedAt(LocalDateTime.now());
        leaveMapper.insert(leave);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", leave.getId());
        result.put("status", leave.getStatus());
        result.put("lessonId", leave.getLessonId());
        // 没匹配到课次的请假也允许提交，审批通过后按「待排补课」处理
        result.put("needsLesson", leave.getLessonId() == null);
        result.put("message", leave.getLessonId() == null
                ? "请假已提交：当天没有课次，审批通过后将生成待排补课待办"
                : "请假已提交，已挂到当天课次");
        return result;
    }

    /**
     * 按日期请假时匹配该学员班级当天的课次：优先还没上的那节，其次当天任意一节
     */
    private Lesson matchLessonByDate(Student student, LocalDate leaveDate) {
        if (student.getClassId() == null || leaveDate == null) {
            return null;
        }
        List<Lesson> lessons = lessonMapper.selectList(new LambdaQueryWrapper<Lesson>()
                .eq(Lesson::getOrgId, UserContext.orgId())
                .eq(Lesson::getClassId, student.getClassId())
                .eq(Lesson::getLessonDate, leaveDate)
                .orderByAsc(Lesson::getStartTime));
        if (lessons.isEmpty()) {
            return null;
        }
        return lessons.stream().filter(l -> !"FINISHED".equals(l.getStatus())).findFirst()
                .orElse(lessons.get(0));
    }

    public record ReviewRequest(String status, String reason, Long lessonId) {
    }

    @Transactional
    @PutMapping("/leaves/{id}")
    public Result<Map<String, Object>> reviewLeave(@PathVariable Long id, @RequestBody ReviewRequest request) {
        String status = request.status() == null ? "" : request.status();
        if (!List.of("APPROVED", "REJECTED").contains(status)) {
            throw new BizException("审批结果不合法");
        }
        return Result.ok(approvalCenterService.reviewLeave(id, "APPROVED".equals(status), request.reason(),
                request.lessonId()));
    }

    /**
     * 请假没绑课次时，审批页拉取该学员当天/近期可补选的课次
     */
    @GetMapping("/leaves/{id}/lesson-options")
    public Result<Map<String, Object>> leaveLessonOptions(@PathVariable Long id) {
        return Result.ok(approvalCenterService.leaveLessonOptions(id));
    }

    public record BindLessonRequest(Long lessonId) {
    }

    /**
     * 补选来源课次：待审批的绑定后审批即生成补课单；已通过的补选后立即补建（幂等，不会重复建单）
     */
    @Transactional
    @PutMapping("/leaves/{id}/lesson")
    public Result<Map<String, Object>> bindLeaveLesson(@PathVariable Long id, @RequestBody BindLessonRequest request) {
        if (request.lessonId() == null) {
            throw new BizException("请选择课次");
        }
        return Result.ok(approvalCenterService.bindLeaveLesson(id, request.lessonId()));
    }

    // ==================== 家长端：课表 ====================

    @GetMapping("/parent/schedule")
    public Result<Map<String, Object>> parentSchedule() {
        List<Long> bound = scopeService.visibleStudentIds();
        if (bound == null || bound.isEmpty()) {
            return Result.ok(Map.of("days", List.of(), "studentName", ""));
        }
        Student student = studentMapper.selectById(bound.get(0));
        if (student == null) {
            return Result.ok(Map.of("days", List.of(), "studentName", ""));
        }
        LocalDate from = LocalDate.now().minusDays(7);
        LocalDate to = LocalDate.now().plusDays(30);
        LambdaQueryWrapper<Lesson> lessonQuery = new LambdaQueryWrapper<Lesson>()
                .eq(Lesson::getOrgId, UserContext.orgId())
                .between(Lesson::getLessonDate, from, to);
        if (student.getClassId() != null) {
            lessonQuery.and(w -> w.eq(Lesson::getClassId, student.getClassId())
                    .or(x -> x.isNull(Lesson::getClassId).eq(Lesson::getStudentId, student.getId())));
        } else {
            // 未分班学员没有班级课次，只有自己的 1对1 课次
            lessonQuery.isNull(Lesson::getClassId).eq(Lesson::getStudentId, student.getId());
        }
        List<Lesson> lessons = lessonMapper.selectList(lessonQuery
                .orderByAsc(Lesson::getLessonDate).orderByAsc(Lesson::getStartTime));
        Map<LocalDate, List<Map<String, Object>>> byDate = new TreeMap<>();
        // 家长课表带出这节课孩子的到校 / 签退时间与点名照片，家长不用再单独问老师
        Map<Long, Attendance> attendanceMap = new HashMap<>();
        if (!lessons.isEmpty()) {
            List<Attendance> records = attendanceMapper.selectList(new LambdaQueryWrapper<Attendance>()
                    .eq(Attendance::getStudentId, student.getId())
                    .in(Attendance::getLessonId, lessons.stream().map(Lesson::getId).toList()));
            records.forEach(record -> attendanceMap.putIfAbsent(record.getLessonId(), record));
        }
        for (Lesson lesson : lessons) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", lesson.getId());
            item.put("startTime", lesson.getStartTime());
            item.put("endTime", lesson.getEndTime());
            boolean oneOnOne = lesson.getClassId() == null;
            item.put("className", oneOnOne ? "1对1 · " + student.getName() : classNameOf(lesson.getClassId()));
            item.put("isOneOnOne", oneOnOne);
            item.put("courseName", lesson.getCourseName());
            item.put("unitName", lesson.getUnitName());
            item.put("status", lesson.getStatus());
            putAttendanceView(item, attendanceMap.get(lesson.getId()));
            byDate.computeIfAbsent(lesson.getLessonDate(), key -> new ArrayList<>()).add(item);
        }
        // 补课也算孩子的课：已排课 / 已完成的补课一起出现在家长课表里
        for (Map<String, Object> makeup : makeupService.scheduleEntries(
                UserContext.orgId(), from, to, null, student.getId(), null)) {
            Object day = makeup.get("lessonDate");
            if (!(day instanceof LocalDate date)) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", makeup.get("id"));
            item.put("startTime", makeup.get("startTime"));
            item.put("endTime", makeup.get("endTime"));
            item.put("className", makeup.get("className"));
            item.put("courseName", makeup.get("courseName"));
            item.put("unitName", "");
            item.put("status", makeup.get("status"));
            item.put("isMakeup", true);
            byDate.computeIfAbsent(date, key -> new ArrayList<>()).add(item);
        }
        List<Map<String, Object>> days = new ArrayList<>();
        byDate.forEach((date, list) -> {
            Map<String, Object> day = new LinkedHashMap<>();
            day.put("date", date.toString());
            day.put("lessons", list.stream()
                    .sorted(Comparator.comparing(item -> item.get("startTime") == null
                            ? "" : String.valueOf(item.get("startTime"))))
                    .toList());
            days.add(day);
        });
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("studentName", student.getName());
        result.put("className", classNameOf(student.getClassId()));
        result.put("remaining", Math.max(0, nz(student.getTotalLessons()) - nz(student.getUsedLessons())));
        result.put("days", days);
        return Result.ok(result);
    }

    @GetMapping("/parent/leaves")
    public Result<List<Map<String, Object>>> parentLeaves() {
        List<Long> bound = scopeService.visibleStudentIds();
        if (bound == null || bound.isEmpty()) {
            return Result.ok(List.of());
        }
        List<LeaveRequest> list = leaveMapper.selectList(new LambdaQueryWrapper<LeaveRequest>()
                .eq(LeaveRequest::getOrgId, UserContext.orgId())
                .eq(LeaveRequest::getStudentId, bound.get(0))
                .orderByDesc(LeaveRequest::getCreatedAt).last("limit 20"));
        return Result.ok(list.stream().map(l -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", l.getId());
            item.put("leaveDate", l.getLeaveDate());
            item.put("reason", l.getReason());
            item.put("status", l.getStatus());
            item.put("createdAt", l.getCreatedAt());
            return item;
        }).toList());
    }

    // ==================== 教师课表 ====================

    @GetMapping("/teacher/schedule")
    public Result<Map<String, Object>> teacherSchedule(@RequestParam(required = false) Long teacherId,
                                                       @RequestParam(required = false) String from,
                                                       @RequestParam(required = false) String to) {
        Long target = teacherId;
        // 校长 / 平台管理员不传老师时看本机构全部课表：移动端不强制选老师，试听也要能看到
        boolean allTeachers = false;
        if (target == null) {
            if (scopeService.isBoss() || scopeService.isPlatformAdmin()) {
                allTeachers = true;
            } else if (!scopeService.isTeacher()) {
                throw new BizException("请选择老师");
            } else {
                target = UserContext.userId();
            }
        }
        SysUser teacher = null;
        if (!allTeachers) {
            if (scopeService.isTeacher() && !Objects.equals(target, UserContext.userId())) {
                throw new BizException(403, "只能查看自己的课表");
            }
            teacher = userMapper.selectById(target);
            if (teacher == null || !Objects.equals(teacher.getOrgId(), UserContext.orgId())) {
                throw new BizException("老师不存在");
            }
        }
        LocalDate start = parseDate(from, LocalDate.now().withDayOfMonth(1));
        LocalDate end = parseDate(to, LocalDate.now().plusDays(28));
        // 看全机构课表时按当前校区收窄，与课次列表、教务报表同口径
        Long campus = scopeService.campusFilter();
        LambdaQueryWrapper<Lesson> lessonQuery = new LambdaQueryWrapper<Lesson>()
                .eq(Lesson::getOrgId, UserContext.orgId())
                .between(Lesson::getLessonDate, start, end)
                .orderByAsc(Lesson::getLessonDate).orderByAsc(Lesson::getStartTime);
        if (allTeachers) {
            lessonQuery.eq(campus != null, Lesson::getCampusId, campus);
        } else {
            lessonQuery.eq(Lesson::getTeacherId, target);
        }
        List<Lesson> lessons = lessonMapper.selectList(lessonQuery);
        // 只做只读检查：同一班级同一时段出现重叠课次属于历史脏数据，这里记录日志方便清理，查询结果不做去重
        logDuplicateClassLessons(lessons);
        // 看全机构课表时要标出每节课 / 每张试听是谁带的，本机构员工名字一次查出来
        Map<Long, SysUser> orgTeachers = new LinkedHashMap<>();
        if (allTeachers) {
            for (SysUser orgUser : userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                    .eq(SysUser::getOrgId, UserContext.orgId()))) {
                orgTeachers.put(orgUser.getId(), orgUser);
            }
        }
        Map<LocalDate, List<Map<String, Object>>> byDate = new TreeMap<>();
        // 1对1 课次同样落在课次表里（班级为空 + 学员有值），课表上要标出 isOneOnOne 并显示学员名
        Map<Long, Student> oneOnOneStudents = oneOnOneStudents(lessons);
        // 教室、应到人数、实到人数与 PC 工作台 / 课次列表保持同一口径
        List<Long> lessonIds = lessons.stream().map(Lesson::getId).filter(Objects::nonNull).toList();
        Map<Long, List<Attendance>> attendanceByLesson = lessonIds.isEmpty() ? Map.of()
                : attendanceMapper.selectList(new LambdaQueryWrapper<Attendance>()
                        .in(Attendance::getLessonId, lessonIds)).stream()
                .collect(Collectors.groupingBy(Attendance::getLessonId));
        List<Long> lessonRoomIds = lessons.stream().map(Lesson::getRoomId).filter(Objects::nonNull).distinct().toList();
        List<Long> lessonClassIds = lessons.stream().map(Lesson::getClassId).filter(Objects::nonNull).distinct().toList();
        // 班级配置了默认教室、课次没单独指定教室时按班级教室展示，避免课表上出现「教室待定」
        Map<Long, EduClass> scheduleClasses = lessonClassIds.isEmpty() ? Map.of()
                : classMapper.selectBatchIds(lessonClassIds).stream()
                .collect(Collectors.toMap(EduClass::getId, Function.identity()));
        List<Long> roomIds = new java.util.ArrayList<>(lessonRoomIds);
        scheduleClasses.values().stream().map(EduClass::getRoomId).filter(Objects::nonNull)
                .filter(id -> !roomIds.contains(id)).forEach(roomIds::add);
        Map<Long, Classroom> roomMap = roomIds.isEmpty() ? Map.of()
                : classroomMapper.selectBatchIds(roomIds).stream()
                .collect(Collectors.toMap(Classroom::getId, Function.identity()));
        Map<Long, Long> activeCounts = lessonClassIds.isEmpty() ? Map.of()
                : studentMapper.selectList(new LambdaQueryWrapper<Student>()
                        .eq(Student::getOrgId, UserContext.orgId())
                        .eq(Student::getStatus, "ACTIVE")
                        .in(Student::getClassId, lessonClassIds)).stream()
                .collect(Collectors.groupingBy(Student::getClassId, Collectors.counting()));
        for (Lesson lesson : lessons) {
            SysUser lessonTeacher = teacher != null ? teacher : orgTeachers.get(lesson.getTeacherId());
            boolean oneOnOne = lesson.getClassId() == null && lesson.getStudentId() != null;
            Student oneOnOneStudent = oneOnOne ? oneOnOneStudents.get(lesson.getStudentId()) : null;
            String studentName = oneOnOneStudent == null ? "" : oneOnOneStudent.getName();
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", lesson.getId());
            item.put("className", oneOnOne
                    ? "1对1 · " + (studentName.isBlank() ? "学员" : studentName)
                    : classNameOf(lesson.getClassId()));
            item.put("courseName", lesson.getCourseName());
            item.put("unitName", lesson.getUnitName());
            item.put("startTime", lesson.getStartTime());
            item.put("endTime", lesson.getEndTime());
            item.put("status", lesson.getStatus());
            item.put("teacherName", lessonTeacher == null ? "" : lessonTeacher.getName());
            item.put("isOneOnOne", oneOnOne);
            Long effectiveRoomId = lesson.getRoomId();
            if (effectiveRoomId == null && lesson.getClassId() != null
                    && scheduleClasses.get(lesson.getClassId()) != null) {
                effectiveRoomId = scheduleClasses.get(lesson.getClassId()).getRoomId();
            }
            Classroom lessonRoom = effectiveRoomId == null ? null : roomMap.get(effectiveRoomId);
            item.put("roomId", effectiveRoomId);
            item.put("roomName", lessonRoom == null ? "" : lessonRoom.getName());
            List<Attendance> records = attendanceByLesson.getOrDefault(lesson.getId(), List.of());
            item.put("present", records.stream().filter(a -> "PRESENT".equals(a.getStatus())).count());
            item.put("studentCount", oneOnOne ? 1
                    : activeCounts.getOrDefault(lesson.getClassId(), 0L));
            if (oneOnOne) {
                item.put("type", "ONE_ON_ONE");
                item.put("studentId", lesson.getStudentId());
                item.put("studentName", studentName);
            }
            byDate.computeIfAbsent(lesson.getLessonDate(), key -> new ArrayList<>()).add(item);
        }
        // 老师课表同样要看到自己已排的补课，否则补课排完老师在课表里找不到这节课
        List<Map<String, Object>> makeups = makeupService.scheduleEntries(
                UserContext.orgId(), start, end, allTeachers ? null : target, null, null);
        for (Map<String, Object> makeup : makeups) {
            Object day = makeup.get("lessonDate");
            if (!(day instanceof LocalDate date)) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", makeup.get("id"));
            item.put("makeupId", makeup.get("makeupId"));
            item.put("className", makeup.get("className"));
            item.put("courseName", makeup.get("courseName"));
            item.put("unitName", "");
            item.put("lessonDate", date.toString());
            item.put("startTime", makeup.get("startTime"));
            item.put("endTime", makeup.get("endTime"));
            item.put("status", makeup.get("status"));
            item.put("isMakeup", true);
            item.put("teacherName", makeup.get("teacherName"));
            item.put("studentName", makeup.get("studentName"));
            item.put("remark", makeup.get("remark"));
            byDate.computeIfAbsent(date, key -> new ArrayList<>()).add(item);
        }
        // 老师课表也要看到自己这天要带的试听：试听不进课次，但时间被占住了，不显示就会白跑一趟
        LambdaQueryWrapper<Trial> trialQuery = new LambdaQueryWrapper<Trial>()
                .eq(Trial::getOrgId, UserContext.orgId())
                .between(Trial::getTrialDate, start, end)
                .ne(Trial::getStatus, "CANCELED");
        if (allTeachers) {
            trialQuery.eq(campus != null, Trial::getCampusId, campus);
        } else {
            trialQuery.eq(Trial::getTeacherId, target);
        }
        List<Trial> trials = trialMapper.selectList(trialQuery);
        for (Trial trial : trials) {
            if (trial.getTrialDate() == null) {
                continue;
            }
            SysUser trialTeacher = teacher != null ? teacher : orgTeachers.get(trial.getTeacherId());
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", "trial-" + trial.getId());
            item.put("trialId", trial.getId());
            item.put("isTrial", true);
            item.put("type", "TRIAL");
            item.put("className", "试听 · " + trial.getChildName());
            item.put("courseName", trial.getCourseName());
            item.put("unitName", "");
            item.put("studentName", trial.getChildName());
            item.put("startTime", trial.getStartTime());
            item.put("endTime", trial.getEndTime());
            item.put("status", trial.getStatus());
            item.put("teacherName", trialTeacher == null ? "" : trialTeacher.getName());
            byDate.computeIfAbsent(trial.getTrialDate(), key -> new ArrayList<>()).add(item);
        }
        List<Map<String, Object>> days = new ArrayList<>();
        byDate.forEach((date, list) -> {
            Map<String, Object> day = new LinkedHashMap<>();
            day.put("date", date.toString());
            day.put("lessons", list.stream()
                    .sorted(Comparator.comparing(item -> item.get("startTime") == null
                            ? "" : String.valueOf(item.get("startTime"))))
                    .toList());
            days.add(day);
        });
        long finished = lessons.stream().filter(l -> "FINISHED".equals(l.getStatus())).count()
                + makeups.stream().filter(m -> "DONE".equals(m.get("status"))).count()
                + trials.stream().filter(t -> "DONE".equals(t.getStatus())).count();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("teacherId", target);
        result.put("teacherName", teacher == null ? "全部老师" : teacher.getName());
        result.put("total", lessons.size() + makeups.size() + trials.size());
        result.put("finished", finished);
        result.put("days", days);
        return Result.ok(result);
    }

    /**
     * 课次里属于 1对1 的学员：课表上用来显示「1对1 · 学员名」
     */
    private Map<Long, Student> oneOnOneStudents(List<Lesson> lessons) {
        List<Long> ids = lessons.stream()
                .filter(lesson -> lesson.getClassId() == null && lesson.getStudentId() != null)
                .map(Lesson::getStudentId).distinct().toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        return studentMapper.selectBatchIds(ids).stream()
                .collect(Collectors.toMap(Student::getId, Function.identity(), (a, b) -> a));
    }

    /**
     * 同一班级同一时段出现两节课属于脏数据（历史演示数据），只记录日志提示清理，不在课表查询里自动去重
     */
    private void logDuplicateClassLessons(List<Lesson> lessons) {
        Map<String, List<Lesson>> byClassDate = lessons.stream()
                .filter(l -> l.getClassId() != null && l.getLessonDate() != null)
                .collect(Collectors.groupingBy(l -> l.getClassId() + "|" + l.getLessonDate()));
        byClassDate.forEach((key, list) -> {
            for (int i = 0; i < list.size(); i++) {
                for (int j = i + 1; j < list.size(); j++) {
                    Lesson a = list.get(i);
                    Lesson b = list.get(j);
                    String aStart = timeOf(a.getStartTime(), "18:00");
                    String bStart = timeOf(b.getStartTime(), "18:00");
                    String aEnd = timeOf(a.getEndTime(), aStart);
                    String bEnd = timeOf(b.getEndTime(), bStart);
                    if (aStart.compareTo(bEnd) < 0 && bStart.compareTo(aEnd) < 0) {
                        log.warn("课表存在同一班级同一时段的重叠课次：班级 {} {} {} 与 {} 重叠，请检查排课数据",
                                a.getClassId(), a.getLessonDate(), aStart + "-" + aEnd, bStart + "-" + bEnd);
                    }
                }
            }
        });
    }

    private String timeOf(String value, String fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        String time = value.trim();
        return time.length() == 4 ? "0" + time : time;
    }

    // ==================== 教务报表 ====================

    @GetMapping("/reports/academic")
    public Result<Map<String, Object>> academicReport(@RequestParam(required = false) String from,
                                                      @RequestParam(required = false) String to,
                                                      @RequestParam(required = false) String entryMode) {
        scopeService.requireReportView();
        LocalDate start = parseDate(from, LocalDate.now().withDayOfMonth(1));
        LocalDate end = parseDate(to, LocalDate.now());
        String mode = entryMode == null || entryMode.isBlank() ? "PERIOD" : entryMode.trim().toUpperCase();
        if (!List.of("PERIOD", "ADJUSTMENT").contains(mode)) {
            throw new BizException(400, "entryMode 只支持 PERIOD / ADJUSTMENT");
        }
        // 教务报表与页面、导出同口径：无「跨校区看数」只看本校区，销售等本人角色按本人学员收窄
        Long campus = scopeService.reportCampusFilter(null);
        List<Long> scopedStudents = scopeService.reportVisibleStudentIds();
        String fromMonth = java.time.YearMonth.from(start).toString();
        String toMonth = java.time.YearMonth.from(end).toString();
        // 锁定月报表读快照，未锁月实时计算；调整期单独一列，不混进本期业务净营收
        // 锁定月快照没有校区维度：只有全机构口径（campus == null，即 ORG 范围）读快照；
        // 本校区 / 本人范围统一读实时数据（锁定月写操作已禁，数据稳定），页面、CSV、PDF 三处同口径
        Map<String, EduMonthClose> lockedMonths = new LinkedHashMap<>();
        if (campus == null) {
            for (EduMonthClose close : monthCloseService.lockedBetween(fromMonth, toMonth)) {
                lockedMonths.put(close.getMonth(), close);
            }
        }

        List<EduOrder> orders = orderMapper.selectList(new LambdaQueryWrapper<EduOrder>()
                .eq(EduOrder::getOrgId, UserContext.orgId())
                .eq(campus != null, EduOrder::getCampusId, campus)
                .ge(EduOrder::getCreatedAt, start.atStartOfDay())
                .le(EduOrder::getCreatedAt, end.atTime(23, 59, 59)));
        BigDecimal receivable = BigDecimal.ZERO;
        BigDecimal received = BigDecimal.ZERO;
        BigDecimal grossReceived = BigDecimal.ZERO;
        BigDecimal unpaid = BigDecimal.ZERO;
        // 优惠口径：原价（应收 + 优惠）= 优惠 + 应收，报表按「应收 / 实收 / 优惠」三分展示
        BigDecimal discountTotal = BigDecimal.ZERO;
        int promotionOrderCount = 0;
        // 退费按归属期归集：正常单看 entry_month（=业务归属月），调整单单独列示
        List<EduRefund> attributedRefunds = refundMapper.selectList(new LambdaQueryWrapper<EduRefund>()
                .eq(EduRefund::getOrgId, UserContext.orgId())
                .eq(EduRefund::getStatus, "DONE")
                .ge(EduRefund::getEntryMonth, fromMonth)
                .le(EduRefund::getEntryMonth, toMonth));
        Map<Long, BigDecimal> normalRefundByOrder = new HashMap<>();
        Map<String, BigDecimal> adjustmentBySource = new LinkedHashMap<>();
        BigDecimal adjustmentRefundTotal = BigDecimal.ZERO;
        List<Map<String, Object>> adjustmentItems = new ArrayList<>();
        for (EduRefund refund : attributedRefunds) {
            boolean adjustment = refund.getIsAdjustment() != null && refund.getIsAdjustment() == 1;
            if (adjustment) {
                String source = refund.getSourceMonth() == null ? "" : refund.getSourceMonth();
                adjustmentBySource.merge(source, nzMoney(refund.getAmount()), BigDecimal::add);
                adjustmentRefundTotal = adjustmentRefundTotal.add(nzMoney(refund.getAmount()));
                // 两种模式都返回逐笔调整明细，便于对账时反查到原订单
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("refundId", refund.getId());
                item.put("orderId", refund.getOrderId());
                item.put("orderNo", refund.getOrderNo());
                item.put("studentName", refund.getStudentName());
                item.put("amount", nzMoney(refund.getAmount()).negate());
                item.put("sourceMonth", refund.getSourceMonth());
                item.put("entryMonth", refund.getEntryMonth());
                item.put("reviewedAt", refund.getReviewedAt());
                adjustmentItems.add(item);
            } else {
                normalRefundByOrder.merge(refund.getOrderId(), nzMoney(refund.getAmount()), BigDecimal::add);
            }
        }
        BigDecimal refunded = BigDecimal.ZERO;
        int orderCount = 0;
        for (EduOrder order : orders) {
            if ("CANCELLED".equals(order.getStatus())) {
                continue;
            }
            BigDecimal recorded = normalRefundByOrder.get(order.getId());
            BigDecimal orderRefunded = RevenueMath.refundedOf(order, recorded);
            BigDecimal orderReceived = RevenueMath.receivedOf(order, recorded);
            // 应收 = 原价 − 优惠 − 退费，欠费 = 应收 − 实收（实收为退款后的净额）
            BigDecimal net = nzMoney(order.getAmount()).subtract(nzMoney(order.getDiscount()))
                    .subtract(orderRefunded).max(BigDecimal.ZERO);
            String orderMonth = com.qiming.ai.service.MonthCloseService.monthOf(order.getCreatedAt());
            boolean monthLocked = lockedMonths.containsKey(orderMonth);
            if (!monthLocked) {
                // 未锁月实时计算：毛实收 / 退费 / 净营收
                grossReceived = grossReceived.add(nzMoney(order.getPaid()));
                refunded = refunded.add(orderRefunded);
                received = received.add(orderReceived);
            }
            if (!"REFUNDED".equals(order.getStatus())) {
                // 锁定月的有效订单数走快照，避免实时 + 快照重复计数
                if (!monthLocked) {
                    orderCount++;
                }
                receivable = receivable.add(net);
                unpaid = unpaid.add(net.subtract(orderReceived).max(BigDecimal.ZERO));
                if (nzMoney(order.getDiscount()).compareTo(BigDecimal.ZERO) > 0) {
                    discountTotal = discountTotal.add(nzMoney(order.getDiscount()));
                    promotionOrderCount++;
                }
            }
        }
        // 锁定月直接用当时快照，永不回改
        for (EduMonthClose close : lockedMonths.values()) {
            grossReceived = grossReceived.add(nzMoney(close.getGrossReceived()));
            refunded = refunded.add(nzMoney(close.getRefunded()));
            received = received.add(nzMoney(close.getNetReceived()));
            orderCount += close.getOrderCount() == null ? 0 : close.getOrderCount();
        }
        // 快照与实时校验：锁定月数据稳定，出现差异说明有人绕过了锁定写库，必须告警
        List<String> snapshotWarnings = new ArrayList<>();
        if (!lockedMonths.isEmpty()) {
            Map<String, BigDecimal> realtimeGross = new HashMap<>();
            for (EduOrder order : orders) {
                if ("CANCELLED".equals(order.getStatus())) {
                    continue;
                }
                String month = com.qiming.ai.service.MonthCloseService.monthOf(order.getCreatedAt());
                if (lockedMonths.containsKey(month)) {
                    realtimeGross.merge(month, nzMoney(order.getPaid()), BigDecimal::add);
                }
            }
            for (EduMonthClose close : lockedMonths.values()) {
                BigDecimal realtime = realtimeGross.getOrDefault(close.getMonth(), BigDecimal.ZERO);
                BigDecimal snapshot = nzMoney(close.getGrossReceived());
                if (realtime.subtract(snapshot).abs().compareTo(new BigDecimal("0.01")) > 0) {
                    String message = close.getMonth() + " 锁定月快照与实时数据不一致：快照实收 "
                            + snapshot.toPlainString() + "，实时实收 " + realtime.toPlainString()
                            + "，请财务核对是否有绕过锁定的收款";
                    snapshotWarnings.add(message);
                    log.warn("academic report snapshot mismatch org={} month={} snapshot={} realtime={}",
                            UserContext.orgId(), close.getMonth(), snapshot, realtime);
                }
            }
        }
        BigDecimal businessReceived = received;
        BigDecimal adjustmentTotal = adjustmentRefundTotal.negate();
        List<Map<String, Object>> adjustments = new ArrayList<>();
        for (Map.Entry<String, BigDecimal> entry : adjustmentBySource.entrySet()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("sourceMonth", entry.getKey());
            item.put("amount", entry.getValue().negate());
            adjustments.add(item);
        }
        if ("ADJUSTMENT".equals(mode)) {
            // 只返回调整期明细：本期业务口径置零，避免与正常月报混读
            grossReceived = BigDecimal.ZERO;
            refunded = adjustmentRefundTotal;
            received = adjustmentTotal;
            receivable = BigDecimal.ZERO;
            unpaid = BigDecimal.ZERO;
            orderCount = adjustmentItems.size();
        } else {
            received = businessReceived.add(adjustmentTotal);
            refunded = refunded.add(adjustmentRefundTotal);
        }

        List<Lesson> lessons = lessonMapper.selectList(new LambdaQueryWrapper<Lesson>()
                .eq(Lesson::getOrgId, UserContext.orgId())
                .eq(campus != null, Lesson::getCampusId, campus)
                .between(Lesson::getLessonDate, start, end));
        long finishedLessons = lessons.stream().filter(l -> "FINISHED".equals(l.getStatus())).count();
        Set<Long> lessonIds = lessons.stream().map(Lesson::getId).collect(Collectors.toSet());
        List<Attendance> attendances = lessonIds.isEmpty() ? List.of()
                : attendanceMapper.selectList(new LambdaQueryWrapper<Attendance>().in(Attendance::getLessonId, lessonIds));
        long present = attendances.stream().filter(a -> "PRESENT".equals(a.getStatus())).count();
        long absent = attendances.stream().filter(a -> "ABSENT".equals(a.getStatus())).count();
        long leave = attendances.stream().filter(a -> "LEAVE".equals(a.getStatus())).count();
        long marked = present + absent + leave;
        int attendanceRate = marked == 0 ? 0 : (int) Math.round(present * 100.0 / marked);

        List<LessonHourLog> deductLogs;
        if (scopedStudents != null && scopedStudents.isEmpty()) {
            deductLogs = List.of();
        } else {
            deductLogs = hourLogMapper.selectList(new LambdaQueryWrapper<LessonHourLog>()
                    .eq(LessonHourLog::getOrgId, UserContext.orgId())
                    .eq(LessonHourLog::getType, "DEDUCT")
                    .in(scopedStudents != null, LessonHourLog::getStudentId,
                            scopedStudents == null ? List.of() : scopedStudents));
        }
        long consumed = deductLogs.stream().filter(l -> l.getCreatedAt() != null
                && !l.getCreatedAt().toLocalDate().isBefore(start)
                && !l.getCreatedAt().toLocalDate().isAfter(end)).count();

        Map<Long, SysUser> users = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getOrgId, UserContext.orgId())).stream()
                .collect(Collectors.toMap(SysUser::getId, Function.identity()));
        Map<Long, Long> teacherCount = lessons.stream()
                .filter(l -> l.getTeacherId() != null && "FINISHED".equals(l.getStatus()))
                .collect(Collectors.groupingBy(Lesson::getTeacherId, Collectors.counting()));
        Map<Long, Long> teacherPlanned = lessons.stream()
                .filter(l -> l.getTeacherId() != null)
                .collect(Collectors.groupingBy(Lesson::getTeacherId, Collectors.counting()));
        List<Map<String, Object>> teacherRank = teacherCount.entrySet().stream()
                .sorted((a, b) -> Long.compare(b.getValue(), a.getValue()))
                .map(e -> {
                    SysUser user = users.get(e.getKey());
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("teacherId", e.getKey());
                    item.put("teacherName", user == null ? "老师" : user.getName());
                    item.put("finished", e.getValue());
                    item.put("planned", teacherPlanned.getOrDefault(e.getKey(), 0L));
                    return item;
                }).toList();

        List<Renewal> renewals;
        if (scopedStudents != null && scopedStudents.isEmpty()) {
            renewals = List.of();
        } else {
            renewals = renewalMapper.selectList(new LambdaQueryWrapper<Renewal>()
                    .eq(Renewal::getOrgId, UserContext.orgId())
                    .in(scopedStudents != null, Renewal::getStudentId,
                            scopedStudents == null ? List.of() : scopedStudents)
                    .ge(Renewal::getCreatedAt, start.atStartOfDay())
                    .le(Renewal::getCreatedAt, end.atTime(23, 59, 59)));
        }
        long renewalDone = renewals.stream().filter(r -> "DONE".equals(r.getStatus())).count();
        int renewalRate = renewals.isEmpty() ? 0 : (int) Math.round(renewalDone * 100.0 / renewals.size());

        List<Student> students = studentMapper.selectList(new LambdaQueryWrapper<Student>()
                .eq(Student::getOrgId, UserContext.orgId())
                .eq(campus != null, Student::getCampusId, campus)
                .ne(Student::getStatus, "LOST"));
        // 字段级权限：角色配置 fields.studentPhone=false 时预警名单里的家长手机号同样脱敏；
        // 报表口径再叠加「跨校区看数」：只有本校区范围时手机号一律脱敏
        boolean phoneVisible = permissionService.canSeeField(UserContext.orgId(),
                UserContext.get().role(), PermissionService.FIELD_STUDENT_PHONE)
                && scopeService.canViewAllReports();
        List<Map<String, Object>> warnings = students.stream()
                .map(s -> {
                    int remaining = Math.max(0, nz(s.getTotalLessons()) - nz(s.getUsedLessons()));
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("studentId", s.getId());
                    item.put("studentName", s.getName());
                    item.put("className", classNameOf(s.getClassId()));
                    item.put("remaining", remaining);
                    item.put("parentPhone", phoneVisible ? s.getParentPhone()
                            : PermissionService.maskPhone(s.getParentPhone()));
                    return item;
                })
                .filter(item -> (int) item.get("remaining") <= 5)
                .sorted(Comparator.comparingInt(item -> (int) item.get("remaining")))
                .limit(20).toList();

        Map<String, Object> revenue = new LinkedHashMap<>();
        // 应收、实收、优惠三分：原价 = 应收 + 优惠，优惠单独列示避免被当成收入
        revenue.put("grossAmount", receivable.add(discountTotal).setScale(2, RoundingMode.HALF_UP));
        revenue.put("discount", discountTotal.setScale(2, RoundingMode.HALF_UP));
        revenue.put("promotionOrderCount", promotionOrderCount);
        revenue.put("receivable", receivable.setScale(2, RoundingMode.HALF_UP));
        revenue.put("grossReceived", grossReceived.setScale(2, RoundingMode.HALF_UP));
        revenue.put("received", received.setScale(2, RoundingMode.HALF_UP));
        revenue.put("unpaid", unpaid.setScale(2, RoundingMode.HALF_UP));
        revenue.put("refunded", refunded.setScale(2, RoundingMode.HALF_UP));
        revenue.put("orderCount", orderCount);
        // 三行展示：本期业务 / 调整（原 X 月）/ 合计；调整期不混进本期业务净营收
        revenue.put("businessReceived", businessReceived.setScale(2, RoundingMode.HALF_UP));
        revenue.put("adjustmentTotal", adjustmentTotal.setScale(2, RoundingMode.HALF_UP));
        revenue.put("adjustments", adjustments);
        revenue.put("adjustmentItems", adjustmentItems);
        revenue.put("lockedMonths", new ArrayList<>(lockedMonths.keySet()));
        revenue.put("entryMode", mode);
        // 有效订单与全部订单分开返回：报表按有效口径统计，订单页展示全部，
        // 两个数字不一致时必须能解释清楚（差取消 / 整单退费）
        revenue.put("totalOrderCount", orders.size());

        Map<String, Object> teaching = new LinkedHashMap<>();
        teaching.put("lessonTotal", lessons.size());
        teaching.put("lessonFinished", finishedLessons);
        teaching.put("consumed", consumed);
        teaching.put("present", present);
        teaching.put("absent", absent);
        teaching.put("leave", leave);
        teaching.put("attendanceRate", attendanceRate);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("from", start.toString());
        result.put("to", end.toString());
        result.put("entryMode", mode);
        result.put("revenue", revenue);
        result.put("teaching", teaching);
        result.put("teacherRank", teacherRank);
        result.put("renewal", Map.of("total", renewals.size(), "done", renewalDone, "rate", renewalRate));
        result.put("warnings", warnings);
        result.put("snapshotWarnings", snapshotWarnings);
        return Result.ok(result);
    }

    // ==================== 公共小工具 ====================

    private String classNameOf(Long classId) {
        if (classId == null) {
            return "";
        }
        EduClass clazz = classMapper.selectById(classId);
        return clazz == null ? "" : clazz.getName();
    }

    /**
     * 家长端考勤字段：到校 / 签退时间与拍照点名的照片，未点名时返回空值不影响展示
     */
    private void putAttendanceView(Map<String, Object> item, Attendance record) {
        item.put("attendanceStatus", record == null ? null : record.getStatus());
        item.put("checkInTime", record == null ? null : record.getCheckInTime());
        item.put("checkOutTime", record == null ? null : record.getCheckOutTime());
        item.put("photoUrl", record == null ? null : record.getPhotoKey());
    }

    private Student requireStudent(Long id) {
        Student student = studentMapper.selectById(id);
        if (student == null || !Objects.equals(student.getOrgId(), UserContext.orgId())) {
            throw new BizException("学员不存在");
        }
        if (!scopeService.canAccessStudent(student)) {
            throw new BizException(403, "该学员不在你负责的班级");
        }
        return student;
    }

    private void requireManager(String action) {
        if (actionPermissionService.passThroughLegacy()) {
            return;
        }
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin()) {
            throw actionPermissionService.legacyDenied(action);
        }
    }

    private static int nz(Integer value) {
        return value == null ? 0 : value;
    }

    private static BigDecimal nzMoney(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    private static LocalDate parseDate(String text, LocalDate fallback) {
        if (text == null || text.isBlank()) {
            return fallback;
        }
        try {
            return LocalDate.parse(text.trim());
        } catch (Exception e) {
            // 日期非法不能静默忽略：否则会返回全量数据，看起来像筛选没生效
            throw new BizException(400, "日期格式不正确，应为 yyyy-MM-dd");
        }
    }
}
