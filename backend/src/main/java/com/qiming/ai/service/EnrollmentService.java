package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.Course;
import com.qiming.ai.entity.EduClass;
import com.qiming.ai.entity.EduOrder;
import com.qiming.ai.entity.EduPayment;
import com.qiming.ai.entity.HourPackage;
import com.qiming.ai.entity.LessonHourLog;
import com.qiming.ai.entity.Renewal;
import com.qiming.ai.entity.Student;
import com.qiming.ai.mapper.CourseMapper;
import com.qiming.ai.mapper.EduClassMapper;
import com.qiming.ai.mapper.EduOrderMapper;
import com.qiming.ai.mapper.EduPaymentMapper;
import com.qiming.ai.mapper.HourPackageMapper;
import com.qiming.ai.mapper.LessonHourLogMapper;
import com.qiming.ai.mapper.RenewalMapper;
import com.qiming.ai.mapper.StudentMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;

/**
 * 报名收费闭环：开单 → 收款 → 发课时，签约与续费共用同一套规则
 * <p>
 * 规则：订单未收清只生成待激活课包，不增加学员课时；收清后发放课时并顺延到期日。
 */
@Service
@RequiredArgsConstructor
public class EnrollmentService {

    private final StudentMapper studentMapper;
    private final LessonHourLogMapper hourLogMapper;
    private final EduOrderMapper orderMapper;
    private final EduPaymentMapper paymentMapper;
    private final HourPackageMapper packageMapper;
    private final RenewalMapper renewalMapper;
    private final CourseMapper courseMapper;
    private final EduClassMapper classMapper;
    private final StudentPlacementService placementService;
    private final TodoService todoService;
    private final PromotionService promotionService;

    /** 待补录金额待办：0 元 / 未收款订单必须有人把金额与实收补进来，待办类型单列，不和待分班待办混在一起 */
    public static final String AMOUNT_PENDING_TYPE = "ORDER_AMOUNT_PENDING";

    public record OrderDraft(Long studentId, Long courseId, String courseName, String type, Integer lessons,
                             BigDecimal amount, BigDecimal discount, BigDecimal paid, String payMethod,
                             String remark, Long salesId, Long promotionId) {

        /** 试听转化、线索转化等场景不选优惠方案，沿用原来的 11 个参数 */
        public OrderDraft(Long studentId, Long courseId, String courseName, String type, Integer lessons,
                          BigDecimal amount, BigDecimal discount, BigDecimal paid, String payMethod,
                          String remark, Long salesId) {
            this(studentId, courseId, courseName, type, lessons, amount, discount, paid,
                    payMethod, remark, salesId, null);
        }
    }

    public static BigDecimal nz(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    public static int nz(Integer value) {
        return value == null ? 0 : value;
    }

    public static String nextOrderNo() {
        String time = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyMMddHHmmss"));
        int random = 100 + new Random().nextInt(900);
        return "QM" + time + random;
    }

    public static String orderStatus(EduOrder order) {
        BigDecimal net = nz(order.getAmount()).subtract(nz(order.getDiscount()));
        BigDecimal paid = nz(order.getPaid());
        String mode = order.getPricingMode();
        // 0 元单不再直接按已结清处理：未定价必须先补录，赠课必须先审批，减免才可直接结清
        if ("PENDING_PRICING".equals(mode)) {
            return "PENDING_PRICING";
        }
        if ("GIFT".equals(mode)) {
            return order.getGiftApprovedAt() == null ? "PENDING_GIFT" : "PAID";
        }
        if ("WAIVER".equals(mode) || "DISCOUNT".equals(mode)) {
            return "PAID";
        }
        if (net.compareTo(BigDecimal.ZERO) <= 0) {
            // 没有定价方式的 0 元单默认进入待补录，禁止静默置为已支付
            return "PENDING_PRICING";
        }
        if (paid.compareTo(BigDecimal.ZERO) <= 0) {
            return "UNPAID";
        }
        return paid.compareTo(net) >= 0 ? "PAID" : "PARTIAL";
    }

    /**
     * 统一开单入口：写订单，并按收款情况决定立即发课时还是生成待激活课包
     * <p>
     * 选了优惠方案时：优惠金额按方案算，不再叠加手工优惠；一张订单只用一条优惠，
     * 使用明细写入 edu_promotion_apply 供订单详情与报表追溯。
     */
    @Transactional
    public EduOrder createOrder(OrderDraft draft, boolean grantWhenPaid) {
        Student student = requireStudent(draft.studentId());
        int lessons = draft.lessons() == null ? 0 : Math.max(0, draft.lessons());
        BigDecimal amount = nz(draft.amount());
        BigDecimal discount = nz(draft.discount());
        PromotionService.Applied applied = null;
        if (draft.promotionId() != null) {
            if (discount.compareTo(BigDecimal.ZERO) > 0) {
                throw new BizException("已选择优惠方案，不能再叠加手工优惠");
            }
            applied = promotionService.resolve(UserContext.orgId(), draft.promotionId(), amount,
                    LocalDate.now(), student.getId());
            discount = nz(applied.discountAmount());
        }
        BigDecimal net = amount.subtract(discount);
        if (net.compareTo(BigDecimal.ZERO) < 0) {
            throw new BizException("应收金额不能为负");
        }
        BigDecimal paid = nz(draft.paid()).max(BigDecimal.ZERO).min(net);

        EduOrder order = new EduOrder();
        order.setOrgId(UserContext.orgId());
        order.setCampusId(student.getCampusId());
        order.setOrderNo(nextOrderNo());
        order.setStudentId(student.getId());
        order.setType(draft.type() == null || draft.type().isBlank() ? "ENROLL" : draft.type());
        order.setLessons(lessons);
        order.setAmount(amount);
        order.setDiscount(discount);
        order.setPaid(paid);
        order.setPayMethod(draft.payMethod());
        order.setRemark(draft.remark());
        order.setSalesId(draft.salesId() == null ? UserContext.userId() : draft.salesId());
        order.setCreatedAt(LocalDateTime.now());
        resolveCourse(order, student, draft.courseId(), draft.courseName());
        // 0 元单三选一：开单时未指定赠课 / 减免的，一律进入待补录，课时冻结、不计应收；
        // 赠课必须走审批，减免必须显式操作，不能再出现「金额 0 直接 PAID」
        if (net.compareTo(BigDecimal.ZERO) <= 0) {
            order.setPricingMode("PENDING_PRICING");
        } else {
            order.setPricingMode("NORMAL");
        }
        order.setStatus(orderStatus(order));
        if (paid.compareTo(BigDecimal.ZERO) > 0) {
            order.setPaidAt(LocalDateTime.now());
        }
        orderMapper.insert(order);
        // 开单时填的实收同样要落一条支付单：大屏、退费与对账都按 edu_payment 统计，
        // 只写订单的 paid 会让「订单有实收、支付流水没有」的差额一直存在
        if (paid.compareTo(BigDecimal.ZERO) > 0) {
            EduPayment payment = new EduPayment();
            payment.setOrgId(order.getOrgId());
            payment.setOrderId(order.getId());
            payment.setStudentId(order.getStudentId());
            payment.setChannel("OFFLINE");
            payment.setAmount(paid);
            payment.setStatus("PAID");
            // 订单号唯一，用它拼支付单号，重复提交也不会撞 uk_payment_out_trade_no
            payment.setOutTradeNo("PAY" + order.getOrderNo());
            payment.setPayType(draft.payMethod() == null || draft.payMethod().isBlank() ? "OFFLINE" : draft.payMethod());
            payment.setRemark("开单收款");
            payment.setPaidAt(order.getPaidAt() == null ? LocalDateTime.now() : order.getPaidAt());
            payment.setCreatedAt(LocalDateTime.now());
            payment.setUpdatedAt(LocalDateTime.now());
            paymentMapper.insert(payment);
        }
        // 订单落库后补一条优惠使用记录，订单详情与报表据此拆分优惠口径
        promotionService.recordApply(order, applied);

        if (grantWhenPaid && lessons > 0) {
            if (paid.compareTo(net) >= 0 && net.compareTo(BigDecimal.ZERO) > 0) {
                grantHours(order, student, lessons);
            } else {
                // 待补录 / 待审批的 0 元单先建冻结课包，补录或赠课审批通过后才可用
                createPackageForOrder(order, student, lessons, "PENDING");
            }
        } else if (net.compareTo(BigDecimal.ZERO) <= 0 && lessons > 0) {
            // 0 元单课时冻结，不允许在定价 / 审批前发放
            createPackageForOrder(order, student, lessons, "PENDING");
        }
        if (paid.compareTo(BigDecimal.ZERO) > 0) {
            // 收款到账（报名 / 续费开单）：通知班主任安排入班排课，还没分班的转成待分班待办
            placementService.notifyPaid(student, UserContext.userId());
        }
        // 只有「应收大于 0 且未收清」才生成补录待办；0 元报名已完成，不再打扰校方
        if (net.compareTo(BigDecimal.ZERO) > 0 && paid.compareTo(net) < 0) {
            ensureAmountPendingTodo(order, student);
        }
        return order;
    }

    /**
     * 待补录金额待办：同一学员只保留一条，补录收款到齐后在 activateOrderIfPaid 里关闭
     */
    public void ensureAmountPendingTodo(EduOrder order, Student student) {
        if (order == null || student == null) {
            return;
        }
        Long assignee = order.getSalesId() != null ? order.getSalesId() : UserContext.userId();
        int lessons = nz(order.getLessons());
        todoService.createIfAbsent(order.getOrgId(), student.getCampusId(), AMOUNT_PENDING_TYPE,
                "待补录金额：" + student.getName(),
                "订单 " + order.getOrderNo() + "（" + lessons + " 课时）的转化金额 / 实收为 0，"
                        + "请到「收费单」补录金额并登记收款，收清后系统会自动发放课时并关闭本待办。",
                "STUDENT", student.getId(), assignee, LocalDateTime.now().plusDays(1));
    }

    private void resolveCourse(EduOrder order, Student student, Long courseId, String courseName) {
        if (courseId != null) {
            Course course = courseMapper.selectById(courseId);
            if (course != null && Objects.equals(course.getOrgId(), UserContext.orgId())) {
                order.setCourseId(course.getId());
                order.setCourseName(course.getName());
                return;
            }
        }
        if (courseName != null && !courseName.isBlank()) {
            order.setCourseName(courseName);
        }
        EduClass clazz = student.getClassId() == null ? null : classMapper.selectById(student.getClassId());
        if (clazz != null) {
            order.setCourseId(clazz.getCourseId());
            if (order.getCourseName() == null || order.getCourseName().isBlank()) {
                order.setCourseName(clazz.getCourseName());
            }
        }
    }

    /**
     * 收款到账后发课时：写入课时余额、延长有效期并激活课包
     */
    @Transactional
    public void grantHours(EduOrder order, Student student, int lessons) {
        grantHoursOnly(order, student, lessons);
        HourPackage pkg = createPackageForOrder(order, student, lessons, "ACTIVE");
        // 新发的课时先抵扣历史欠课时，欠账不会一直挂着
        offsetOwedLessons(student, lessons, pkg);
    }

    /**
     * 续费发课时抵扣历史欠课时：欠课时是「已经上过但没课时可扣」的部分，
     * 新发的课时先把它补平，账面可用只增加「新课时 - 抵扣课时」，课包同步扣掉同样节数。
     */
    @Transactional
    public int offsetOwedLessons(Student student, int grantHours, HourPackage pkg) {
        if (student == null) {
            return 0;
        }
        int owed = nz(student.getOwedLessons());
        if (owed <= 0 || grantHours <= 0) {
            return 0;
        }
        int offset = Math.min(owed, grantHours);
        student.setOwedLessons(owed - offset);
        student.setUsedLessons(Math.min(nz(student.getTotalLessons()), nz(student.getUsedLessons()) + offset));
        studentMapper.updateById(student);

        if (pkg != null) {
            int pkgTotal = nz(pkg.getTotalHours());
            int pkgUsed = Math.min(pkgTotal, nz(pkg.getUsedHours()) + offset);
            pkg.setUsedHours(pkgUsed);
            if (pkgTotal > 0 && pkgUsed >= pkgTotal) {
                pkg.setStatus("EXHAUSTED");
            }
            packageMapper.updateById(pkg);
        }

        LessonHourLog log = new LessonHourLog();
        log.setOrgId(UserContext.orgId());
        log.setStudentId(student.getId());
        log.setPackageId(pkg == null ? null : pkg.getId());
        log.setType("ADJUST");
        log.setHours(-offset);
        log.setBalanceAfter(Math.max(0, nz(student.getTotalLessons()) - nz(student.getUsedLessons())));
        log.setRemark("抵扣历史欠课时 " + offset + " 节");
        log.setOperatorId(UserContext.userId());
        log.setCreatedAt(LocalDateTime.now());
        hourLogMapper.insert(log);
        return offset;
    }

    /**
     * 只发放课时与顺延有效期，不新建课包（用于激活已有待激活课包）
     */
    private void grantHoursOnly(EduOrder order, Student student, int lessons) {
        applyHours(student, order.getId(), lessons, hourLogType(order),
                "订单 " + order.getOrderNo() + " 收款 " + lessons + " 课时", null, "ORDER", order.getId());
        LocalDate base = student.getEnrollEndDate() != null
                && student.getEnrollEndDate().isAfter(LocalDate.now())
                ? student.getEnrollEndDate() : LocalDate.now();
        student.setEnrollEndDate(base.plusDays(lessons >= 48 ? 180 : 90));
        student.setStatus("ACTIVE");
        studentMapper.updateById(student);
    }

    /**
     * 课时流水类型：0 元订单按赠课处理，其余按订单类型区分报名 / 续费 / 零售
     */
    private String hourLogType(EduOrder order) {
        BigDecimal net = nz(order.getAmount()).subtract(nz(order.getDiscount()));
        if (net.compareTo(BigDecimal.ZERO) <= 0) {
            return "GRANT";
        }
        String type = order.getType();
        if ("RENEW".equals(type) || "RETAIL".equals(type)) {
            return type;
        }
        return "ENROLL";
    }

    /**
     * 订单收清后激活待发课包；老订单或试听补录单没有课包时补建
     */
    @Transactional
    public void activateOrderIfPaid(EduOrder order) {
        BigDecimal net = nz(order.getAmount()).subtract(nz(order.getDiscount()));
        Student student = studentMapper.selectById(order.getStudentId());
        if (student != null && nz(order.getPaid()).compareTo(BigDecimal.ZERO) > 0) {
            // 补录收款到账：已有班级就通知班主任入班排课，仍未分班则生成待分班待办
            placementService.notifyPaid(student, UserContext.userId());
        }
        if (nz(order.getPaid()).compareTo(net) < 0) {
            return;
        }
        // 补录收款到齐：收掉该学员的「待补录金额」待办，待办列表里不会挂着已经收完的单
        if (nz(order.getPaid()).compareTo(BigDecimal.ZERO) > 0) {
            todoService.closePendingByRef(order.getOrgId(), AMOUNT_PENDING_TYPE, "STUDENT",
                    order.getStudentId(), UserContext.userId());
        }
        // 订单备注同步收款结果：收清后不能再留「未收款，请补录金额与课时」
        String remark = order.getRemark();
        if (remark != null && remark.contains("未收款") && remark.contains("请补录")) {
            order.setRemark("试听转化自动生成，已收清");
            orderMapper.updateById(order);
        }
        List<HourPackage> packages = packageMapper.selectList(new LambdaQueryWrapper<HourPackage>()
                .eq(HourPackage::getOrgId, UserContext.orgId())
                .eq(HourPackage::getOrderId, order.getId())
                .orderByDesc(HourPackage::getId));
        HourPackage pending = packages.stream().filter(p -> "PENDING".equals(p.getStatus()))
                .findFirst().orElse(null);
        boolean granted = packages.stream()
                .anyMatch(p -> !"PENDING".equals(p.getStatus()) && !"REFUNDED".equals(p.getStatus()));
        if (student == null) {
            return;
        }
        int lessons = nz(order.getLessons());
        if (pending != null) {
            // 已有待激活课包：只发课时并激活它，不再重复建包
            grantHoursOnly(order, student, lessons);
            pending.setStatus("ACTIVE");
            pending.setExpireDate(student.getEnrollEndDate());
            packageMapper.updateById(pending);
            offsetOwedLessons(student, lessons, pending);
        } else if (!granted && lessons > 0) {
            grantHours(order, student, lessons);
        }
        Renewal renewal = renewalMapper.selectOne(new LambdaQueryWrapper<Renewal>()
                .eq(Renewal::getOrgId, UserContext.orgId())
                .eq(Renewal::getOrderId, order.getId()).last("limit 1"));
        if (renewal == null) {
            // 续报收款不一定挂在任务的原关联订单上（换单、补录、商城下单都会新建订单），
            // 收清后按学员兜底关闭未完成的续费任务，避免课时已到账但任务一直停在「已联系」
            renewal = renewalMapper.selectOne(new LambdaQueryWrapper<Renewal>()
                    .eq(Renewal::getOrgId, UserContext.orgId())
                    .eq(Renewal::getStudentId, order.getStudentId())
                    .notIn(Renewal::getStatus, List.of("DONE", "IGNORED"))
                    .orderByDesc(Renewal::getId).last("limit 1"));
        }
        if (renewal != null) {
            renewal.setStatus("DONE");
            renewal.setDoneLessons(lessons);
            renewal.setDueDate(LocalDate.now());
            renewalMapper.updateById(renewal);
        }
        // 实收已到应收：订单状态同步为已收清，避免续费列表出现「待收 ￥0.00」这种自相矛盾的组合
        if (!"REFUNDED".equals(order.getStatus()) && !"CANCELLED".equals(order.getStatus())
                && nz(order.getPaid()).compareTo(net) >= 0 && !"PAID".equals(order.getStatus())) {
            order.setStatus("PAID");
            orderMapper.updateById(order);
        }
    }

    /**
     * 开单即生成课包，后续消课优先扣课包，家长端可看到每一包的剩余与有效期
     */
    public HourPackage createPackageForOrder(EduOrder order, Student student, int lessons, String status) {
        HourPackage pkg = new HourPackage();
        pkg.setOrgId(UserContext.orgId());
        pkg.setStudentId(student.getId());
        pkg.setCourseId(order.getCourseId());
        pkg.setName((order.getCourseName() == null || order.getCourseName().isBlank()
                ? "报名课包" : order.getCourseName() + " 课包") + " " + lessons + " 课时");
        pkg.setTotalHours(lessons);
        pkg.setUsedHours(0);
        pkg.setExpireDate(student.getEnrollEndDate());
        pkg.setStatus(status);
        pkg.setOrderId(order.getId());
        pkg.setCreatedAt(LocalDateTime.now());
        packageMapper.insert(pkg);
        return pkg;
    }

    /**
     * 取消未收款订单：家长自助取消与后台作废共用。
     * 规则：已有实收只能走退费；取消后回收未使用课时、释放班级名额、关闭待办，不做物理删除。
     */
    @Transactional
    public Map<String, Object> cancelUnpaidOrder(EduOrder order, Long actorId) {
        if (order == null) {
            throw new BizException(404, "订单不存在");
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", order.getId());
        result.put("orderNo", order.getOrderNo());
        if ("CANCELLED".equals(order.getStatus())) {
            result.put("status", order.getStatus());
            result.put("cancelled", true);
            result.put("alreadyCancelled", true);
            result.put("revokedLessons", 0);
            return result;
        }
        if ("REFUNDED".equals(order.getStatus())) {
            throw new BizException("已退费订单不能取消");
        }
        if (nz(order.getPaid()).compareTo(BigDecimal.ZERO) > 0) {
            throw new BizException("该订单已有实收金额，请走退费流程，不能直接取消");
        }
        String cancelRemark = order.getRemark();
        if (cancelRemark != null && (cancelRemark.contains("请补录") || cancelRemark.contains("未收款"))) {
            cancelRemark = "报名已取消，无需补录金额与课时";
        }
        // 状态条件更新：支付回调可能刚把订单改成 PAID 并写入 paid，这里不能把订单覆盖回 CANCELLED
        int cancelledRows = orderMapper.update(null,
                new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<EduOrder>()
                        .eq(EduOrder::getId, order.getId())
                        .eq(EduOrder::getOrgId, order.getOrgId())
                        .eq(EduOrder::getPaid, BigDecimal.ZERO)
                        .notIn(EduOrder::getStatus, List.of("PAID", "CANCELLED", "REFUNDED"))
                        .set(EduOrder::getStatus, "CANCELLED")
                        .set(EduOrder::getRemark, cancelRemark));
        if (cancelledRows == 0) {
            EduOrder fresh = orderMapper.selectById(order.getId());
            if (fresh != null && nz(fresh.getPaid()).compareTo(BigDecimal.ZERO) > 0) {
                throw new BizException("该订单已收款，不能取消");
            }
            result.put("status", fresh == null ? order.getStatus() : fresh.getStatus());
            result.put("cancelled", true);
            result.put("alreadyCancelled", true);
            result.put("revokedLessons", 0);
            return result;
        }
        order.setStatus("CANCELLED");
        order.setRemark(cancelRemark);
        // 回收本单已发的未使用课时（赠课单开单即发课时，取消后不能继续挂在学员账户上）
        List<HourPackage> packages = packageMapper.selectList(new LambdaQueryWrapper<HourPackage>()
                .eq(HourPackage::getOrgId, order.getOrgId())
                .eq(HourPackage::getOrderId, order.getId()));
        int usedHours = packages.stream()
                .mapToInt(p -> p.getUsedHours() == null ? 0 : p.getUsedHours()).sum();
        if (usedHours > 0) {
            throw new BizException("该订单已消耗 " + usedHours + " 课时，不能自助取消，请联系校区走退费");
        }
        int unused = packages.stream()
                .filter(p -> !"REFUNDED".equals(p.getStatus()))
                .mapToInt(p -> Math.max(0, (p.getTotalHours() == null ? 0 : p.getTotalHours())
                        - (p.getUsedHours() == null ? 0 : p.getUsedHours()))).sum();
        if (!packages.isEmpty()) {
            packageMapper.delete(new LambdaQueryWrapper<HourPackage>()
                    .eq(HourPackage::getOrgId, order.getOrgId())
                    .eq(HourPackage::getOrderId, order.getId()));
        }
        Student student = order.getStudentId() == null ? null : studentMapper.selectById(order.getStudentId());
        if (unused > 0 && student != null) {
            applyHours(student, order.getId(), -unused, "CANCEL",
                    "取消报名回收未使用课时 " + unused + " 节（订单 " + order.getOrderNo() + "）", null,
                    "ORDER", order.getId());
        }
        // 释放班级名额：网报下单时学员已临时入班，取消后要退出班级并刷新人数
        boolean released = false;
        Long classId = classIdFromRemark(order.getRemark());
        if (student != null && classId != null && Objects.equals(student.getClassId(), classId)
                && !hasOtherActiveOrder(order, classId)) {
            studentMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<Student>()
                    .eq(Student::getId, student.getId())
                    .set(Student::getClassId, null));
            EduClass clazz = classMapper.selectById(classId);
            if (clazz != null) {
                Long count = studentMapper.selectCount(new LambdaQueryWrapper<Student>()
                        .eq(Student::getOrgId, order.getOrgId())
                        .eq(Student::getClassId, classId)
                        .eq(Student::getStatus, "ACTIVE"));
                clazz.setStudentCount(count == null ? 0 : count.intValue());
                classMapper.updateById(clazz);
            }
            placementService.closePendingClassTodo(student.getId());
            released = true;
        }
        if (order.getStudentId() != null) {
            todoService.closePendingByRef(order.getOrgId(), AMOUNT_PENDING_TYPE, "STUDENT",
                    order.getStudentId(), actorId == null ? UserContext.userId() : actorId);
        }
        result.put("status", order.getStatus());
        result.put("cancelled", true);
        result.put("revokedLessons", unused);
        result.put("releasedClassSlot", released);
        return result;
    }

    /** 订单备注里的班级标记：#c12# */
    private Long classIdFromRemark(String remark) {
        if (remark == null) {
            return null;
        }
        java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("#c(\\d+)#").matcher(remark);
        return matcher.find() ? Long.valueOf(matcher.group(1)) : null;
    }

    /** 同一学员是否还有其它有效订单占用同一个班级名额 */
    private boolean hasOtherActiveOrder(EduOrder order, Long classId) {
        Long count = orderMapper.selectCount(new LambdaQueryWrapper<EduOrder>()
                .eq(EduOrder::getOrgId, order.getOrgId())
                .eq(EduOrder::getStudentId, order.getStudentId())
                .ne(EduOrder::getId, order.getId())
                .notIn(EduOrder::getStatus, List.of("CANCELLED", "REFUNDED"))
                .like(EduOrder::getRemark, "#c" + classId + "#"));
        return count != null && count > 0;
    }

    /**
     * 统一的课时变更入口：同步 edu_student 余额并写入流水
     */
    public void applyHours(Student student, int delta, String type, String remark, Long lessonId) {
        applyHours(student, null, delta, type, remark, lessonId, null, null);
    }

    /**
     * 带订单与来源的课时流水：历史赠课补发写 order_id + ref_type=GIFT_LEDGER，
     * 后续按订单核对「已发放课时」时可直接按流水汇总，不依赖课包总量。
     */
    public void applyHours(Student student, Long orderId, int delta, String type, String remark,
                           Long lessonId, String refType, Long refId) {
        int total = Math.max(0, nz(student.getTotalLessons()) + delta);
        int used = nz(student.getUsedLessons());
        if (total - used < 0) {
            used = total;
        }
        student.setTotalLessons(total);
        student.setUsedLessons(used);
        studentMapper.updateById(student);

        LessonHourLog log = new LessonHourLog();
        log.setOrgId(UserContext.orgId());
        log.setStudentId(student.getId());
        log.setLessonId(lessonId);
        log.setOrderId(orderId);
        log.setRefType(refType);
        log.setRefId(refId);
        log.setType(type);
        log.setHours(delta);
        log.setBalanceAfter(Math.max(0, total - used));
        log.setRemark(remark);
        log.setOperatorId(UserContext.userId());
        log.setCreatedAt(LocalDateTime.now());
        hourLogMapper.insert(log);
    }

    /**
     * 赠课撤销回收课时：负向写课时流水（GIFT_REVOKE），课包总量同步扣减，归零置 EXHAUSTED
     */
    @Transactional
    public void revokeGiftHours(EduOrder order, int lessons, String reason) {
        revokeGrantedHours(order, lessons, "GIFT_REVOKE", reason);
    }

    /**
     * 回收订单已发课时（赠课撤销 / 对账冲正共用）：
     * 负向写课时流水、课包总量同步扣减，归零置 EXHAUSTED。调用方负责判断是否已整单退费。
     */
    @Transactional
    public void revokeGrantedHours(EduOrder order, int lessons, String logType, String reason) {
        if (lessons <= 0) {
            throw new BizException(400, "撤销课时必须大于 0");
        }
        Student student = order.getStudentId() == null ? null : studentMapper.selectById(order.getStudentId());
        if (student == null) {
            throw new BizException("学员不存在，无法回收课时");
        }
        applyHours(student, order.getId(), -lessons, logType,
                "回收 " + lessons + " 课时（订单 " + order.getOrderNo() + "）"
                        + (reason == null || reason.isBlank() ? "" : "：" + reason), null,
                "ORDER", order.getId());
        HourPackage pkg = packageMapper.selectOne(new LambdaQueryWrapper<HourPackage>()
                .eq(HourPackage::getOrgId, UserContext.orgId())
                .eq(HourPackage::getOrderId, order.getId())
                .orderByDesc(HourPackage::getId).last("limit 1"));
        if (pkg != null) {
            int used = nz(pkg.getUsedHours());
            int total = Math.max(used, nz(pkg.getTotalHours()) - lessons);
            pkg.setTotalHours(total);
            if (total <= 0 || used >= total) {
                pkg.setStatus("EXHAUSTED");
            }
            packageMapper.updateById(pkg);
        }
    }

    /**
     * 退费试算：按「课时均价 × 剩余课时」给出建议退款金额，不超过实收
     */
    public Map<String, Object> refundQuote(EduOrder order) {
        Student student = studentMapper.selectById(order.getStudentId());
        HourPackage pkg = packageMapper.selectOne(new LambdaQueryWrapper<HourPackage>()
                .eq(HourPackage::getOrgId, UserContext.orgId())
                .eq(HourPackage::getOrderId, order.getId())
                .orderByDesc(HourPackage::getId).last("limit 1"));
        int lessons = nz(order.getLessons());
        BigDecimal net = nz(order.getAmount()).subtract(nz(order.getDiscount()));
        BigDecimal paid = nz(order.getPaid());
        BigDecimal unit = lessons > 0 && net.compareTo(BigDecimal.ZERO) > 0
                ? net.divide(BigDecimal.valueOf(lessons), 2, RoundingMode.HALF_UP)
                : BigDecimal.ZERO;
        boolean granted = pkg != null && !"PENDING".equals(pkg.getStatus())
                && !"REFUNDED".equals(pkg.getStatus());
        int pkgTotal = pkg == null ? lessons : nz(pkg.getTotalHours());
        int pkgUsed = pkg == null ? 0 : nz(pkg.getUsedHours());
        int refundableLessons = granted ? Math.max(0, pkgTotal - pkgUsed) : lessons;
        BigDecimal suggested = granted
                ? unit.multiply(BigDecimal.valueOf(refundableLessons))
                : paid;
        suggested = suggested.min(paid).max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
        if (granted && suggested.compareTo(paid) > 0) {
            suggested = paid;
        }

        Map<String, Object> view = new LinkedHashMap<>();
        view.put("orderId", order.getId());
        view.put("orderNo", order.getOrderNo());
        view.put("studentId", order.getStudentId());
        view.put("studentName", student == null ? "" : student.getName());
        view.put("orderStatus", order.getStatus());
        view.put("lessons", lessons);
        view.put("netAmount", net);
        view.put("paid", paid);
        view.put("unitPrice", unit);
        view.put("granted", granted);
        view.put("pkgTotal", pkgTotal);
        view.put("pkgUsed", pkgUsed);
        view.put("remainingLessons", refundableLessons);
        view.put("suggestedAmount", suggested);
        if (!granted) {
            view.put("hint", paid.compareTo(BigDecimal.ZERO) > 0
                    ? "课时尚未发放（未收清），退款不扣课时，只退已收金额"
                    : "该订单未收款，可直接作废，无需退款");
        } else {
            view.put("hint", "按课时均价 " + unit + " 元 × 剩余 " + refundableLessons
                    + " 课时试算，可手动调整，退款金额不得超过实收");
        }
        return view;
    }

    /**
     * 可退课时上限：已发放课包按「total − used」算剩余，未发放（PENDING/REFUNDED）视为 0；
     * 没有课包的历史订单回落到订单课时。审批与试算共用同一口径，避免把已消课时再退一次。
     */
    public int refundableLessons(EduOrder order) {
        if (order == null) {
            return 0;
        }
        HourPackage pkg = packageMapper.selectOne(new LambdaQueryWrapper<HourPackage>()
                .eq(HourPackage::getOrgId, UserContext.orgId())
                .eq(HourPackage::getOrderId, order.getId())
                .orderByDesc(HourPackage::getId).last("limit 1"));
        if (pkg == null) {
            return Math.max(0, nz(order.getLessons()));
        }
        if ("PENDING".equals(pkg.getStatus()) || "REFUNDED".equals(pkg.getStatus())) {
            return 0;
        }
        return Math.max(0, nz(pkg.getTotalHours()) - nz(pkg.getUsedHours()));
    }

    /**
     * 执行退费：扣回课时、作废课包与订单，并把关联的续费任务退回待跟进
     */
    @Transactional
    public void executeRefund(EduOrder order, int refundLessons, BigDecimal refundAmount,
                              BigDecimal cumulativeRefunded, String reason) {
        // 兜底：退款金额 / 课时为负会反向冲减退款额、反向加课时，任何调用方都不允许
        if (nz(refundAmount).compareTo(BigDecimal.ZERO) < 0 || refundLessons < 0) {
            throw new BizException(400, "退款金额与退费课时不能为负");
        }
        HourPackage pkg = packageMapper.selectOne(new LambdaQueryWrapper<HourPackage>()
                .eq(HourPackage::getOrgId, UserContext.orgId())
                .eq(HourPackage::getOrderId, order.getId())
                .orderByDesc(HourPackage::getId).last("limit 1"));
        // 已实收的订单一定发过课时（部分历史课包没有回填 orderId），不能只靠课包是否存在判断
        boolean granted = nz(order.getPaid()).compareTo(BigDecimal.ZERO) > 0
                || (pkg != null && !"PENDING".equals(pkg.getStatus())
                && !"REFUNDED".equals(pkg.getStatus()));
        int pkgTotal = pkg == null ? nz(order.getLessons()) : nz(pkg.getTotalHours());
        int pkgUsed = pkg == null ? 0 : nz(pkg.getUsedHours());
        int originalRemaining = Math.max(0, pkgTotal - pkgUsed);
        BigDecimal paid = nz(order.getPaid());
        // 累计已退金额以订单上的 refunded 为准（审批时已原子累加），参数仅作兜底
        BigDecimal totalRefunded = nz(order.getRefunded()).max(nz(cumulativeRefunded));
        // 全额退费只看「累计退款金额是否覆盖全部实收」：退 200 / 实收 1000 属于部分退费，
        // 不能因为退的课时碰巧等于剩余课时就把整单置为已退费，否则剩余 800 会从账上消失
        boolean fullRefund = paid.compareTo(BigDecimal.ZERO) > 0
                ? totalRefunded.compareTo(paid) >= 0
                // 0 元单没有金额可对：退完全部剩余课时才算整单退
                : refundLessons > 0 && refundLessons >= originalRemaining;
        // 部分退费按入参课时扣减，但不能扣超过剩余课时；整单退才把剩余课时一次退完
        int lessonsToRevoke = fullRefund ? originalRemaining
                : Math.min(Math.max(refundLessons, 0), originalRemaining);
        if (fullRefund) {
            order.setStatus("REFUNDED");
        }
        // 订单课时随退费递减：订单详情、合同与课包读到的是同一份剩余课时
        order.setLessons(Math.max(0, nz(order.getLessons()) - lessonsToRevoke));
        // 退费后不能再保留「未收款，请补录金额与课时」这类收款提示，
        // 否则同一条备注里会同时出现「请补录」和「退费退款」，前后矛盾
        String originRemark = order.getRemark();
        if (originRemark != null && (originRemark.contains("请补录") || originRemark.contains("未收款"))) {
            originRemark = fullRefund ? "报名已退费，收款与补录流程已关闭" : "订单部分退费，剩余课时继续有效";
        }
        order.setRemark(appendRemark(originRemark, "退费退款 " + nz(refundAmount) + " 元"
                + (reason == null || reason.isBlank() ? "" : "：" + reason)
                + (fullRefund ? "" : "（部分退费 " + refundLessons + " 课时）")));
        orderMapper.updateById(order);
        if (fullRefund && order.getStudentId() != null) {
            // 整单退掉后补录待办一并关闭，待办中心不再要求给已退费订单补金额
            todoService.closePendingByRef(order.getOrgId(), AMOUNT_PENDING_TYPE, "STUDENT",
                    order.getStudentId(), UserContext.userId());
        }

        if (lessonsToRevoke > 0 && granted) {
            Student student = studentMapper.selectById(order.getStudentId());
            if (student != null && Objects.equals(student.getOrgId(), UserContext.orgId())) {
                applyHours(student, order.getId(), -lessonsToRevoke, "REFUND",
                        "订单 " + order.getOrderNo() + " 退费扣回 " + lessonsToRevoke + " 课时", null,
                        "ORDER", order.getId());
            }
            if (pkg != null) {
                int used = nz(pkg.getUsedHours());
                int total = Math.max(used, nz(pkg.getTotalHours()) - lessonsToRevoke);
                pkg.setTotalHours(total);
                // 课时扣到 0 的课包不能继续 ACTIVE：整单退为 REFUNDED，部分退到 0 为 EXHAUSTED
                if (fullRefund) {
                    pkg.setStatus(used >= total ? "EXHAUSTED" : "REFUNDED");
                } else if (total <= used || total <= 0) {
                    pkg.setStatus("EXHAUSTED");
                } else {
                    pkg.setStatus("ACTIVE");
                }
                packageMapper.updateById(pkg);
            }
        } else if (pkg != null && fullRefund && !"REFUNDED".equals(pkg.getStatus())) {
            // 只有整单退费才把课包整体作废；部分退费课包继续有效
            pkg.setStatus("REFUNDED");
            packageMapper.updateById(pkg);
        }
        Renewal renewal = renewalMapper.selectOne(new LambdaQueryWrapper<Renewal>()
                .eq(Renewal::getOrgId, UserContext.orgId())
                .eq(Renewal::getOrderId, order.getId()).last("limit 1"));
        if (renewal != null) {
            renewalMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<Renewal>()
                    .eq(Renewal::getId, renewal.getId())
                    .set(Renewal::getStatus, "TODO")
                    .set(Renewal::getDoneLessons, 0)
                    .set(Renewal::getOrderId, null));
        }
    }

    private String appendRemark(String origin, String addition) {
        if (origin == null || origin.isBlank()) {
            return addition;
        }
        return origin + "；" + addition;
    }

    private Student requireStudent(Long studentId) {
        Student student = studentId == null ? null : studentMapper.selectById(studentId);
        if (student == null || !Objects.equals(student.getOrgId(), UserContext.orgId())) {
            throw new BizException("学员不存在");
        }
        return student;
    }
}
