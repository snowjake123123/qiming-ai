package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.RevenueMath;
import com.qiming.ai.entity.Attendance;
import com.qiming.ai.entity.Campus;
import com.qiming.ai.entity.Checkin;
import com.qiming.ai.entity.EduClass;
import com.qiming.ai.entity.EduMonthClose;
import com.qiming.ai.entity.EduOrder;
import com.qiming.ai.entity.EduRefund;
import com.qiming.ai.entity.Feedback;
import com.qiming.ai.entity.Lead;
import com.qiming.ai.entity.Lesson;
import com.qiming.ai.entity.LessonHourLog;
import com.qiming.ai.entity.MktChannel;
import com.qiming.ai.entity.MktChannelScan;
import com.qiming.ai.entity.Renewal;
import com.qiming.ai.entity.Student;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.entity.Trial;
import com.qiming.ai.mapper.AttendanceMapper;
import com.qiming.ai.mapper.CampusMapper;
import com.qiming.ai.mapper.CheckinMapper;
import com.qiming.ai.mapper.EduClassMapper;
import com.qiming.ai.mapper.EduMonthCloseMapper;
import com.qiming.ai.mapper.EduOrderMapper;
import com.qiming.ai.mapper.EduRefundMapper;
import com.qiming.ai.mapper.FeedbackMapper;
import com.qiming.ai.mapper.LeadMapper;
import com.qiming.ai.mapper.LessonHourLogMapper;
import com.qiming.ai.mapper.LessonMapper;
import com.qiming.ai.mapper.MktChannelMapper;
import com.qiming.ai.mapper.MktChannelScanMapper;
import com.qiming.ai.mapper.RenewalMapper;
import com.qiming.ai.mapper.StudentMapper;
import com.qiming.ai.mapper.SysUserMapper;
import com.qiming.ai.mapper.TrialMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.StringJoiner;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * P1-8 报表导出：把教务概览、校区对比、教师绩效、班级进度、渠道 ROI 与渠道触点导出成 CSV。
 *
 * 输出统一为 UTF-8 BOM + 中文表头 + 合计行，Excel 双击打开不乱码；
 * 时间区间与校区维度都作用在查询上（不是导出后过滤），和页面上的数字保持同一口径。
 */
@Service
@RequiredArgsConstructor
public class ReportExportService {

    /** 支持的报表类型，与前端 tab 一一对应 */
    public static final List<String> TYPES = List.of(
            "overview", "campus", "teacher", "class-progress", "channel", "channel-touch");

    private final CampusMapper campusMapper;
    private final StudentMapper studentMapper;
    private final LeadMapper leadMapper;
    private final TrialMapper trialMapper;
    private final EduOrderMapper orderMapper;
    private final EduRefundMapper refundMapper;
    private final LessonMapper lessonMapper;
    private final AttendanceMapper attendanceMapper;
    private final LessonHourLogMapper hourLogMapper;
    private final RenewalMapper renewalMapper;
    private final CheckinMapper checkinMapper;
    private final FeedbackMapper feedbackMapper;
    private final EduClassMapper classMapper;
    private final SysUserMapper userMapper;
    private final MktChannelMapper channelMapper;
    private final MktChannelScanMapper scanMapper;
    private final EduMonthCloseMapper monthCloseMapper;

    private record Range(LocalDate start, LocalDate end) {
    }

    /** 导出结果：文件名与 CSV 内容 */
    public record ExportFile(String fileName, byte[] content) {
    }

    public ExportFile export(Long orgId, String type, LocalDate start, LocalDate end, Long campusId) {
        String key = type == null || type.isBlank() ? "overview" : type.trim().toLowerCase();
        if (!TYPES.contains(key)) {
            throw new BizException("不支持的报表类型：" + type + "（可选：教务概览 / 校区对比 / 教师绩效 / 班级进度 / 渠道 ROI / 渠道触点）");
        }
        Range range = new Range(start, end);
        List<String> lines = switch (key) {
            case "campus" -> campusRows(orgId, range, campusId);
            case "teacher" -> teacherRows(orgId, range, campusId);
            case "class-progress" -> classProgressRows(orgId, campusId);
            case "channel" -> channelRows(orgId, range, campusId);
            case "channel-touch" -> channelTouchRows(orgId, range, campusId);
            default -> overviewRows(orgId, range, campusId);
        };
        String fileName = "reports-" + key + "-" + LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE) + ".csv";
        return new ExportFile(fileName, csvBytes(lines));
    }

    // ==================== 教务概览 ====================

    private List<String> overviewRows(Long orgId, Range range, Long campusId) {
        List<String> lines = new ArrayList<>();
        lines.add(row("报表", "教务概览"));
        lines.add(row("统计区间", range.start() + " 至 " + range.end()));
        lines.add(row("统计范围", campusLabel(orgId, campusId)));
        lines.add("");
        lines.add(row("指标", "数值"));

        List<EduOrder> orders = orderMapper.selectList(new LambdaQueryWrapper<EduOrder>()
                .eq(EduOrder::getOrgId, orgId)
                .eq(campusId != null, EduOrder::getCampusId, campusId)
                .ge(EduOrder::getCreatedAt, range.start().atStartOfDay())
                .le(EduOrder::getCreatedAt, range.end().atTime(23, 59, 59)));
        // 退费按归属期（entry_month）归集；调整期单单独统计，不回改历史月
        String fromMonth = java.time.YearMonth.from(range.start()).toString();
        String toMonth = java.time.YearMonth.from(range.end()).toString();
        List<EduRefund> attributedRefunds = refundMapper.selectList(new LambdaQueryWrapper<EduRefund>()
                .eq(EduRefund::getOrgId, orgId)
                .eq(EduRefund::getStatus, "DONE")
                .ge(EduRefund::getEntryMonth, fromMonth)
                .le(EduRefund::getEntryMonth, toMonth));
        BigDecimal adjustmentTotal = BigDecimal.ZERO;
        List<EduRefund> doneRefunds = new ArrayList<>();
        for (EduRefund refund : attributedRefunds) {
            if (refund.getIsAdjustment() != null && refund.getIsAdjustment() == 1) {
                adjustmentTotal = adjustmentTotal.add(nz(refund.getAmount()));
            } else {
                doneRefunds.add(refund);
            }
        }
        Set<Long> refundedOrderIds = doneRefunds.stream().map(EduRefund::getOrderId).collect(Collectors.toSet());
        BigDecimal refunded = doneRefunds.stream().map(item -> nz(item.getAmount()))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        Map<Long, BigDecimal> recordedRefund = new java.util.HashMap<>();
        for (EduRefund refund : doneRefunds) {
            recordedRefund.merge(refund.getOrderId(), nz(refund.getAmount()), BigDecimal::add);
        }
        BigDecimal receivable = BigDecimal.ZERO;
        BigDecimal received = BigDecimal.ZERO;
        BigDecimal unpaid = BigDecimal.ZERO;
        int orderCount = 0;
        // 锁定月快照没有校区维度：仅全机构口径（campusId == null）读快照，本校区读实时，与页面 / PDF 同口径
        Map<String, EduMonthClose> lockedMonths = new java.util.LinkedHashMap<>();
        if (campusId == null) {
            for (EduMonthClose close : monthCloseMapper.selectList(new LambdaQueryWrapper<EduMonthClose>()
                    .eq(EduMonthClose::getOrgId, orgId)
                    .eq(EduMonthClose::getStatus, "LOCKED")
                    .ge(EduMonthClose::getMonth, fromMonth)
                    .le(EduMonthClose::getMonth, toMonth))) {
                lockedMonths.put(close.getMonth(), close);
            }
        }
        for (EduOrder order : orders) {
            BigDecimal orderRefunded = RevenueMath.refundedOf(order, recordedRefund.get(order.getId()));
            // 应收 = 原价 − 优惠 − 退费，实收为退款后净额，应收 − 实收 = 欠费
            BigDecimal net = nz(order.getAmount()).subtract(nz(order.getDiscount()))
                    .subtract(orderRefunded).max(BigDecimal.ZERO);
            boolean monthLocked = lockedMonths.containsKey(
                    com.qiming.ai.service.MonthCloseService.monthOf(order.getCreatedAt()));
            if ("REFUNDED".equals(order.getStatus())) {
                // 历史数据可能只有订单状态没有退费单，避免漏统计
                if (!refundedOrderIds.contains(order.getId()) && !monthLocked) {
                    refunded = refunded.add(net);
                }
            } else if (!"CANCELLED".equals(order.getStatus())) {
                BigDecimal orderReceived = RevenueMath.receivedOf(order, recordedRefund.get(order.getId()));
                if (!monthLocked) {
                    orderCount++;
                    received = received.add(orderReceived);
                }
                receivable = receivable.add(net);
                unpaid = unpaid.add(net.subtract(orderReceived).max(BigDecimal.ZERO));
            }
        }
        // 锁定月以快照为准：实收、退费、有效订单数都不再用实时值
        for (EduMonthClose close : lockedMonths.values()) {
            refunded = refunded.add(nz(close.getRefunded()));
            received = received.add(nz(close.getNetReceived()));
            orderCount += close.getOrderCount() == null ? 0 : close.getOrderCount();
        }

        List<Lesson> lessons = lessonMapper.selectList(new LambdaQueryWrapper<Lesson>()
                .eq(Lesson::getOrgId, orgId)
                .eq(campusId != null, Lesson::getCampusId, campusId)
                .between(Lesson::getLessonDate, range.start(), range.end()));
        long finishedLessons = lessons.stream().filter(item -> "FINISHED".equals(item.getStatus())).count();
        List<Long> lessonIds = lessons.stream().map(Lesson::getId).toList();
        List<Attendance> attendances = lessonIds.isEmpty() ? List.of()
                : attendanceMapper.selectList(new LambdaQueryWrapper<Attendance>()
                .in(Attendance::getLessonId, lessonIds));
        long present = attendances.stream().filter(item -> "PRESENT".equals(item.getStatus())).count();
        long absent = attendances.stream().filter(item -> "ABSENT".equals(item.getStatus())).count();
        long leave = attendances.stream().filter(item -> "LEAVE".equals(item.getStatus())).count();

        List<Long> campusStudentIds = campusId == null ? null
                : studentMapper.selectList(new LambdaQueryWrapper<Student>()
                        .eq(Student::getOrgId, orgId).eq(Student::getCampusId, campusId))
                .stream().map(Student::getId).toList();
        List<Renewal> renewals = campusStudentIds != null && campusStudentIds.isEmpty() ? List.of()
                : renewalMapper.selectList(new LambdaQueryWrapper<Renewal>()
                .eq(Renewal::getOrgId, orgId)
                .in(campusStudentIds != null, Renewal::getStudentId,
                        campusStudentIds == null ? List.of() : campusStudentIds)
                .ge(Renewal::getCreatedAt, range.start().atStartOfDay())
                .le(Renewal::getCreatedAt, range.end().atTime(23, 59, 59)));
        long renewalDone = renewals.stream().filter(item -> "DONE".equals(item.getStatus())).count();

        List<LessonHourLog> deducts = campusStudentIds != null && campusStudentIds.isEmpty() ? List.of()
                : hourLogMapper.selectList(new LambdaQueryWrapper<LessonHourLog>()
                .eq(LessonHourLog::getOrgId, orgId)
                .eq(LessonHourLog::getType, "DEDUCT")
                .in(campusStudentIds != null, LessonHourLog::getStudentId,
                        campusStudentIds == null ? List.of() : campusStudentIds));
        long consumed = deducts.stream()
                .filter(item -> item.getCreatedAt() != null
                        && !item.getCreatedAt().toLocalDate().isBefore(range.start())
                        && !item.getCreatedAt().toLocalDate().isAfter(range.end()))
                .count();

        List<Student> students = studentMapper.selectList(new LambdaQueryWrapper<Student>()
                .eq(Student::getOrgId, orgId)
                .eq(campusId != null, Student::getCampusId, campusId)
                .ne(Student::getStatus, "LOST"));
        long warnCount = students.stream().filter(item -> remaining(item) <= 5).count();

        Map<Long, SysUser> users = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getOrgId, orgId)).stream()
                .collect(Collectors.toMap(SysUser::getId, Function.identity(), (a, b) -> a));
        Map<Long, Long> finishedByTeacher = lessons.stream()
                .filter(item -> item.getTeacherId() != null && "FINISHED".equals(item.getStatus()))
                .collect(Collectors.groupingBy(Lesson::getTeacherId, Collectors.counting()));
        Map<Long, Long> plannedByTeacher = lessons.stream()
                .filter(item -> item.getTeacherId() != null)
                .collect(Collectors.groupingBy(Lesson::getTeacherId, Collectors.counting()));

        lines.add(row("应收金额(元)", money(receivable)));
        lines.add(row("实收金额(元)", money(received)));
        lines.add(row("欠费金额(元)", money(unpaid)));
        lines.add(row("退费金额(元)", money(refunded)));
        lines.add(row("调整期净额(元)", money(adjustmentTotal.negate())));
        lines.add(row("合计净营收(元)", money(received.subtract(adjustmentTotal))));
        lines.add(row("有效订单数", orderCount));
        lines.add(row("全部订单数", orders.size()));
        lines.add(row("排课节次", lessons.size()));
        lines.add(row("已结束课次", finishedLessons));
        lines.add(row("消课节次", consumed));
        lines.add(row("应到人次", present + absent + leave));
        lines.add(row("到课人次", present));
        lines.add(row("缺勤人次", absent));
        lines.add(row("请假人次", leave));
        lines.add(row("出勤率(%)", rate(present, present + absent + leave)));
        lines.add(row("续费任务数", renewals.size()));
        lines.add(row("续费完成数", renewalDone));
        lines.add(row("续费率(%)", rate(renewalDone, renewals.size())));
        lines.add(row("课时预警学员数", warnCount));
        lines.add("");
        lines.add(row("老师", "已结束课次", "排课总数"));
        long finishedSum = 0;
        long plannedSum = 0;
        List<Long> teacherIds = finishedByTeacher.entrySet().stream()
                .sorted((a, b) -> Long.compare(b.getValue(), a.getValue()))
                .map(Map.Entry::getKey).toList();
        for (Long teacherId : teacherIds) {
            long finished = finishedByTeacher.getOrDefault(teacherId, 0L);
            long planned = plannedByTeacher.getOrDefault(teacherId, 0L);
            SysUser teacher = users.get(teacherId);
            finishedSum += finished;
            plannedSum += planned;
            lines.add(row(teacher == null ? "老师" : teacher.getName(), finished, planned));
        }
        lines.add(row("合计", finishedSum, plannedSum));
        return lines;
    }

    // ==================== 多校区对比 ====================

    private List<String> campusRows(Long orgId, Range range, Long campusId) {
        List<Campus> campuses = campusMapper.selectList(new LambdaQueryWrapper<Campus>()
                .eq(Campus::getOrgId, orgId)
                .eq(campusId != null, Campus::getId, campusId)
                .orderByAsc(Campus::getSortNo).orderByAsc(Campus::getId));
        List<Student> students = studentMapper.selectList(new LambdaQueryWrapper<Student>()
                .eq(Student::getOrgId, orgId).ne(Student::getStatus, "LOST"));
        Map<Long, Long> studentCount = students.stream().filter(item -> item.getCampusId() != null)
                .collect(Collectors.groupingBy(Student::getCampusId, Collectors.counting()));
        Map<Long, Long> studentCampus = students.stream().filter(item -> item.getCampusId() != null)
                .collect(Collectors.toMap(Student::getId, Student::getCampusId, (a, b) -> a));

        List<Lead> leads = leadMapper.selectList(new LambdaQueryWrapper<Lead>()
                .eq(Lead::getOrgId, orgId)
                .ge(Lead::getCreatedAt, range.start().atStartOfDay())
                .le(Lead::getCreatedAt, range.end().atTime(23, 59, 59)));
        Map<Long, Long> leadCount = leads.stream().filter(item -> item.getCampusId() != null)
                .collect(Collectors.groupingBy(Lead::getCampusId, Collectors.counting()));

        List<Trial> trials = trialMapper.selectList(new LambdaQueryWrapper<Trial>()
                .eq(Trial::getOrgId, orgId)
                .between(Trial::getTrialDate, range.start(), range.end()));
        Map<Long, Long> trialCount = trials.stream().filter(item -> item.getCampusId() != null)
                .collect(Collectors.groupingBy(Trial::getCampusId, Collectors.counting()));

        List<EduOrder> orders = orderMapper.selectList(new LambdaQueryWrapper<EduOrder>()
                .eq(EduOrder::getOrgId, orgId)
                .ge(EduOrder::getCreatedAt, range.start().atStartOfDay())
                .le(EduOrder::getCreatedAt, range.end().atTime(23, 59, 59)));
        Map<Long, BigDecimal> receivedByCampus = new HashMap<>();
        Map<Long, Long> orderCountByCampus = new HashMap<>();
        for (EduOrder order : orders) {
            if ("CANCELLED".equals(order.getStatus())) {
                continue;
            }
            Long id = order.getCampusId();
            if (id == null && order.getStudentId() != null) {
                id = studentCampus.get(order.getStudentId());
            }
            if (id == null) {
                continue;
            }
            receivedByCampus.merge(id, nz(order.getPaid()), BigDecimal::add);
            orderCountByCampus.merge(id, 1L, Long::sum);
        }

        List<Lesson> lessons = lessonMapper.selectList(new LambdaQueryWrapper<Lesson>()
                .eq(Lesson::getOrgId, orgId)
                .between(Lesson::getLessonDate, range.start(), range.end()));
        Map<Long, Long> lessonCampus = lessons.stream().filter(item -> item.getCampusId() != null)
                .collect(Collectors.toMap(Lesson::getId, Lesson::getCampusId, (a, b) -> a));
        List<Attendance> attendances = lessons.isEmpty() ? List.of()
                : attendanceMapper.selectList(new LambdaQueryWrapper<Attendance>()
                .in(Attendance::getLessonId, lessons.stream().map(Lesson::getId).toList()));
        Map<Long, long[]> attendanceByCampus = new HashMap<>();
        for (Attendance attendance : attendances) {
            Long id = lessonCampus.get(attendance.getLessonId());
            if (id == null || !Set.of("PRESENT", "ABSENT", "LEAVE").contains(attendance.getStatus())) {
                continue;
            }
            long[] stat = attendanceByCampus.computeIfAbsent(id, key -> new long[2]);
            stat[1]++;
            if ("PRESENT".equals(attendance.getStatus())) {
                stat[0]++;
            }
        }

        List<Renewal> renewals = renewalMapper.selectList(new LambdaQueryWrapper<Renewal>()
                .eq(Renewal::getOrgId, orgId)
                .ge(Renewal::getCreatedAt, range.start().atStartOfDay())
                .le(Renewal::getCreatedAt, range.end().atTime(23, 59, 59)));
        Map<Long, long[]> renewalByCampus = new HashMap<>();
        for (Renewal renewal : renewals) {
            Long id = renewal.getStudentId() == null ? null : studentCampus.get(renewal.getStudentId());
            if (id == null) {
                continue;
            }
            long[] stat = renewalByCampus.computeIfAbsent(id, key -> new long[2]);
            stat[1]++;
            if ("DONE".equals(renewal.getStatus())) {
                stat[0]++;
            }
        }

        List<String> lines = new ArrayList<>();
        lines.add(row("校区", "在读学员", "新线索", "试听", "订单数", "实收(元)",
                "续费任务数", "续费完成数", "续费率(%)", "出勤率(%)"));
        long totalStudents = 0;
        long totalLeads = 0;
        long totalTrials = 0;
        long totalOrders = 0;
        BigDecimal totalReceived = BigDecimal.ZERO;
        long totalRenewal = 0;
        long totalRenewalDone = 0;
        long totalAttendance = 0;
        long totalPresent = 0;
        for (Campus campus : campuses) {
            Long id = campus.getId();
            long campusStudents = studentCount.getOrDefault(id, 0L);
            long campusLeads = leadCount.getOrDefault(id, 0L);
            long campusTrials = trialCount.getOrDefault(id, 0L);
            long campusOrders = orderCountByCampus.getOrDefault(id, 0L);
            BigDecimal campusReceived = receivedByCampus.getOrDefault(id, BigDecimal.ZERO);
            long[] renewal = renewalByCampus.getOrDefault(id, new long[2]);
            long[] attendance = attendanceByCampus.getOrDefault(id, new long[2]);
            totalStudents += campusStudents;
            totalLeads += campusLeads;
            totalTrials += campusTrials;
            totalOrders += campusOrders;
            totalReceived = totalReceived.add(campusReceived);
            totalRenewal += renewal[1];
            totalRenewalDone += renewal[0];
            totalAttendance += attendance[1];
            totalPresent += attendance[0];
            lines.add(row(campus.getName(), campusStudents, campusLeads, campusTrials, campusOrders,
                    money(campusReceived), renewal[1], renewal[0], rate(renewal[0], renewal[1]),
                    rate(attendance[0], attendance[1])));
        }
        lines.add(row("合计（" + campuses.size() + " 个校区）", totalStudents, totalLeads, totalTrials, totalOrders,
                money(totalReceived), totalRenewal, totalRenewalDone, rate(totalRenewalDone, totalRenewal),
                rate(totalPresent, totalAttendance)));
        return lines;
    }

    // ==================== 教师绩效 ====================

    private List<String> teacherRows(Long orgId, Range range, Long campusId) {
        Map<Long, SysUser> users = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getOrgId, orgId)
                        .ne(SysUser::getRole, "PARENT")).stream()
                .collect(Collectors.toMap(SysUser::getId, Function.identity(), (a, b) -> a));
        List<EduClass> classes = classMapper.selectList(new LambdaQueryWrapper<EduClass>()
                .eq(EduClass::getOrgId, orgId)
                .eq(campusId != null, EduClass::getCampusId, campusId));
        Map<Long, List<EduClass>> classesByTeacher = classes.stream()
                .filter(item -> item.getTeacherId() != null)
                .collect(Collectors.groupingBy(EduClass::getTeacherId));
        Map<Long, List<Student>> studentsByClass = studentMapper.selectList(new LambdaQueryWrapper<Student>()
                        .eq(Student::getOrgId, orgId).isNotNull(Student::getClassId)).stream()
                .collect(Collectors.groupingBy(Student::getClassId));

        List<Lesson> lessons = lessonMapper.selectList(new LambdaQueryWrapper<Lesson>()
                .eq(Lesson::getOrgId, orgId)
                .eq(campusId != null, Lesson::getCampusId, campusId)
                .between(Lesson::getLessonDate, range.start(), range.end()));
        List<Attendance> attendances = lessons.isEmpty() ? List.of()
                : attendanceMapper.selectList(new LambdaQueryWrapper<Attendance>()
                .in(Attendance::getLessonId, lessons.stream().map(Lesson::getId).toList()));
        Map<Long, List<Attendance>> attendanceByLesson = attendances.stream()
                .collect(Collectors.groupingBy(Attendance::getLessonId));
        List<Checkin> checkins = checkinMapper.selectList(new LambdaQueryWrapper<Checkin>()
                .eq(Checkin::getOrgId, orgId)
                .between(Checkin::getCheckinDate, range.start(), range.end()));
        Map<Long, List<Checkin>> checkinsByStudent = checkins.stream()
                .collect(Collectors.groupingBy(Checkin::getStudentId));
        List<Feedback> feedbacks = feedbackMapper.selectList(new LambdaQueryWrapper<Feedback>()
                .eq(Feedback::getOrgId, orgId)
                .between(Feedback::getFeedbackDate, range.start(), range.end()));

        Set<Long> teacherIds = new LinkedHashSet<>(classesByTeacher.keySet());
        lessons.stream().map(Lesson::getTeacherId).filter(Objects::nonNull).forEach(teacherIds::add);

        List<String> lines = new ArrayList<>();
        lines.add(row("老师", "角色", "班级数", "在读学员", "已结束课次", "排课总数",
                "课时数", "出勤率(%)", "打卡均分", "反馈数"));
        long totalClasses = 0;
        long totalStudents = 0;
        long totalFinished = 0;
        long totalPlanned = 0;
        long totalHours = 0;
        long totalMarked = 0;
        long totalPresent = 0;
        long totalCheckins = 0;
        double scoreSum = 0;
        long totalFeedback = 0;
        int teacherCount = 0;
        for (Long teacherId : teacherIds) {
            SysUser teacher = users.get(teacherId);
            if (teacher == null) {
                continue;
            }
            List<Lesson> own = lessons.stream()
                    .filter(item -> Objects.equals(item.getTeacherId(), teacherId)).toList();
            long finished = own.stream().filter(item -> "FINISHED".equals(item.getStatus())).count();
            long hours = own.stream().mapToLong(item -> minutes(item.getStartTime(), item.getEndTime())).sum() / 60;
            long marked = 0;
            long present = 0;
            for (Lesson lesson : own) {
                for (Attendance item : attendanceByLesson.getOrDefault(lesson.getId(), List.of())) {
                    if (!Set.of("PRESENT", "ABSENT", "LEAVE").contains(item.getStatus())) {
                        continue;
                    }
                    marked++;
                    if ("PRESENT".equals(item.getStatus())) {
                        present++;
                    }
                }
            }
            List<Student> myStudents = classesByTeacher.getOrDefault(teacherId, List.of()).stream()
                    .flatMap(item -> studentsByClass.getOrDefault(item.getId(), List.of()).stream()).toList();
            List<Checkin> myCheckins = myStudents.stream()
                    .flatMap(item -> checkinsByStudent.getOrDefault(item.getId(), List.of()).stream()).toList();
            double avgScore = myCheckins.stream().filter(item -> item.getScore() != null)
                    .mapToInt(Checkin::getScore).average().orElse(0);
            long feedbackCount = feedbacks.stream()
                    .filter(item -> Objects.equals(item.getTeacherId(), teacherId)).count();

            teacherCount++;
            totalClasses += classesByTeacher.getOrDefault(teacherId, List.of()).size();
            totalStudents += myStudents.size();
            totalFinished += finished;
            totalPlanned += own.size();
            totalHours += hours;
            totalMarked += marked;
            totalPresent += present;
            totalCheckins += myCheckins.size();
            totalFeedback += feedbackCount;
            scoreSum += avgScore * myCheckins.size();

            lines.add(row(teacher.getName(), roleLabel(teacher.getRole()),
                    classesByTeacher.getOrDefault(teacherId, List.of()).size(), myStudents.size(),
                    finished, own.size(), hours, rate(present, marked),
                    myCheckins.isEmpty() ? "—" : String.valueOf(oneDecimal(avgScore)), feedbackCount));
        }
        lines.add(row("合计（" + teacherCount + " 位老师）", "", totalClasses, totalStudents, totalFinished,
                totalPlanned, totalHours, rate(totalPresent, totalMarked),
                totalCheckins == 0 ? "—" : String.valueOf(oneDecimal(scoreSum / totalCheckins)), totalFeedback));
        return lines;
    }

    // ==================== 班级进度（满班率） ====================

    private List<String> classProgressRows(Long orgId, Long campusId) {
        List<EduClass> classes = classMapper.selectList(new LambdaQueryWrapper<EduClass>()
                .eq(EduClass::getOrgId, orgId)
                .eq(campusId != null, EduClass::getCampusId, campusId)
                .orderByAsc(EduClass::getId));
        Map<Long, Long> counts = studentMapper.selectList(new LambdaQueryWrapper<Student>()
                        .eq(Student::getOrgId, orgId).ne(Student::getStatus, "LOST")
                        .isNotNull(Student::getClassId))
                .stream().collect(Collectors.groupingBy(Student::getClassId, Collectors.counting()));
        Map<Long, String> teachers = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getOrgId, orgId)).stream()
                .collect(Collectors.toMap(SysUser::getId, SysUser::getName, (a, b) -> a));
        Map<Long, String> campusNames = campusMapper.selectList(new LambdaQueryWrapper<Campus>()
                        .eq(Campus::getOrgId, orgId)).stream()
                .collect(Collectors.toMap(Campus::getId, Campus::getName, (a, b) -> a));

        List<String> lines = new ArrayList<>();
        lines.add(row("班级", "校区", "老师", "课程", "满班人数", "在读人数", "满班率(%)", "状态"));
        long totalCapacity = 0;
        long totalStudents = 0;
        int full = 0;
        int low = 0;
        for (EduClass clazz : classes) {
            int capacity = clazz.getCapacity() == null || clazz.getCapacity() <= 0 ? 12 : clazz.getCapacity();
            long count = counts.getOrDefault(clazz.getId(), 0L);
            double fillRate = capacity == 0 ? 0 : Math.round(count * 1000.0 / capacity) / 10.0;
            totalCapacity += capacity;
            totalStudents += count;
            if (fillRate >= 100) {
                full++;
            }
            if (fillRate < 50) {
                low++;
            }
            lines.add(row(clazz.getName(),
                    campusNames.getOrDefault(clazz.getCampusId(), "总部"),
                    clazz.getTeacherId() == null ? "—" : teachers.getOrDefault(clazz.getTeacherId(), "—"),
                    clazz.getCourseName() == null ? "未绑定课程" : clazz.getCourseName(),
                    capacity, count, fillRate,
                    fillRate >= 100 ? "满班" : fillRate >= 50 ? "正常" : "低满班"));
        }
        lines.add(row("合计（" + classes.size() + " 个班级）", "", "", "", totalCapacity, totalStudents,
                totalCapacity == 0 ? 0 : Math.round(totalStudents * 1000.0 / totalCapacity) / 10.0,
                "满班 " + full + " 个 / 低满班 " + low + " 个"));
        return lines;
    }

    // ==================== 渠道 ROI ====================

    private List<String> channelRows(Long orgId, Range range, Long campusId) {
        List<MktChannel> channels = channelMapper.selectList(new LambdaQueryWrapper<MktChannel>()
                .eq(MktChannel::getOrgId, orgId)
                .eq(campusId != null, MktChannel::getCampusId, campusId)
                .orderByAsc(MktChannel::getId));
        List<Lead> leads = leadMapper.selectList(new LambdaQueryWrapper<Lead>()
                .eq(Lead::getOrgId, orgId)
                .eq(campusId != null, Lead::getCampusId, campusId)
                .ge(Lead::getCreatedAt, range.start().atStartOfDay())
                .le(Lead::getCreatedAt, range.end().atTime(23, 59, 59)));
        Map<String, List<Lead>> leadsByCode = leads.stream()
                .filter(item -> item.getChannelCode() != null && !item.getChannelCode().isBlank())
                .collect(Collectors.groupingBy(item -> item.getChannelCode().toUpperCase()));
        Map<String, Set<Long>> studentsByCode = studentsByChannel(orgId, campusId);
        List<EduOrder> orders = orderMapper.selectList(new LambdaQueryWrapper<EduOrder>()
                .eq(EduOrder::getOrgId, orgId)
                .eq(campusId != null, EduOrder::getCampusId, campusId)
                .ge(EduOrder::getCreatedAt, range.start().atStartOfDay())
                .le(EduOrder::getCreatedAt, range.end().atTime(23, 59, 59)));

        List<String> lines = new ArrayList<>();
        lines.add(row("渠道", "渠道码", "状态", "投入成本(元)", "线索数", "签约数", "签约率(%)",
                "学员数", "订单数", "营收(元)", "ROI", "净收益(元)"));
        BigDecimal totalCost = BigDecimal.ZERO;
        BigDecimal totalRevenue = BigDecimal.ZERO;
        long totalLeads = 0;
        long totalSigned = 0;
        long totalStudents = 0;
        long totalOrders = 0;
        for (MktChannel channel : channels) {
            String code = channel.getCode() == null ? "" : channel.getCode().toUpperCase();
            List<Lead> related = leadsByCode.getOrDefault(code, List.of());
            long signed = related.stream().filter(item -> "SIGNED".equals(item.getStage())).count();
            Set<Long> students = studentsByCode.getOrDefault(code, Set.of());
            BigDecimal revenue = BigDecimal.ZERO;
            int orderCount = 0;
            for (EduOrder order : orders) {
                if (order.getStudentId() != null && students.contains(order.getStudentId())
                        && !"CANCELLED".equals(order.getStatus()) && !"REFUNDED".equals(order.getStatus())) {
                    revenue = revenue.add(nz(order.getPaid()));
                    orderCount++;
                }
            }
            BigDecimal cost = nz(channel.getCost());
            totalCost = totalCost.add(cost);
            totalRevenue = totalRevenue.add(revenue);
            totalLeads += related.size();
            totalSigned += signed;
            totalStudents += students.size();
            totalOrders += orderCount;
            lines.add(row(channel.getName(), channel.getCode(),
                    "ACTIVE".equals(channel.getStatus()) ? "投放中" : "已停用",
                    money(cost), related.size(), signed, rate(signed, related.size()),
                    students.size(), orderCount, money(revenue),
                    cost.compareTo(BigDecimal.ZERO) <= 0 ? "—"
                            : revenue.divide(cost, 2, RoundingMode.HALF_UP).toPlainString(),
                    money(revenue.subtract(cost))));
        }
        lines.add(row("合计（" + channels.size() + " 个渠道）", "", "", money(totalCost), totalLeads, totalSigned,
                rate(totalSigned, totalLeads), totalStudents, totalOrders, money(totalRevenue),
                totalCost.compareTo(BigDecimal.ZERO) <= 0 ? "—"
                        : totalRevenue.divide(totalCost, 2, RoundingMode.HALF_UP).toPlainString(),
                money(totalRevenue.subtract(totalCost))));
        return lines;
    }

    // ==================== 渠道触点漏斗 ====================

    private List<String> channelTouchRows(Long orgId, Range range, Long campusId) {
        List<MktChannel> channels = channelMapper.selectList(new LambdaQueryWrapper<MktChannel>()
                .eq(MktChannel::getOrgId, orgId)
                .eq(campusId != null, MktChannel::getCampusId, campusId)
                .orderByAsc(MktChannel::getId));
        List<Long> channelIds = channels.stream().map(MktChannel::getId).toList();
        List<MktChannelScan> scans = channelIds.isEmpty() ? List.of()
                : scanMapper.selectList(new LambdaQueryWrapper<MktChannelScan>()
                .eq(MktChannelScan::getOrgId, orgId)
                .in(MktChannelScan::getChannelId, channelIds)
                .ge(MktChannelScan::getCreatedAt, range.start().atStartOfDay())
                .le(MktChannelScan::getCreatedAt, range.end().atTime(23, 59, 59)));
        Map<String, List<MktChannelScan>> scansByCode = scans.stream()
                .filter(item -> item.getCode() != null && !item.getCode().isBlank())
                .collect(Collectors.groupingBy(item -> item.getCode().toUpperCase()));
        List<Lead> leads = leadMapper.selectList(new LambdaQueryWrapper<Lead>()
                .eq(Lead::getOrgId, orgId)
                .eq(campusId != null, Lead::getCampusId, campusId)
                .isNotNull(Lead::getChannelCode)
                .ge(Lead::getCreatedAt, range.start().atStartOfDay())
                .le(Lead::getCreatedAt, range.end().atTime(23, 59, 59)));
        Map<String, List<Lead>> leadsByCode = leads.stream()
                .collect(Collectors.groupingBy(item -> item.getChannelCode().toUpperCase()));
        Map<String, Set<Long>> studentsByCode = studentsByChannel(orgId, campusId);

        List<String> lines = new ArrayList<>();
        lines.add(row("渠道", "渠道码", "状态", "扫码次数", "去重触达", "新线索", "留资率(%)",
                "成交数", "签约率(%)", "累计学员"));
        long totalScans = 0;
        long totalUnique = 0;
        long totalLeads = 0;
        long totalSigned = 0;
        long totalStudents = 0;
        for (MktChannel channel : channels) {
            String code = channel.getCode() == null ? "" : channel.getCode().toUpperCase();
            List<MktChannelScan> channelScans = scansByCode.getOrDefault(code, List.of());
            Set<String> visitors = new HashSet<>();
            for (MktChannelScan scan : channelScans) {
                visitors.add(scan.getIp() == null || scan.getIp().isBlank()
                        ? "anonymous-" + scan.getId() : scan.getIp());
            }
            List<Lead> related = leadsByCode.getOrDefault(code, List.of());
            long signed = related.stream().filter(item -> "SIGNED".equals(item.getStage())).count();
            long students = studentsByCode.getOrDefault(code, Set.of()).size();
            totalScans += channelScans.size();
            totalUnique += visitors.size();
            totalLeads += related.size();
            totalSigned += signed;
            totalStudents += students;
            lines.add(row(channel.getName(), channel.getCode(),
                    "ACTIVE".equals(channel.getStatus()) ? "投放中" : "已停用",
                    channelScans.size(), visitors.size(), related.size(),
                    rate(related.size(), visitors.size()), signed, rate(signed, related.size()), students));
        }
        lines.add(row("合计（" + channels.size() + " 个渠道）", "", "", totalScans, totalUnique, totalLeads,
                rate(totalLeads, totalUnique), totalSigned, rate(totalSigned, totalLeads), totalStudents));
        return lines;
    }

    /**
     * 渠道 → 学员：历史线索里已转学员的也算这个渠道带来的
     */
    private Map<String, Set<Long>> studentsByChannel(Long orgId, Long campusId) {
        Map<String, Set<Long>> result = new HashMap<>();
        leadMapper.selectList(new LambdaQueryWrapper<Lead>()
                        .eq(Lead::getOrgId, orgId)
                        .eq(campusId != null, Lead::getCampusId, campusId)
                        .isNotNull(Lead::getChannelCode)
                        .isNotNull(Lead::getStudentId))
                .forEach(lead -> result
                        .computeIfAbsent(lead.getChannelCode().toUpperCase(), key -> new LinkedHashSet<>())
                        .add(lead.getStudentId()));
        return result;
    }

    // ==================== 小工具 ====================

    private String campusLabel(Long orgId, Long campusId) {
        if (campusId == null) {
            return "全部校区";
        }
        Campus campus = campusMapper.selectById(campusId);
        if (campus == null || !Objects.equals(campus.getOrgId(), orgId)) {
            return "全部校区";
        }
        return campus.getName();
    }

    private static long remaining(Student student) {
        int total = student.getTotalLessons() == null ? 0 : student.getTotalLessons();
        int used = student.getUsedLessons() == null ? 0 : student.getUsedLessons();
        return Math.max(0, total - used);
    }

    private static String roleLabel(String role) {
        return switch (role == null ? "" : role) {
            case "BOSS" -> "校长";
            case "SALES" -> "招生顾问";
            case "TEACHER" -> "老师";
            case "PLATFORM_ADMIN" -> "平台管理员";
            case "PARENT" -> "家长";
            default -> role == null ? "" : role;
        };
    }

    private static BigDecimal nz(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    private static String money(BigDecimal value) {
        return nz(value).setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    /** 百分比：保留一位小数，分母为 0 时返回 0 */
    private static double rate(long part, long total) {
        return total == 0 ? 0 : Math.round(part * 1000.0 / total) / 10.0;
    }

    private static double oneDecimal(double value) {
        return Math.round(value * 10) / 10.0;
    }

    private static int minutes(String start, String end) {
        try {
            String[] from = start.split(":");
            String[] to = end.split(":");
            int startMinutes = Integer.parseInt(from[0]) * 60 + Integer.parseInt(from[1]);
            int endMinutes = Integer.parseInt(to[0]) * 60 + Integer.parseInt(to[1]);
            return Math.max(0, endMinutes - startMinutes);
        } catch (Exception e) {
            return 60;
        }
    }

    private static byte[] csvBytes(List<String> lines) {
        String content = "\uFEFF" + String.join("\r\n", lines) + "\r\n";
        return content.getBytes(StandardCharsets.UTF_8);
    }

    private static String row(Object... values) {
        StringJoiner joiner = new StringJoiner(",");
        for (Object value : values) {
            joiner.add(csv(value));
        }
        return joiner.toString();
    }

    /** 含逗号 / 引号 / 换行的单元格加引号转义 */
    private static String csv(Object value) {
        if (value == null) {
            return "";
        }
        String text = String.valueOf(value);
        if (text.contains(",") || text.contains("\"") || text.contains("\n") || text.contains("\r")) {
            return "\"" + text.replace("\"", "\"\"") + "\"";
        }
        return text;
    }
}
