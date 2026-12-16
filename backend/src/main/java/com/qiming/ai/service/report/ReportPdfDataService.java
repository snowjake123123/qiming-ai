package com.qiming.ai.service.report;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.common.RevenueMath;
import com.qiming.ai.entity.Attendance;
import com.qiming.ai.entity.EduClass;
import com.qiming.ai.entity.EduGiftLedger;
import com.qiming.ai.entity.EduMonthClose;
import com.qiming.ai.entity.EduOrder;
import com.qiming.ai.entity.EduRefund;
import com.qiming.ai.entity.EduTeacherPayroll;
import com.qiming.ai.entity.HourPackage;
import com.qiming.ai.entity.Lead;
import com.qiming.ai.entity.Lesson;
import com.qiming.ai.entity.LessonHourLog;
import com.qiming.ai.entity.MktChannel;
import com.qiming.ai.entity.Student;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.entity.Trial;
import com.qiming.ai.mapper.AttendanceMapper;
import com.qiming.ai.mapper.EduClassMapper;
import com.qiming.ai.mapper.EduGiftLedgerMapper;
import com.qiming.ai.mapper.EduMonthCloseMapper;
import com.qiming.ai.mapper.EduOrderMapper;
import com.qiming.ai.mapper.EduRefundMapper;
import com.qiming.ai.mapper.EduTeacherPayrollMapper;
import com.qiming.ai.mapper.HourPackageMapper;
import com.qiming.ai.mapper.LeadMapper;
import com.qiming.ai.mapper.LessonHourLogMapper;
import com.qiming.ai.mapper.LessonMapper;
import com.qiming.ai.mapper.MktChannelMapper;
import com.qiming.ai.mapper.StudentMapper;
import com.qiming.ai.mapper.SysUserMapper;
import com.qiming.ai.mapper.TrialMapper;
import com.qiming.ai.service.PermissionService;
import com.qiming.ai.service.report.ReportPdfModel.Cell;
import com.qiming.ai.service.report.ReportPdfModel.Column;
import com.qiming.ai.service.report.ReportPdfModel.Metric;
import com.qiming.ai.service.report.ReportPdfModel.Report;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 七张报表 PDF 的数据组装：看板、营收、课消、招生漏斗、教师课酬、退费台账、赠课台账。
 *
 * <p>口径与页面保持一致：营收按订单创建时间归集，退费按归属期归集（锁定月之后进调整期），
 * 锁定月读月结快照；赠课成本按台账标准价 × 课时，撤销累加冲销不插负数行。</p>
 */
@Service
@RequiredArgsConstructor
public class ReportPdfDataService {

    public static final List<String> CODES = List.of(
            "dashboard", "revenue", "consumption", "funnel", "payroll", "refunds", "gifts");

    private static final Map<String, String> NAMES = Map.of(
            "dashboard", "经营看板",
            "revenue", "营收报表",
            "consumption", "课消报表",
            "funnel", "招生漏斗",
            "payroll", "教师课酬",
            "refunds", "退费台账",
            "gifts", "赠课台账");

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    private final StudentMapper studentMapper;
    private final LeadMapper leadMapper;
    private final TrialMapper trialMapper;
    private final EduOrderMapper orderMapper;
    private final EduRefundMapper refundMapper;
    private final EduGiftLedgerMapper giftLedgerMapper;
    private final LessonMapper lessonMapper;
    private final AttendanceMapper attendanceMapper;
    private final LessonHourLogMapper hourLogMapper;
    private final EduClassMapper classMapper;
    private final SysUserMapper userMapper;
    private final MktChannelMapper channelMapper;
    private final EduTeacherPayrollMapper payrollMapper;
    private final EduMonthCloseMapper monthCloseMapper;
    private final HourPackageMapper hourPackageMapper;

    /**
     * @param scopedStudentIds null 表示不限；空列表表示没有可见学员（销售未负责任何学员）
     * @param maskPhone        是否脱敏家长手机号（无 report.viewAll 时默认脱敏）
     */
    public record DataRequest(Long orgId, LocalDate start, LocalDate end, Long campusId, String campusName,
                              String orgName, List<Long> scopedStudentIds, boolean maskPhone,
                              Map<String, Object> filters) {

        String filter(String key, String fallback) {
            Object value = filters == null ? null : filters.get(key);
            return value == null || String.valueOf(value).isBlank() ? fallback : String.valueOf(value).trim();
        }
    }

    public static String reportName(String code) {
        return NAMES.getOrDefault(code, code);
    }

    public boolean supports(String code) {
        return CODES.contains(code);
    }

    public Report build(String code, DataRequest request) {
        return switch (code) {
            case "revenue" -> revenue(request);
            case "consumption" -> consumption(request);
            case "funnel" -> funnel(request);
            case "payroll" -> payroll(request);
            case "refunds" -> refunds(request);
            case "gifts" -> gifts(request);
            default -> dashboard(request);
        };
    }

    // ==================== 1. 经营看板 ====================

    private Report dashboard(DataRequest request) {
        List<EduOrder> orders = orders(request);
        List<EduRefund> refunds = doneRefunds(request);
        Map<Long, Student> students = students(request.orgId());
        Map<String, EduMonthClose> locked = lockedMonths(request);

        Map<Long, BigDecimal> normalRefundByOrder = new HashMap<>();
        BigDecimal normalRefund = BigDecimal.ZERO;
        BigDecimal adjustmentRefund = BigDecimal.ZERO;
        for (EduRefund refund : refunds) {
            if (isAdjustment(refund)) {
                adjustmentRefund = adjustmentRefund.add(nz(refund.getAmount()));
            } else {
                normalRefundByOrder.merge(refund.getOrderId(), nz(refund.getAmount()), BigDecimal::add);
                normalRefund = normalRefund.add(nz(refund.getAmount()));
            }
        }

        BigDecimal gross = BigDecimal.ZERO;
        BigDecimal net = BigDecimal.ZERO;
        int orderCount = 0;
        for (EduOrder order : orders) {
            if ("CANCELLED".equals(order.getStatus())) {
                continue;
            }
            BigDecimal recorded = normalRefundByOrder.getOrDefault(order.getId(), BigDecimal.ZERO);
            boolean monthLocked = locked.containsKey(RevenueMath.monthOf(order.getCreatedAt()));
            if (!monthLocked) {
                gross = gross.add(nz(order.getPaid()));
                net = net.add(RevenueMath.receivedOf(order, recorded));
            }
            if (!"REFUNDED".equals(order.getStatus()) && !monthLocked) {
                // 锁定月有效订单数用快照，避免实时 + 快照重复计数
                orderCount++;
            }
        }
        for (EduMonthClose close : locked.values()) {
            gross = gross.add(nz(close.getGrossReceived()));
            net = net.add(nz(close.getNetReceived()));
            orderCount += close.getOrderCount() == null ? 0 : close.getOrderCount();
        }
        // 调整期退费：不摊回原月，直接从本期净营收扣减
        BigDecimal received = net.subtract(adjustmentRefund);
        BigDecimal refundTotal = normalRefund.add(adjustmentRefund);

        List<Lesson> lessons = lessons(request);
        List<Attendance> attendances = attendances(lessons.stream().map(Lesson::getId).toList());
        long present = attendances.stream().filter(a -> "PRESENT".equals(a.getStatus())).count();
        long absent = attendances.stream().filter(a -> "ABSENT".equals(a.getStatus())).count();
        long leave = attendances.stream().filter(a -> "LEAVE".equals(a.getStatus())).count();
        long marked = present + absent + leave;
        long finished = lessons.stream().filter(l -> "FINISHED".equals(l.getStatus())).count();

        BigDecimal consumedHours = consumedHours(request);
        BigDecimal remainingHours = remainingHours(request, students);
        BigDecimal available = consumedHours.add(remainingHours);
        double consumeRate = available.signum() <= 0 ? 0
                : consumedHours.multiply(BigDecimal.valueOf(100))
                .divide(available, 1, RoundingMode.HALF_UP).doubleValue();
        double attendanceRate = marked == 0 ? 0 : present * 100.0 / marked;
        long activeStudents = students.values().stream()
                .filter(s -> !"LOST".equals(s.getStatus()))
                .filter(s -> request.campusId() == null || Objects.equals(s.getCampusId(), request.campusId()))
                .count();

        List<Metric> metrics = List.of(
                new Metric("毛实收", "￥" + ReportPdfModel.moneyText(gross), "订单实收合计"),
                new Metric("退费", "￥" + ReportPdfModel.moneyText(refundTotal), "含调整期 " + ReportPdfModel.moneyText(adjustmentRefund)),
                new Metric("净营收", "￥" + ReportPdfModel.moneyText(received), "毛实收 − 退费"),
                new Metric("有效订单", orderCount + " 单", "不含取消与整单退费"),
                new Metric("课消率", String.format("%.1f%%", consumeRate), "消课 " + consumedHours.stripTrailingZeros().toPlainString() + " 课时"),
                new Metric("在读人数", activeStudents + " 人", "不含已流失"));

        List<Column> columns = List.of(
                Column.text("指标", 2.2f),
                Column.number("数值", 1.4f),
                Column.text("口径说明", 5.2f));
        List<List<Cell>> rows = new ArrayList<>();
        rows.add(List.of(ReportPdfModel.text("毛实收"), ReportPdfModel.money(gross), ReportPdfModel.text("订单 paid 合计，含已退费订单的原始实收")));
        rows.add(List.of(ReportPdfModel.text("本期退费"), ReportPdfModel.money(normalRefund), ReportPdfModel.text("已完成退费单，按归属月 entry_month 归集")));
        rows.add(List.of(ReportPdfModel.text("调整期退费"), ReportPdfModel.money(adjustmentRefund), ReportPdfModel.text("原业务月已锁定，退费计入发生月，不摊回原月")));
        rows.add(List.of(ReportPdfModel.text("净营收"), ReportPdfModel.money(received), ReportPdfModel.text("毛实收 − 本期退费 − 调整期退费")));
        rows.add(List.of(ReportPdfModel.text("有效订单"), ReportPdfModel.number(orderCount), ReportPdfModel.text("不含已取消、整单退费订单")));
        rows.add(List.of(ReportPdfModel.text("平均客单价"), ReportPdfModel.money(orderCount == 0 ? BigDecimal.ZERO
                : received.divide(BigDecimal.valueOf(orderCount), 2, RoundingMode.HALF_UP)), ReportPdfModel.text("净营收 ÷ 有效订单")));
        rows.add(List.of(ReportPdfModel.text("已结束课次"), ReportPdfModel.number(finished), ReportPdfModel.text("区间内状态为 FINISHED 的课次")));
        rows.add(List.of(ReportPdfModel.text("消课课时"), ReportPdfModel.number(consumedHours.longValue()), ReportPdfModel.text("DEDUCT 流水课时绝对值合计")));
        rows.add(List.of(ReportPdfModel.text("课消率"), ReportPdfModel.rate(consumeRate), ReportPdfModel.text("消课课时 ÷（消课课时 + 剩余可消课时）")));
        rows.add(List.of(ReportPdfModel.text("出勤率"), ReportPdfModel.rate(attendanceRate), ReportPdfModel.text("到课 ÷（到课 + 缺勤 + 请假）")));
        rows.add(List.of(ReportPdfModel.text("在读人数"), ReportPdfModel.number(activeStudents), ReportPdfModel.text("状态不为 LOST 的学员")));

        return report("dashboard", request, metrics, columns, rows, null, false,
                "营收按订单创建时间归集；退费按归属期归集，锁定月读月结快照，锁定后的退费进入调整期；",
                "课消率分母为可消课时（含历史 GIFT 补发课时，不含未发放课时），与「教务报表」同口径；",
                "金额单位为人民币元，负数以红色括号列示。");
    }

    // ==================== 2. 营收报表 ====================

    private Report revenue(DataRequest request) {
        String granularity = request.filter("granularity", "day").toLowerCase();
        if (!List.of("day", "week", "month").contains(granularity)) {
            granularity = "day";
        }
        Map<String, Bucket> buckets = new TreeMap<>();
        for (LocalDate date = request.start(); !date.isAfter(request.end()); date = date.plusDays(1)) {
            buckets.put(bucketKey(date, granularity), new Bucket());
        }
        for (EduOrder order : orders(request)) {
            if ("CANCELLED".equals(order.getStatus())) {
                continue;
            }
            LocalDate date = order.getCreatedAt() == null ? request.start() : order.getCreatedAt().toLocalDate();
            Bucket bucket = buckets.computeIfAbsent(bucketKey(date, granularity), key -> new Bucket());
            bucket.gross = bucket.gross.add(nz(order.getAmount()));
            bucket.discount = bucket.discount.add(nz(order.getDiscount()));
            bucket.received = bucket.received.add(nz(order.getPaid()));
            if (!"REFUNDED".equals(order.getStatus())) {
                bucket.orderCount++;
            }
        }
        List<EduRefund> refunds = doneRefunds(request);
        for (EduRefund refund : refunds) {
            LocalDateTime time = refund.getReviewedAt() != null ? refund.getReviewedAt() : refund.getCreatedAt();
            if (time == null || time.toLocalDate().isBefore(request.start()) || time.toLocalDate().isAfter(request.end())) {
                continue;
            }
            Bucket bucket = buckets.computeIfAbsent(bucketKey(time.toLocalDate(), granularity), key -> new Bucket());
            if (isAdjustment(refund)) {
                bucket.adjustmentRefund = bucket.adjustmentRefund.add(nz(refund.getAmount()));
            } else {
                bucket.refund = bucket.refund.add(nz(refund.getAmount()));
            }
        }

        List<Column> columns = List.of(
                Column.text("期间", 1.7f),
                Column.number("订单数", 0.9f),
                Column.number("原价", 1.3f),
                Column.number("优惠", 1.1f),
                Column.number("实收", 1.4f),
                Column.number("本期退费", 1.3f),
                Column.number("调整期退费", 1.3f),
                Column.number("净营收", 1.5f));
        List<List<Cell>> rows = new ArrayList<>();
        BigDecimal totalGross = BigDecimal.ZERO;
        BigDecimal totalDiscount = BigDecimal.ZERO;
        BigDecimal totalReceived = BigDecimal.ZERO;
        BigDecimal totalRefund = BigDecimal.ZERO;
        BigDecimal totalAdjustment = BigDecimal.ZERO;
        long totalOrders = 0;
        for (Map.Entry<String, Bucket> entry : buckets.entrySet()) {
            Bucket bucket = entry.getValue();
            rows.add(List.of(
                    ReportPdfModel.text(bucketLabel(entry.getKey(), granularity)),
                    ReportPdfModel.number(bucket.orderCount),
                    ReportPdfModel.money(bucket.gross),
                    ReportPdfModel.money(bucket.discount),
                    ReportPdfModel.money(bucket.received),
                    ReportPdfModel.money(bucket.refund),
                    ReportPdfModel.money(bucket.adjustmentRefund),
                    ReportPdfModel.money(bucket.net())));
            totalOrders += bucket.orderCount;
            totalGross = totalGross.add(bucket.gross);
            totalDiscount = totalDiscount.add(bucket.discount);
            totalReceived = totalReceived.add(bucket.received);
            totalRefund = totalRefund.add(bucket.refund);
            totalAdjustment = totalAdjustment.add(bucket.adjustmentRefund);
        }
        BigDecimal totalNet = totalReceived.subtract(totalRefund).subtract(totalAdjustment);
        List<Cell> totals = List.of(
                ReportPdfModel.bold(ReportPdfModel.text("合计")),
                ReportPdfModel.bold(ReportPdfModel.number(totalOrders)),
                ReportPdfModel.bold(ReportPdfModel.money(totalGross)),
                ReportPdfModel.bold(ReportPdfModel.money(totalDiscount)),
                ReportPdfModel.bold(ReportPdfModel.money(totalReceived)),
                ReportPdfModel.bold(ReportPdfModel.money(totalRefund)),
                ReportPdfModel.bold(ReportPdfModel.money(totalAdjustment)),
                ReportPdfModel.bold(ReportPdfModel.money(totalNet)));

        List<Metric> metrics = List.of(
                new Metric("毛实收", "￥" + ReportPdfModel.moneyText(totalReceived), "订单实收合计"),
                new Metric("本期退费", "￥" + ReportPdfModel.moneyText(totalRefund), "按归属月归集"),
                new Metric("调整期退费", "￥" + ReportPdfModel.moneyText(totalAdjustment), "锁定月后的退费"),
                new Metric("净营收", "￥" + ReportPdfModel.moneyText(totalNet), "实收 − 退费"));

        String granularityLabel = switch (granularity) {
            case "week" -> "按周汇总（周一至周日）";
            case "month" -> "按月汇总";
            default -> "按日汇总";
        };
        return report("revenue", request, metrics, columns, rows, totals, false,
                granularityLabel + "；实收按订单创建时间归集，退费按审批时间列示；",
                "调整期退费单独列示，不摊回原月；净营收 = 实收 − 本期退费 − 调整期退费；",
                "取消订单不计入；整单退费订单保留在实收列，仅不计订单数。");
    }

    // ==================== 3. 课消报表 ====================

    private Report consumption(DataRequest request) {
        List<Lesson> lessons = lessons(request);
        Map<Long, EduClass> classes = classMapper.selectList(new LambdaQueryWrapper<EduClass>()
                        .eq(EduClass::getOrgId, request.orgId())).stream()
                .collect(Collectors.toMap(EduClass::getId, Function.identity(), (a, b) -> a));
        Map<Long, SysUser> users = users(request.orgId());
        Map<Long, Student> students = students(request.orgId());
        Map<Long, List<Attendance>> attendanceByLesson = new HashMap<>();
        for (Attendance attendance : attendances(lessons.stream().map(Lesson::getId).toList())) {
            attendanceByLesson.computeIfAbsent(attendance.getLessonId(), key -> new ArrayList<>()).add(attendance);
        }
        Map<Long, BigDecimal> hoursByLesson = new HashMap<>();
        for (LessonHourLog log : deductLogs(request)) {
            if (log.getLessonId() != null) {
                hoursByLesson.merge(log.getLessonId(), BigDecimal.valueOf(Math.abs(nz(log.getHours()))),
                        BigDecimal::add);
            }
        }

        Map<String, Group> groups = new LinkedHashMap<>();
        for (Lesson lesson : lessons) {
            String key;
            String label;
            Long teacherId = lesson.getTeacherId();
            if (lesson.getClassId() != null) {
                key = "C" + lesson.getClassId();
                EduClass clazz = classes.get(lesson.getClassId());
                label = clazz == null ? "班级 #" + lesson.getClassId() : clazz.getName();
                if (teacherId == null && clazz != null) {
                    teacherId = clazz.getTeacherId();
                }
            } else if (lesson.getStudentId() != null) {
                key = "S" + lesson.getStudentId();
                Student student = students.get(lesson.getStudentId());
                label = "1对1 · " + (student == null ? "学员 #" + lesson.getStudentId() : student.getName());
            } else {
                key = "O";
                label = "未分班课次";
            }
            Group group = groups.computeIfAbsent(key, k -> new Group(label));
            if (teacherId != null) {
                group.teacherId = teacherId;
            }
            if ("FINISHED".equals(lesson.getStatus())) {
                group.finished++;
            }
            List<Attendance> records = attendanceByLesson.getOrDefault(lesson.getId(), List.of());
            for (Attendance attendance : records) {
                switch (String.valueOf(attendance.getStatus())) {
                    case "PRESENT" -> group.present++;
                    case "ABSENT" -> group.absent++;
                    case "LEAVE" -> group.leave++;
                    default -> {
                    }
                }
            }
            group.consumedHours = group.consumedHours.add(hoursByLesson.getOrDefault(lesson.getId(), BigDecimal.ZERO));
        }

        List<Group> sorted = new ArrayList<>(groups.values());
        sorted.sort(Comparator.comparingLong((Group g) -> g.present + g.absent + g.leave).reversed()
                .thenComparing(g -> g.label));
        List<Column> columns = List.of(
                Column.text("班级 / 学员", 2.6f),
                Column.text("老师", 1.1f),
                Column.number("已结束课次", 1.0f),
                Column.number("应到人次", 1.0f),
                Column.number("到课", 0.8f),
                Column.number("缺勤", 0.8f),
                Column.number("请假", 0.8f),
                Column.number("消课课时", 1.0f),
                Column.number("出勤率", 0.9f));
        List<List<Cell>> rows = new ArrayList<>();
        long finished = 0;
        long present = 0;
        long absent = 0;
        long leave = 0;
        BigDecimal hours = BigDecimal.ZERO;
        for (Group group : sorted) {
            long marked = group.present + group.absent + group.leave;
            rows.add(List.of(
                    ReportPdfModel.text(group.label),
                    ReportPdfModel.text(group.teacherId == null ? "—"
                            : users.getOrDefault(group.teacherId, new SysUser()).getName()),
                    ReportPdfModel.number(group.finished),
                    ReportPdfModel.number(marked),
                    ReportPdfModel.number(group.present),
                    ReportPdfModel.number(group.absent),
                    ReportPdfModel.number(group.leave),
                    ReportPdfModel.number(group.consumedHours.longValue()),
                    ReportPdfModel.rate(marked == 0 ? 0 : group.present * 100.0 / marked)));
            finished += group.finished;
            present += group.present;
            absent += group.absent;
            leave += group.leave;
            hours = hours.add(group.consumedHours);
        }
        long markedTotal = present + absent + leave;
        List<Cell> totals = List.of(
                ReportPdfModel.bold(ReportPdfModel.text("合计")),
                ReportPdfModel.bold(ReportPdfModel.text("—")),
                ReportPdfModel.bold(ReportPdfModel.number(finished)),
                ReportPdfModel.bold(ReportPdfModel.number(markedTotal)),
                ReportPdfModel.bold(ReportPdfModel.number(present)),
                ReportPdfModel.bold(ReportPdfModel.number(absent)),
                ReportPdfModel.bold(ReportPdfModel.number(leave)),
                ReportPdfModel.bold(ReportPdfModel.number(hours.longValue())),
                ReportPdfModel.bold(ReportPdfModel.rate(markedTotal == 0 ? 0 : present * 100.0 / markedTotal)));

        List<Metric> metrics = List.of(
                new Metric("已结束课次", finished + " 节", "区间内 FINISHED"),
                new Metric("消课课时", hours.stripTrailingZeros().toPlainString() + " 课时", "DEDUCT 流水"),
                new Metric("到课人次", present + " 人次", "出勤 " + absent + " · 请假 " + leave),
                new Metric("出勤率", String.format("%.1f%%", markedTotal == 0 ? 0 : present * 100.0 / markedTotal),
                        "到课 ÷ 应到"));

        return report("consumption", request, metrics, columns, rows, totals, true,
                "课次按 lesson_date 归集，出勤按点名记录归集；消课课时取 DEDUCT 流水绝对值；",
                "1对1 课次按学员单列，未分班课次单独汇总；",
                "出勤率 = 到课 ÷（到课 + 缺勤 + 请假），未点名不计入分母。");
    }

    // ==================== 4. 招生漏斗 ====================

    private Report funnel(DataRequest request) {
        List<Lead> leads = leadMapper.selectList(new LambdaQueryWrapper<Lead>()
                .eq(Lead::getOrgId, request.orgId())
                .eq(request.campusId() != null, Lead::getCampusId, request.campusId())
                .ge(Lead::getCreatedAt, request.start().atStartOfDay())
                .le(Lead::getCreatedAt, request.end().atTime(23, 59, 59)));
        Map<String, String> channelNames = channelMapper.selectList(new LambdaQueryWrapper<MktChannel>()
                        .eq(MktChannel::getOrgId, request.orgId())).stream()
                .filter(c -> c.getCode() != null)
                .collect(Collectors.toMap(c -> c.getCode().toUpperCase(),
                        c -> c.getName() == null ? c.getCode() : c.getName(), (a, b) -> a));

        Map<Long, String> leadChannel = new HashMap<>();
        Map<String, FunnelGroup> groups = new LinkedHashMap<>();
        for (Lead lead : leads) {
            String code = lead.getChannelCode() == null || lead.getChannelCode().isBlank()
                    ? "" : lead.getChannelCode().toUpperCase();
            leadChannel.put(lead.getId(), code);
            FunnelGroup group = groups.computeIfAbsent(code, k -> new FunnelGroup(channelLabel(k, channelNames)));
            group.leads++;
            if (List.of("ARRIVED", "TRIAL", "SIGNED").contains(lead.getStage())) {
                group.arrived++;
            }
            if ("SIGNED".equals(lead.getStage())) {
                group.signed++;
            }
        }
        List<Trial> trials = trialMapper.selectList(new LambdaQueryWrapper<Trial>()
                .eq(Trial::getOrgId, request.orgId())
                .eq(request.campusId() != null, Trial::getCampusId, request.campusId())
                .between(Trial::getTrialDate, request.start(), request.end()));
        Set<Long> missingLeads = trials.stream().map(Trial::getLeadId).filter(Objects::nonNull)
                .filter(id -> !leadChannel.containsKey(id)).collect(Collectors.toSet());
        if (!missingLeads.isEmpty()) {
            for (Lead lead : leadMapper.selectBatchIds(missingLeads)) {
                String code = lead.getChannelCode() == null || lead.getChannelCode().isBlank()
                        ? "" : lead.getChannelCode().toUpperCase();
                leadChannel.put(lead.getId(), code);
            }
        }
        for (Trial trial : trials) {
            String code = trial.getLeadId() == null ? "" : leadChannel.getOrDefault(trial.getLeadId(), "");
            FunnelGroup group = groups.computeIfAbsent(code, k -> new FunnelGroup(channelLabel(k, channelNames)));
            group.trials++;
        }

        List<FunnelGroup> sorted = new ArrayList<>(groups.values());
        sorted.sort(Comparator.comparingLong((FunnelGroup g) -> g.leads).reversed()
                .thenComparing(g -> g.label));
        List<Column> columns = List.of(
                Column.text("渠道", 3.0f),
                Column.number("线索", 1.0f),
                Column.number("试听", 1.0f),
                Column.number("到店", 1.0f),
                Column.number("成交", 1.0f),
                Column.number("成交率", 1.0f));
        List<List<Cell>> rows = new ArrayList<>();
        long totalLeads = 0;
        long totalTrials = 0;
        long totalArrived = 0;
        long totalSigned = 0;
        for (FunnelGroup group : sorted) {
            rows.add(List.of(
                    ReportPdfModel.text(group.label),
                    ReportPdfModel.number(group.leads),
                    ReportPdfModel.number(group.trials),
                    ReportPdfModel.number(group.arrived),
                    ReportPdfModel.number(group.signed),
                    ReportPdfModel.rate(group.leads == 0 ? 0 : group.signed * 100.0 / group.leads)));
            totalLeads += group.leads;
            totalTrials += group.trials;
            totalArrived += group.arrived;
            totalSigned += group.signed;
        }
        List<Cell> totals = List.of(
                ReportPdfModel.bold(ReportPdfModel.text("合计")),
                ReportPdfModel.bold(ReportPdfModel.number(totalLeads)),
                ReportPdfModel.bold(ReportPdfModel.number(totalTrials)),
                ReportPdfModel.bold(ReportPdfModel.number(totalArrived)),
                ReportPdfModel.bold(ReportPdfModel.number(totalSigned)),
                ReportPdfModel.bold(ReportPdfModel.rate(totalLeads == 0 ? 0 : totalSigned * 100.0 / totalLeads)));
        List<Metric> metrics = List.of(
                new Metric("线索", totalLeads + " 条", "按创建时间"),
                new Metric("试听", totalTrials + " 次", "按试听日期"),
                new Metric("到店", totalArrived + " 人", "已到店 / 试听 / 已报名"),
                new Metric("成交", totalSigned + " 人", "线索阶段已报名"),
                new Metric("线索成交率", String.format("%.1f%%", totalLeads == 0 ? 0 : totalSigned * 100.0 / totalLeads),
                        "成交 ÷ 线索"));

        return report("funnel", request, metrics, columns, rows, totals, false,
                "线索按创建时间归集，试听按试听日期归集；到店口径含阶段 ARRIVED / TRIAL / SIGNED；",
                "成交取线索阶段 SIGNED，与订单数不是同一口径（一单可能含多课包）；",
                "未标记渠道的线索单独汇总，便于核对渠道登记完整度。");
    }

    // ==================== 5. 教师课酬 ====================

    private Report payroll(DataRequest request) {
        String fromMonth = YearMonth.from(request.start()).toString();
        String toMonth = YearMonth.from(request.end()).toString();
        Map<Long, SysUser> users = users(request.orgId());
        List<EduTeacherPayroll> records = payrollMapper.selectList(new LambdaQueryWrapper<EduTeacherPayroll>()
                .eq(EduTeacherPayroll::getOrgId, request.orgId())
                .ge(EduTeacherPayroll::getPayMonth, fromMonth)
                .le(EduTeacherPayroll::getPayMonth, toMonth)
                .orderByDesc(EduTeacherPayroll::getPayMonth)
                .orderByAsc(EduTeacherPayroll::getTeacherId));
        if (request.campusId() != null) {
            records = records.stream().filter(r -> {
                SysUser user = users.get(r.getTeacherId());
                return user != null && Objects.equals(user.getCampusId(), request.campusId());
            }).toList();
        }

        List<Column> columns = List.of(
                Column.text("老师", 1.5f),
                Column.text("月份", 1.0f),
                Column.text("课型", 1.1f),
                Column.text("计价规则", 1.2f),
                Column.number("课次", 0.8f),
                Column.number("消课", 0.8f),
                Column.number("到课人次", 0.9f),
                Column.number("单价", 0.9f),
                Column.number("金额", 1.3f),
                Column.text("状态", 1.1f));
        List<List<Cell>> rows = new ArrayList<>();
        BigDecimal shouldPay = BigDecimal.ZERO;
        BigDecimal paid = BigDecimal.ZERO;
        BigDecimal pending = BigDecimal.ZERO;
        int reversalCount = 0;
        int supplementCount = 0;
        for (EduTeacherPayroll record : records) {
            SysUser teacher = users.get(record.getTeacherId());
            String status = String.valueOf(record.getStatus());
            boolean counted = !List.of("VOID", "SUPERSEDED").contains(status);
            if (counted) {
                shouldPay = shouldPay.add(nz(record.getAmount()));
                if ("PAID".equals(status)) {
                    paid = paid.add(nz(record.getAmount()));
                } else {
                    pending = pending.add(nz(record.getAmount()));
                }
            }
            if (record.getReversalOfId() != null) {
                reversalCount++;
            }
            if (record.getSupplement() != null && record.getSupplement() == 1) {
                supplementCount++;
            }
            rows.add(List.of(
                    ReportPdfModel.text(teacher == null ? "老师 #" + record.getTeacherId() : teacher.getName()),
                    ReportPdfModel.text(record.getPayMonth()),
                    ReportPdfModel.text("ONE_ON_ONE".equals(record.getLessonType()) ? "1对1" : "班级课"),
                    ReportPdfModel.text(ruleLabel(record.getRuleType())),
                    ReportPdfModel.number(record.getLessonCount()),
                    ReportPdfModel.number(record.getConsumedCount()),
                    ReportPdfModel.number(record.getAttendanceCount()),
                    ReportPdfModel.money(record.getUnitPrice()),
                    ReportPdfModel.money(record.getAmount()),
                    ReportPdfModel.text(statusLabel(status))));
        }
        List<Cell> totals = new ArrayList<>();
        totals.add(ReportPdfModel.bold(ReportPdfModel.text("应发合计")));
        for (int i = 1; i < columns.size(); i++) {
            totals.add(ReportPdfModel.bold(ReportPdfModel.text("—")));
        }
        totals.set(8, ReportPdfModel.bold(ReportPdfModel.money(shouldPay)));
        List<Metric> metrics = List.of(
                new Metric("应发合计", "￥" + ReportPdfModel.moneyText(shouldPay), "不含作废与被替代"),
                new Metric("已发放", "￥" + ReportPdfModel.moneyText(paid), "状态 PAID"),
                new Metric("待确认", "￥" + ReportPdfModel.moneyText(pending), "草稿 / 待复核 / 已确认"),
                new Metric("冲正 / 补发", reversalCount + " / " + supplementCount + " 笔", "负数金额为冲减"));

        return report("payroll", request, metrics, columns, rows, totals, true,
                "课酬按结算月份归集，含 VOID 作废与被替代版本，便于审计；",
                "应发合计只统计草稿 / 待复核 / 已确认 / 已发放，不含 VOID 与被替代版本；",
                "冲正单金额为负，补发单引用原结算月份 source_month，二者均单独成行。");
    }

    // ==================== 6. 退费台账 ====================

    private Report refunds(DataRequest request) {
        List<EduRefund> records = refundLedger(request);
        Map<Long, Student> students = students(request.orgId());
        Map<Long, SysUser> users = users(request.orgId());

        List<Column> columns = List.of(
                Column.text("退费单号", 1.5f),
                Column.text("日期", 1.1f),
                Column.text("学员", 1.3f),
                Column.text("家长手机号", 1.3f),
                Column.text("订单号", 1.6f),
                Column.number("退款金额", 1.3f),
                Column.number("退回课时", 0.9f),
                Column.text("归属月", 1.0f),
                Column.text("调整期", 0.8f),
                Column.text("审批人", 1.0f),
                Column.text("状态", 0.9f),
                Column.text("原因", 2.2f));
        List<List<Cell>> rows = new ArrayList<>();
        BigDecimal amountTotal = BigDecimal.ZERO;
        BigDecimal adjustmentTotal = BigDecimal.ZERO;
        long lessonTotal = 0;
        long pendingCount = 0;
        for (EduRefund refund : records) {
            Student student = refund.getStudentId() == null ? null : students.get(refund.getStudentId());
            BigDecimal amount = refund.getApprovedAmount() != null
                    ? refund.getApprovedAmount() : nz(refund.getAmount());
            LocalDateTime time = refund.getReviewedAt() != null ? refund.getReviewedAt() : refund.getCreatedAt();
            boolean adjustment = isAdjustment(refund);
            rows.add(List.of(
                    ReportPdfModel.text("R" + refund.getId()),
                    ReportPdfModel.text(time == null ? null : time.format(DATE)),
                    ReportPdfModel.text(refund.getStudentName() != null ? refund.getStudentName()
                            : student == null ? null : student.getName()),
                    ReportPdfModel.text(phone(student, request.maskPhone())),
                    ReportPdfModel.text(refund.getOrderNo()),
                    ReportPdfModel.money(amount),
                    ReportPdfModel.number(refund.getLessons()),
                    ReportPdfModel.text(refund.getEntryMonth()),
                    ReportPdfModel.text(adjustment ? "是" : "否"),
                    ReportPdfModel.text(refund.getReviewerId() == null ? "—"
                            : users.getOrDefault(refund.getReviewerId(), new SysUser()).getName()),
                    ReportPdfModel.text(statusLabel(String.valueOf(refund.getStatus()))),
                    ReportPdfModel.text(refund.getReason())));
            amountTotal = amountTotal.add(amount);
            lessonTotal += refund.getLessons() == null ? 0 : refund.getLessons();
            if (adjustment) {
                adjustmentTotal = adjustmentTotal.add(amount);
            }
            if ("PENDING".equals(refund.getStatus())) {
                pendingCount++;
            }
        }
        List<Cell> totals = new ArrayList<>();
        for (int i = 0; i < columns.size(); i++) {
            totals.add(ReportPdfModel.bold(ReportPdfModel.text("—")));
        }
        totals.set(0, ReportPdfModel.bold(ReportPdfModel.text("合计")));
        totals.set(5, ReportPdfModel.bold(ReportPdfModel.money(amountTotal)));
        totals.set(6, ReportPdfModel.bold(ReportPdfModel.number(lessonTotal)));
        List<Metric> metrics = List.of(
                new Metric("退费单", records.size() + " 单", "含待审批与已驳回"),
                new Metric("退款金额", "￥" + ReportPdfModel.moneyText(amountTotal), "已通过取审批金额"),
                new Metric("调整期金额", "￥" + ReportPdfModel.moneyText(adjustmentTotal), "原月已锁定"),
                new Metric("待审批", pendingCount + " 单", "状态 PENDING"));

        return report("refunds", request, metrics, columns, rows, totals, true,
                "退费台账含待审批 / 已退款 / 已驳回全部状态；金额取审批通过金额，未审批取申请金额；",
                "调整期标记为“是”表示原业务月已锁定，退费计入发生月，不摊回原月；",
                "家长手机号默认脱敏，需同时具备「导出报表」与「跨校区看数」才输出完整号码。");
    }

    // ==================== 7. 赠课台账 ====================

    private Report gifts(DataRequest request) {
        Map<Long, Student> students = students(request.orgId());
        List<EduGiftLedger> records = giftLedgerMapper.selectList(new LambdaQueryWrapper<EduGiftLedger>()
                .eq(EduGiftLedger::getOrgId, request.orgId())
                .and(w -> w.ge(EduGiftLedger::getCreatedAt, request.start().atStartOfDay())
                        .le(EduGiftLedger::getCreatedAt, request.end().atTime(23, 59, 59))
                        .or()
                        .ge(EduGiftLedger::getRevokedAt, request.start().atStartOfDay())
                        .le(EduGiftLedger::getRevokedAt, request.end().atTime(23, 59, 59)))
                .orderByDesc(EduGiftLedger::getId));
        records = records.stream().filter(item -> {
            Student student = item.getStudentId() == null ? null : students.get(item.getStudentId());
            if (request.campusId() != null) {
                Long campus = item.getCampusId() != null ? item.getCampusId()
                        : (student == null ? null : student.getCampusId());
                if (!Objects.equals(campus, request.campusId())) {
                    return false;
                }
            }
            return request.scopedStudentIds() == null
                    || (item.getStudentId() != null && request.scopedStudentIds().contains(item.getStudentId()));
        }).toList();

        List<Column> columns = List.of(
                Column.text("赠课日期", 1.1f),
                Column.text("学员", 1.4f),
                Column.text("家长手机号", 1.4f),
                Column.text("订单号", 1.5f),
                Column.number("赠课课时", 0.9f),
                Column.number("标准单价", 1.0f),
                Column.number("原赠成本", 1.2f),
                Column.number("已撤销课时", 1.0f),
                Column.number("已撤销成本", 1.2f),
                Column.number("净成本", 1.2f),
                Column.text("撤销说明", 2.4f));
        List<List<Cell>> rows = new ArrayList<>();
        BigDecimal originalCost = BigDecimal.ZERO;
        BigDecimal revokedCost = BigDecimal.ZERO;
        int originalLessons = 0;
        int revokedLessons = 0;
        for (EduGiftLedger item : records) {
            Student student = item.getStudentId() == null ? null : students.get(item.getStudentId());
            BigDecimal cost = nz(item.getCostAmount());
            BigDecimal revoked = nz(item.getRevokedCost());
            int lessons = item.getLessons() == null ? 0 : item.getLessons();
            int revokedCount = item.getRevokedLessons() == null ? 0 : item.getRevokedLessons();
            String revokeNote = item.getRevokedAt() == null ? null
                    : item.getRevokedAt().toLocalDate().format(DATE)
                    + (item.getRevokeReason() == null || item.getRevokeReason().isBlank()
                    ? "" : " · " + item.getRevokeReason());
            rows.add(List.of(
                    ReportPdfModel.text(item.getCreatedAt() == null ? null
                            : item.getCreatedAt().toLocalDate().format(DATE)),
                    ReportPdfModel.text(student == null ? null : student.getName()),
                    ReportPdfModel.text(phone(student, request.maskPhone())),
                    ReportPdfModel.text(item.getOrderId() == null ? null : "订单 #" + item.getOrderId()),
                    ReportPdfModel.number(lessons),
                    ReportPdfModel.money(item.getStandardUnitPrice()),
                    ReportPdfModel.money(cost),
                    ReportPdfModel.number(revokedCount),
                    ReportPdfModel.money(revoked),
                    ReportPdfModel.money(cost.subtract(revoked)),
                    ReportPdfModel.text(revokeNote)));
            originalCost = originalCost.add(cost);
            revokedCost = revokedCost.add(revoked);
            originalLessons += lessons;
            revokedLessons += revokedCount;
        }
        List<Cell> totals = new ArrayList<>();
        for (int i = 0; i < columns.size(); i++) {
            totals.add(ReportPdfModel.bold(ReportPdfModel.text("—")));
        }
        totals.set(0, ReportPdfModel.bold(ReportPdfModel.text("合计")));
        totals.set(4, ReportPdfModel.bold(ReportPdfModel.number(originalLessons)));
        totals.set(6, ReportPdfModel.bold(ReportPdfModel.money(originalCost)));
        totals.set(7, ReportPdfModel.bold(ReportPdfModel.number(revokedLessons)));
        totals.set(8, ReportPdfModel.bold(ReportPdfModel.money(revokedCost)));
        totals.set(9, ReportPdfModel.bold(ReportPdfModel.money(originalCost.subtract(revokedCost))));

        List<Metric> metrics = List.of(
                new Metric("原赠成本", "￥" + ReportPdfModel.moneyText(originalCost), originalLessons + " 课时"),
                new Metric("已撤销成本", "￥" + ReportPdfModel.moneyText(revokedCost), revokedLessons + " 课时"),
                new Metric("净赠成本", "￥" + ReportPdfModel.moneyText(originalCost.subtract(revokedCost)),
                        (originalLessons - revokedLessons) + " 课时"),
                new Metric("台账行数", records.size() + " 行", "按发放 / 撤销日期筛选"));

        return report("gifts", request, metrics, columns, rows, totals, true,
                "赠课成本 = 标准课时价 × 赠课课时；撤销按原行累加冲销，不插负数行，净成本可为负；",
                "历史 GIFT 补发只补课时流水、不新增台账行，赠课成本不重复计入；课包由 EXHAUSTED 转 ACTIVE 后课消率分母相应增加；",
                "家长手机号默认脱敏，需同时具备「导出报表」与「跨校区看数」才输出完整号码。");
    }

    private Report report(String code, DataRequest request, List<Metric> metrics, List<Column> columns,
                          List<List<Cell>> rows, List<Cell> totals, boolean landscape, String... footnotes) {
        return new Report(code, NAMES.getOrDefault(code, code), request.orgName(),
                request.start().format(DATE) + " ~ " + request.end().format(DATE),
                request.campusId() == null ? "全部校区" : request.campusName(),
                metrics, columns, rows, totals, List.of(footnotes), landscape || columns.size() > 8);
    }

    // ==================== 查询与口径工具 ====================

    private List<EduOrder> orders(DataRequest request) {
        LambdaQueryWrapper<EduOrder> query = new LambdaQueryWrapper<EduOrder>()
                .eq(EduOrder::getOrgId, request.orgId())
                .eq(request.campusId() != null, EduOrder::getCampusId, request.campusId())
                .ge(EduOrder::getCreatedAt, request.start().atStartOfDay())
                .le(EduOrder::getCreatedAt, request.end().atTime(23, 59, 59));
        List<Long> scoped = request.scopedStudentIds();
        if (scoped != null) {
            if (scoped.isEmpty()) {
                return List.of();
            }
            query.in(EduOrder::getStudentId, scoped);
        }
        return orderMapper.selectList(query);
    }

    private List<EduRefund> doneRefunds(DataRequest request) {
        String fromMonth = YearMonth.from(request.start()).toString();
        String toMonth = YearMonth.from(request.end()).toString();
        List<EduRefund> records = refundMapper.selectList(new LambdaQueryWrapper<EduRefund>()
                .eq(EduRefund::getOrgId, request.orgId())
                .eq(EduRefund::getStatus, "DONE")
                .ge(EduRefund::getEntryMonth, fromMonth)
                .le(EduRefund::getEntryMonth, toMonth));
        return filterByScope(records, request);
    }

    private List<EduRefund> refundLedger(DataRequest request) {
        String fromMonth = YearMonth.from(request.start()).toString();
        String toMonth = YearMonth.from(request.end()).toString();
        List<EduRefund> records = refundMapper.selectList(new LambdaQueryWrapper<EduRefund>()
                .eq(EduRefund::getOrgId, request.orgId())
                .and(w -> w.and(done -> done.eq(EduRefund::getStatus, "DONE")
                                .ge(EduRefund::getEntryMonth, fromMonth)
                                .le(EduRefund::getEntryMonth, toMonth))
                        .or(pending -> pending.ge(EduRefund::getCreatedAt, request.start().atStartOfDay())
                                .le(EduRefund::getCreatedAt, request.end().atTime(23, 59, 59))))
                .orderByDesc(EduRefund::getId));
        records = new ArrayList<>(filterByScope(records, request));
        records.sort(Comparator.comparing((EduRefund r) ->
                        r.getReviewedAt() != null ? r.getReviewedAt() : r.getCreatedAt(),
                Comparator.nullsLast(Comparator.reverseOrder())));
        return records;
    }

    private List<EduRefund> filterByScope(List<EduRefund> records, DataRequest request) {
        if (request.campusId() == null && request.scopedStudentIds() == null) {
            return records;
        }
        Map<Long, Student> students = students(request.orgId());
        return records.stream().filter(refund -> {
            Student student = refund.getStudentId() == null ? null : students.get(refund.getStudentId());
            if (request.campusId() != null
                    && (student == null || !Objects.equals(student.getCampusId(), request.campusId()))) {
                return false;
            }
            return request.scopedStudentIds() == null
                    || (refund.getStudentId() != null && request.scopedStudentIds().contains(refund.getStudentId()));
        }).toList();
    }

    private List<Lesson> lessons(DataRequest request) {
        return lessonMapper.selectList(new LambdaQueryWrapper<Lesson>()
                .eq(Lesson::getOrgId, request.orgId())
                .eq(request.campusId() != null, Lesson::getCampusId, request.campusId())
                .between(Lesson::getLessonDate, request.start(), request.end()));
    }

    private List<Attendance> attendances(List<Long> lessonIds) {
        List<Attendance> result = new ArrayList<>();
        for (int i = 0; i < lessonIds.size(); i += 500) {
            List<Long> chunk = lessonIds.subList(i, Math.min(i + 500, lessonIds.size()));
            result.addAll(attendanceMapper.selectList(new LambdaQueryWrapper<Attendance>()
                    .in(Attendance::getLessonId, chunk)));
        }
        return result;
    }

    private List<LessonHourLog> deductLogs(DataRequest request) {
        LambdaQueryWrapper<LessonHourLog> query = new LambdaQueryWrapper<LessonHourLog>()
                .eq(LessonHourLog::getOrgId, request.orgId())
                .eq(LessonHourLog::getType, "DEDUCT")
                .ge(LessonHourLog::getCreatedAt, request.start().atStartOfDay())
                .le(LessonHourLog::getCreatedAt, request.end().atTime(23, 59, 59));
        List<Long> scoped = request.scopedStudentIds();
        if (scoped != null) {
            if (scoped.isEmpty()) {
                return List.of();
            }
            query.in(LessonHourLog::getStudentId, scoped);
        }
        return hourLogMapper.selectList(query);
    }

    private BigDecimal consumedHours(DataRequest request) {
        return deductLogs(request).stream()
                .map(log -> BigDecimal.valueOf(Math.abs(nz(log.getHours()))))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private BigDecimal remainingHours(DataRequest request, Map<Long, Student> students) {
        List<HourPackage> packages = hourPackageMapper.selectList(new LambdaQueryWrapper<HourPackage>()
                .eq(HourPackage::getOrgId, request.orgId()));
        return packages.stream()
                .filter(pkg -> request.campusId() == null
                        || (students.get(pkg.getStudentId()) != null
                        && Objects.equals(students.get(pkg.getStudentId()).getCampusId(), request.campusId())))
                .filter(pkg -> request.scopedStudentIds() == null
                        || request.scopedStudentIds().contains(pkg.getStudentId()))
                .map(pkg -> BigDecimal.valueOf(Math.max(0,
                        nz(pkg.getTotalHours()) - nz(pkg.getUsedHours()))))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private Map<Long, Student> students(Long orgId) {
        return studentMapper.selectList(new LambdaQueryWrapper<Student>()
                        .eq(Student::getOrgId, orgId)).stream()
                .collect(Collectors.toMap(Student::getId, Function.identity(), (a, b) -> a));
    }

    private Map<Long, SysUser> users(Long orgId) {
        return userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getOrgId, orgId)).stream()
                .collect(Collectors.toMap(SysUser::getId, Function.identity(), (a, b) -> a));
    }

    private Map<String, EduMonthClose> lockedMonths(DataRequest request) {
        // 快照没有校区维度：只有全机构口径读快照，本校区 / 本人范围读实时（与页面、CSV 同口径）
        if (request.campusId() != null) {
            return new LinkedHashMap<>();
        }
        String fromMonth = YearMonth.from(request.start()).toString();
        String toMonth = YearMonth.from(request.end()).toString();
        return monthCloseMapper.selectList(new LambdaQueryWrapper<EduMonthClose>()
                        .eq(EduMonthClose::getOrgId, request.orgId())
                        .eq(EduMonthClose::getStatus, "LOCKED")
                        .ge(EduMonthClose::getMonth, fromMonth)
                        .le(EduMonthClose::getMonth, toMonth)).stream()
                .collect(Collectors.toMap(EduMonthClose::getMonth, Function.identity(), (a, b) -> a,
                        LinkedHashMap::new));
    }

    // ==================== 小工具 ====================

    private static boolean isAdjustment(EduRefund refund) {
        return refund.getIsAdjustment() != null && refund.getIsAdjustment() == 1;
    }

    private static BigDecimal nz(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    private static int nz(Integer value) {
        return value == null ? 0 : value;
    }

    private String phone(Student student, boolean mask) {
        String phone = student == null ? null : student.getParentPhone();
        if (phone == null || phone.isBlank()) {
            return null;
        }
        return mask ? PermissionService.maskPhone(phone) : phone;
    }

    private String bucketKey(LocalDate date, String granularity) {
        return switch (granularity) {
            case "month" -> YearMonth.from(date).toString();
            case "week" -> date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).toString();
            default -> date.toString();
        };
    }

    private String bucketLabel(String key, String granularity) {
        if ("week".equals(granularity)) {
            LocalDate start = LocalDate.parse(key);
            return start.format(DATE) + " ~ " + start.plusDays(6).format(DATE);
        }
        return key;
    }

    private String channelLabel(String code, Map<String, String> names) {
        if (code == null || code.isBlank()) {
            return "未标记渠道";
        }
        return names.getOrDefault(code, code);
    }

    private String ruleLabel(String rule) {
        return switch (String.valueOf(rule)) {
            case "CONSUMED" -> "按课消";
            case "ATTENDANCE" -> "按到课人次";
            case "LESSON" -> "按课时";
            default -> String.valueOf(rule);
        };
    }

    private String statusLabel(String status) {
        return switch (status) {
            case "DRAFT" -> "草稿";
            case "PENDING_REVIEW" -> "待复核";
            case "CONFIRMED" -> "已确认";
            case "PAID" -> "已发放";
            case "VOID" -> "已作废";
            case "SUPERSEDED" -> "已被替代";
            case "DONE" -> "已退款";
            case "PENDING" -> "待审批";
            case "REJECTED" -> "已驳回";
            default -> status;
        };
    }

    private static final class Bucket {
        long orderCount;
        BigDecimal gross = BigDecimal.ZERO;
        BigDecimal discount = BigDecimal.ZERO;
        BigDecimal received = BigDecimal.ZERO;
        BigDecimal refund = BigDecimal.ZERO;
        BigDecimal adjustmentRefund = BigDecimal.ZERO;

        BigDecimal net() {
            return received.subtract(refund).subtract(adjustmentRefund);
        }
    }

    private static final class Group {
        final String label;
        Long teacherId;
        long finished;
        long present;
        long absent;
        long leave;
        BigDecimal consumedHours = BigDecimal.ZERO;

        Group(String label) {
            this.label = label;
        }
    }

    private static final class FunnelGroup {
        final String label;
        long leads;
        long trials;
        long arrived;
        long signed;

        FunnelGroup(String label) {
            this.label = label;
        }
    }
}
