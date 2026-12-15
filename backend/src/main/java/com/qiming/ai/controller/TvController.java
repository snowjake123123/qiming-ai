package com.qiming.ai.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.Attendance;
import com.qiming.ai.entity.Campus;
import com.qiming.ai.entity.EduClass;
import com.qiming.ai.entity.EduOrder;
import com.qiming.ai.entity.EduRefund;
import com.qiming.ai.entity.Lead;
import com.qiming.ai.entity.Lesson;
import com.qiming.ai.entity.LessonHourLog;
import com.qiming.ai.entity.MktChannel;
import com.qiming.ai.entity.Renewal;
import com.qiming.ai.entity.Student;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.entity.Trial;
import com.qiming.ai.common.LoginUser;
import com.qiming.ai.mapper.AttendanceMapper;
import com.qiming.ai.mapper.CampusMapper;
import com.qiming.ai.mapper.EduClassMapper;
import com.qiming.ai.mapper.EduOrderMapper;
import com.qiming.ai.mapper.EduRefundMapper;
import com.qiming.ai.mapper.LeadMapper;
import com.qiming.ai.mapper.LessonHourLogMapper;
import com.qiming.ai.mapper.LessonMapper;
import com.qiming.ai.mapper.MktChannelMapper;
import com.qiming.ai.mapper.RenewalMapper;
import com.qiming.ai.mapper.StudentMapper;
import com.qiming.ai.mapper.SysUserMapper;
import com.qiming.ai.mapper.TrialMapper;
import com.qiming.ai.service.TvShareService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 独立数据大屏：给校长办公室 / 前台的投屏电视用，一次请求返回整屏指标。
 * 口径与教务报表、续费、线索、考勤保持一致（校区维度走 X-Campus-Id 或 campusId 参数），
 * 性能上全部用批量查询 + 内存聚合，单次请求固定 12~13 条 SQL，不做 N+1。
 */
@RestController
@RequestMapping("/api/tv")
@RequiredArgsConstructor
public class TvController {

    /** 课时不足阈值：剩余课时 ≤ 5 节进入风险提醒 */
    private static final int LOW_HOUR_THRESHOLD = 5;
    /** 出勤 / 到课的统计口径 */
    private static final Set<String> MARKED_STATUS = Set.of("PRESENT", "LATE", "ABSENT", "LEAVE");
    private static final Set<String> NOT_STUDYING = Set.of("LOST", "LEAVE_SCHOOL", "GRADUATED", "SUSPEND");
    private static final DateTimeFormatter DAY_LABEL = DateTimeFormatter.ofPattern("MM-dd");
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final StudentMapper studentMapper;
    private final LeadMapper leadMapper;
    private final TrialMapper trialMapper;
    private final EduOrderMapper orderMapper;
    private final EduRefundMapper refundMapper;
    private final com.qiming.ai.mapper.EduPaymentMapper paymentMapper;
    private final LessonMapper lessonMapper;
    private final AttendanceMapper attendanceMapper;
    private final LessonHourLogMapper hourLogMapper;
    private final RenewalMapper renewalMapper;
    private final EduClassMapper classMapper;
    private final SysUserMapper userMapper;
    private final MktChannelMapper channelMapper;
    private final CampusMapper campusMapper;
    private final ScopeService scopeService;
    private final TvShareService tvShareService;

    @GetMapping("/share-link")
    public Result<Map<String, Object>> shareLink() {
        requireShareManager();
        return Result.ok(tvShareService.shareLink(UserContext.orgId()));
    }

    @PostMapping("/share-link/reset")
    public Result<Map<String, Object>> resetShareLink() {
        requireShareManager();
        return Result.ok(tvShareService.reset(UserContext.orgId()));
    }

    private void requireShareManager() {
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin()) {
            throw new BizException(403, "仅校长、管理员可管理投屏链接");
        }
    }

    @GetMapping("/overview")
    public Result<Map<String, Object>> overview(@RequestParam(required = false) Long campusId,
                                                @RequestParam(required = false) Integer days,
                                                HttpServletRequest request) {
        LoginUser current = UserContext.get();
        boolean shareMode = TvShareService.ROLE_TV_SHARE.equals(current.role())
                && Boolean.TRUE.equals(request.getAttribute("qm_tv_share"));
        if (!shareMode && !scopeService.isBoss() && !scopeService.isPlatformAdmin()) {
            throw new BizException(403, "仅校长或平台管理员可查看数据大屏");
        }
        Long orgId = UserContext.orgId();
        // 投屏模式只使用 token 所属机构，强制全机构全部校区；忽略 campusId、校区请求头及任何登录身份。
        // 登录模式保持原口径：已锁定校区（校区校长 / 请求头切换）优先，请求参数不能覆盖。
        Long campus = shareMode ? null : scopeService.campusFilter();
        if (!shareMode && campus == null && campusId != null
                && (scopeService.isBoss() || scopeService.isPlatformAdmin())) {
            Campus requested = campusMapper.selectById(campusId);
            if (requested == null || !Objects.equals(requested.getOrgId(), orgId)) {
                throw new BizException(403, "无权查看该校区的数据");
            }
            campus = campusId;
        }
        int span = days == null ? 7 : Math.max(7, Math.min(30, days));
        LocalDate today = LocalDate.now();
        LocalDate rangeStart = today.minusDays(span - 1L);
        LocalDate monthStart = today.withDayOfMonth(1);
        // 线索一次拉全区间：本月新线索与近 N 天趋势共用同一份数据
        LocalDate leadFrom = monthStart.isBefore(rangeStart) ? monthStart : rangeStart;

        List<Student> students = studentMapper.selectList(new LambdaQueryWrapper<Student>()
                .eq(Student::getOrgId, orgId)
                .eq(campus != null, Student::getCampusId, campus));
        Set<Long> campusStudentIds = students.stream().map(Student::getId).collect(Collectors.toSet());
        List<Student> activeStudents = students.stream()
                .filter(s -> s.getStatus() == null || !NOT_STUDYING.contains(s.getStatus())).toList();
        long lowHourStudents = activeStudents.stream()
                .filter(s -> remainingLessons(s) <= LOW_HOUR_THRESHOLD).count();

        List<Lead> leads = leadMapper.selectList(new LambdaQueryWrapper<Lead>()
                .eq(Lead::getOrgId, orgId).eq(Lead::getDeleted, 0)
                .eq(campus != null, Lead::getCampusId, campus)
                .ge(Lead::getCreatedAt, leadFrom.atStartOfDay())
                .le(Lead::getCreatedAt, today.atTime(23, 59, 59)));
        List<Lead> rangeLeads = leads.stream()
                .filter(l -> l.getCreatedAt() != null && !l.getCreatedAt().toLocalDate().isBefore(rangeStart)).toList();
        long monthLeads = leads.stream()
                .filter(l -> l.getCreatedAt() != null && !l.getCreatedAt().toLocalDate().isBefore(monthStart)).count();
        long todayLeads = leads.stream()
                .filter(l -> l.getCreatedAt() != null && l.getCreatedAt().toLocalDate().equals(today)).count();
        // 逾期跟进是存量数据，单独走一次轻量 count，避免把历史线索全量读进内存
        long overdueLeads = leadMapper.selectCount(new LambdaQueryWrapper<Lead>()
                .eq(Lead::getOrgId, orgId).eq(Lead::getDeleted, 0)
                .eq(campus != null, Lead::getCampusId, campus)
                .lt(Lead::getNextFollowDate, today)
                .and(w -> w.isNull(Lead::getStage).or().notIn(Lead::getStage, List.of("SIGNED", "LOST"))));

        List<Trial> trials = trialMapper.selectList(new LambdaQueryWrapper<Trial>()
                .eq(Trial::getOrgId, orgId)
                .eq(campus != null, Trial::getCampusId, campus)
                .between(Trial::getTrialDate, rangeStart, today));

        List<EduOrder> orders = orderMapper.selectList(new LambdaQueryWrapper<EduOrder>()
                .eq(EduOrder::getOrgId, orgId)
                .eq(campus != null, EduOrder::getCampusId, campus)
                .ge(EduOrder::getCreatedAt, rangeStart.atStartOfDay())
                .le(EduOrder::getCreatedAt, today.atTime(23, 59, 59)));
        List<EduOrder> validOrders = orders.stream()
                .filter(o -> !"CANCELLED".equals(o.getStatus())).toList();
        List<EduOrder> enrollOrders = validOrders.stream()
                .filter(o -> "ENROLL".equals(o.getType())).toList();
        // 实收按「支付成功时间」统计，不再用「订单创建时间 + 订单累计实收」，
        // 否则跨期收款（上月开单本月到账）和退款扣减会对不上，和订单页/报表永远是两套数
        List<com.qiming.ai.entity.EduPayment> rangePayments = paymentMapper.selectList(
                new LambdaQueryWrapper<com.qiming.ai.entity.EduPayment>()
                        .eq(com.qiming.ai.entity.EduPayment::getOrgId, orgId)
                        .in(com.qiming.ai.entity.EduPayment::getStatus, List.of("PAID", "REFUNDED"))
                        .ge(com.qiming.ai.entity.EduPayment::getPaidAt, rangeStart.atStartOfDay())
                        .le(com.qiming.ai.entity.EduPayment::getPaidAt, today.atTime(23, 59, 59)));
        List<Long> paymentOrderIds = rangePayments.stream()
                .map(com.qiming.ai.entity.EduPayment::getOrderId).filter(Objects::nonNull).distinct().toList();
        Map<Long, EduOrder> paymentOrders = paymentOrderIds.isEmpty() ? Map.of()
                : orderMapper.selectBatchIds(paymentOrderIds).stream()
                .collect(Collectors.toMap(EduOrder::getId, o -> o, (a, b) -> a));
        Long campusScope = campus;
        // 实收只算 PAID 支付单：整单退费时支付单已被级联改成 REFUNDED，
        // 这里再加总一定区间内的全部支付单再减退费金额会重复扣一次，和订单页始终差一个退款额
        List<com.qiming.ai.entity.EduPayment> paidPayments = rangePayments.stream()
                .filter(p -> "PAID".equals(p.getStatus()))
                .filter(p -> campusScope == null || (p.getOrderId() != null
                        && paymentOrders.get(p.getOrderId()) != null
                        && Objects.equals(paymentOrders.get(p.getOrderId()).getCampusId(), campusScope)))
                .toList();
        BigDecimal grossReceived = paidPayments.stream()
                .map(p -> nz(p.getAmount())).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal received = paidPayments.stream()
                .map(p -> nz(p.getAmount())).reduce(BigDecimal.ZERO, BigDecimal::add);
        // 已完成的退费：单独统计用于展示，不再从实收里二次扣减
        List<EduRefund> rangeRefunds = refundMapper.selectList(new LambdaQueryWrapper<EduRefund>()
                .eq(EduRefund::getOrgId, orgId)
                .eq(EduRefund::getStatus, "DONE")
                .ge(EduRefund::getReviewedAt, rangeStart.atStartOfDay())
                .le(EduRefund::getReviewedAt, today.atTime(23, 59, 59)));
        List<EduRefund> scopedRefunds = rangeRefunds.stream()
                .filter(r -> r.getStudentId() != null && campusStudentIds.contains(r.getStudentId()))
                .toList();
        BigDecimal refunded = scopedRefunds.stream()
                .map(r -> nz(r.getAmount())).reduce(BigDecimal.ZERO, BigDecimal::add);

        // 近 N 天课次：今天的课程也在这份数据里，不再单独查一次
        List<Lesson> lessons = lessonMapper.selectList(new LambdaQueryWrapper<Lesson>()
                .eq(Lesson::getOrgId, orgId)
                .eq(campus != null, Lesson::getCampusId, campus)
                .between(Lesson::getLessonDate, rangeStart, today));
        List<Long> lessonIds = lessons.stream().map(Lesson::getId).toList();
        List<Attendance> attendances = lessonIds.isEmpty() ? List.of()
                : attendanceMapper.selectList(new LambdaQueryWrapper<Attendance>()
                .in(Attendance::getLessonId, lessonIds));
        Map<Long, List<Attendance>> attendanceByLesson = attendances.stream()
                .collect(Collectors.groupingBy(Attendance::getLessonId));
        long present = 0;
        long marked = 0;
        for (Attendance item : attendances) {
            if (!MARKED_STATUS.contains(item.getStatus())) {
                continue;
            }
            marked++;
            if ("PRESENT".equals(item.getStatus())) {
                present++;
            }
        }

        // 课消：与教务报表同一口径，按消课流水（DEDUCT）统计
        List<LessonHourLog> deductLogs = hourLogMapper.selectList(new LambdaQueryWrapper<LessonHourLog>()
                .eq(LessonHourLog::getOrgId, orgId)
                .eq(LessonHourLog::getType, "DEDUCT")
                .ge(LessonHourLog::getCreatedAt, rangeStart.atStartOfDay())
                .le(LessonHourLog::getCreatedAt, today.atTime(23, 59, 59)));
        long consumed = deductLogs.stream()
                .filter(l -> l.getStudentId() == null || campusStudentIds.contains(l.getStudentId())).count();

        // 续费：未完成任务 + 区间内新建的任务（算完成率）一次取回
        List<Renewal> renewals = renewalMapper.selectList(new LambdaQueryWrapper<Renewal>()
                .eq(Renewal::getOrgId, orgId)
                .and(w -> w.ge(Renewal::getCreatedAt, rangeStart.atStartOfDay())
                        .or().ne(Renewal::getStatus, "DONE")));
        List<Renewal> scopedRenewals = renewals.stream()
                .filter(r -> r.getStudentId() != null && campusStudentIds.contains(r.getStudentId())).toList();
        long pendingRenewals = scopedRenewals.stream()
                .filter(r -> "TODO".equals(r.getStatus()) || "CONTACTED".equals(r.getStatus())).count();
        List<Renewal> rangeRenewals = scopedRenewals.stream()
                .filter(r -> r.getCreatedAt() != null && !r.getCreatedAt().toLocalDate().isBefore(rangeStart)).toList();
        long renewalDone = rangeRenewals.stream().filter(r -> "DONE".equals(r.getStatus())).count();

        // 班级只用来补班级名与应到人数，不加校区条件：历史数据里班级没挂校区时也能正常显示
        Map<Long, EduClass> classes = classMapper.selectList(new LambdaQueryWrapper<EduClass>()
                        .eq(EduClass::getOrgId, orgId)).stream()
                .collect(Collectors.toMap(EduClass::getId, Function.identity(), (a, b) -> a));
        Map<Long, SysUser> users = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getOrgId, orgId)
                        .ne(SysUser::getRole, "PARENT")).stream()
                .collect(Collectors.toMap(SysUser::getId, Function.identity(), (a, b) -> a));
        // 渠道只用来补名称，不按校区收窄：线索已按校区过滤，没线索的渠道自然进不了榜单
        Map<String, String> channelNames = channelMapper.selectList(new LambdaQueryWrapper<MktChannel>()
                        .eq(MktChannel::getOrgId, orgId)).stream()
                .filter(c -> c.getCode() != null && !c.getCode().isBlank() && c.getName() != null)
                .collect(Collectors.toMap(c -> c.getCode().trim().toUpperCase(), MktChannel::getName, (a, b) -> a));

        List<Lesson> todayLessonList = lessons.stream()
                .filter(l -> today.equals(l.getLessonDate()))
                .sorted(Comparator.comparing((Lesson l) -> l.getStartTime() == null ? "" : l.getStartTime()))
                .toList();
        List<Map<String, Object>> todayLessons = todayLessonList.stream()
                .map(l -> lessonView(l, classes, users, attendanceByLesson))
                .toList();
        Set<Long> todayLessonIds = todayLessonList.stream().map(Lesson::getId).collect(Collectors.toSet());

        long todayAbsent = attendances.stream()
                .filter(a -> todayLessonIds.contains(a.getLessonId()))
                .filter(a -> "ABSENT".equals(a.getStatus()) || "LATE".equals(a.getStatus()))
                .count();

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("generatedAt", LocalDateTime.now().format(STAMP));
        result.put("days", span);
        result.put("campusId", campus);
        result.put("campusName", campusName(campus));
        result.put("readOnly", shareMode);
        result.put("shareMode", shareMode);
        Map<String, Object> range = new LinkedHashMap<>();
        range.put("from", rangeStart.toString());
        range.put("to", today.toString());
        result.put("range", range);

        Map<String, Object> kpi = new LinkedHashMap<>();
        kpi.put("students", activeStudents.size());
        kpi.put("newLeads", monthLeads);
        kpi.put("todayLeads", todayLeads);
        kpi.put("trials", trials.size());
        kpi.put("enrollOrders", enrollOrders.size());
        kpi.put("received", money(received));
        // 对账明细：实收、区间内总流水、退款与支付笔数，大屏和订单页按同一周期同口径核对
        kpi.put("receivedGross", money(grossReceived));
        kpi.put("refunded", money(refunded));
        kpi.put("paymentCount", paidPayments.size());
        kpi.put("consumedLessons", consumed);
        kpi.put("attendanceRate", marked == 0 ? 0 : Math.round(present * 1000.0 / marked) / 10.0);
        kpi.put("renewalPending", pendingRenewals);
        kpi.put("renewalRate", rangeRenewals.isEmpty() ? 0
                : Math.round(renewalDone * 1000.0 / rangeRenewals.size()) / 10.0);
        kpi.put("todayLessons", todayLessons.size());
        result.put("kpi", kpi);

        result.put("trend", trend(rangeStart, today, rangeLeads, trials, enrollOrders, validOrders, scopedRefunds));
        result.put("todayLessons", todayLessons);

        Map<String, Object> risks = new LinkedHashMap<>();
        risks.put("lowHoursStudents", lowHourStudents);
        risks.put("overdueLeads", overdueLeads);
        risks.put("attendanceExceptions", todayAbsent);
        risks.put("pendingRenewals", pendingRenewals);
        result.put("risks", risks);

        result.put("teacherRank", teacherRank(lessons, users));
        result.put("channelRank", channelRank(rangeLeads, channelNames));
        return Result.ok(result);
    }

    /**
     * 每日趋势：线索 / 试听 / 报名单 / 实收，四个数组与 days 一一对应
     */
    private Map<String, Object> trend(LocalDate from, LocalDate to, List<Lead> leads,
                                     List<Trial> trials, List<EduOrder> enrollOrders,
                                     List<EduOrder> paidOrders, List<EduRefund> refunds) {
        List<String> labels = new ArrayList<>();
        List<Long> leadSeries = new ArrayList<>();
        List<Long> trialSeries = new ArrayList<>();
        List<Long> enrollSeries = new ArrayList<>();
        List<BigDecimal> receivedSeries = new ArrayList<>();
        for (LocalDate day = from; !day.isAfter(to); day = day.plusDays(1)) {
            labels.add(day.format(DAY_LABEL));
            LocalDate target = day;
            leadSeries.add(leads.stream()
                    .filter(l -> l.getCreatedAt() != null && l.getCreatedAt().toLocalDate().equals(target)).count());
            trialSeries.add(trials.stream()
                    .filter(t -> target.equals(t.getTrialDate())).count());
            enrollSeries.add(enrollOrders.stream()
                    .filter(o -> o.getCreatedAt() != null && o.getCreatedAt().toLocalDate().equals(target)).count());
            // 实收按到账日期落点，没记到账时间的退回用开单时间；当天有退费的按净额扣减
            BigDecimal dayReceived = paidOrders.stream()
                    .filter(o -> paidDate(o) != null && paidDate(o).equals(target))
                    .map(o -> nz(o.getPaid())).reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal dayRefund = refunds.stream()
                    .filter(r -> r.getReviewedAt() != null && r.getReviewedAt().toLocalDate().equals(target))
                    .map(r -> nz(r.getAmount())).reduce(BigDecimal.ZERO, BigDecimal::add);
            receivedSeries.add(money(dayReceived.subtract(dayRefund).max(BigDecimal.ZERO)));
        }
        Map<String, Object> trend = new LinkedHashMap<>();
        trend.put("days", labels);
        trend.put("leads", leadSeries);
        trend.put("trials", trialSeries);
        trend.put("enrolls", enrollSeries);
        trend.put("received", receivedSeries);
        return trend;
    }

    /**
     * 老师课时排行 Top5：课次数 + 课时数（按课次起止时间累加）
     */
    private List<Map<String, Object>> teacherRank(List<Lesson> lessons, Map<Long, SysUser> users) {
        Map<Long, int[]> stat = new HashMap<>();
        for (Lesson lesson : lessons) {
            if (lesson.getTeacherId() == null) {
                continue;
            }
            int[] item = stat.computeIfAbsent(lesson.getTeacherId(), k -> new int[2]);
            item[0]++;
            item[1] += minutes(lesson.getStartTime(), lesson.getEndTime());
        }
        return stat.entrySet().stream()
                .sorted((a, b) -> Integer.compare(b.getValue()[1], a.getValue()[1]))
                .limit(5)
                .map(entry -> {
                    SysUser user = users.get(entry.getKey());
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("teacherId", entry.getKey());
                    row.put("teacherName", user == null ? "老师" : user.getName());
                    row.put("lessons", entry.getValue()[0]);
                    row.put("hours", Math.round(entry.getValue()[1] / 6.0) / 10.0);
                    return row;
                }).toList();
    }

    /**
     * 渠道转化 Top5：区间内线索数与报名数，转化率 = 报名 / 线索
     */
    private List<Map<String, Object>> channelRank(List<Lead> leads, Map<String, String> channelNames) {
        Map<String, long[]> stat = new HashMap<>();
        for (Lead lead : leads) {
            if (lead.getChannelCode() == null || lead.getChannelCode().isBlank()) {
                continue;
            }
            String code = lead.getChannelCode().trim().toUpperCase();
            long[] item = stat.computeIfAbsent(code, k -> new long[2]);
            item[0]++;
            if ("SIGNED".equals(lead.getStage())) {
                item[1]++;
            }
        }
        return stat.entrySet().stream()
                .filter(entry -> entry.getValue()[0] > 0)
                .sorted((a, b) -> {
                    if (b.getValue()[1] != a.getValue()[1]) {
                        return Long.compare(b.getValue()[1], a.getValue()[1]);
                    }
                    return Long.compare(b.getValue()[0], a.getValue()[0]);
                })
                .limit(5)
                .map(entry -> {
                    long total = entry.getValue()[0];
                    long signed = entry.getValue()[1];
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("code", entry.getKey());
                    row.put("name", channelNames.getOrDefault(entry.getKey(), entry.getKey()));
                    row.put("leads", total);
                    row.put("signed", signed);
                    row.put("rate", Math.round(signed * 1000.0 / total) / 10.0);
                    return row;
                }).toList();
    }

    private Map<String, Object> lessonView(Lesson lesson, Map<Long, EduClass> classes,
                                           Map<Long, SysUser> users,
                                           Map<Long, List<Attendance>> attendanceByLesson) {
        EduClass clazz = lesson.getClassId() == null ? null : classes.get(lesson.getClassId());
        List<Attendance> records = attendanceByLesson.getOrDefault(lesson.getId(), List.of());
        long present = records.stream()
                .filter(a -> "PRESENT".equals(a.getStatus()) || "LATE".equals(a.getStatus())).count();
        long total = records.stream().filter(a -> MARKED_STATUS.contains(a.getStatus())).count();
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", lesson.getId());
        view.put("className", clazz != null ? clazz.getName()
                : (lesson.getCourseName() == null ? "1对1 课次" : "1对1 · " + lesson.getCourseName()));
        view.put("courseName", lesson.getCourseName());
        view.put("unitName", lesson.getUnitName());
        view.put("teacherName", lesson.getTeacherId() == null ? ""
                : (users.get(lesson.getTeacherId()) == null ? "老师" : users.get(lesson.getTeacherId()).getName()));
        view.put("startTime", lesson.getStartTime());
        view.put("endTime", lesson.getEndTime());
        view.put("status", lesson.getStatus());
        view.put("present", present);
        view.put("total", clazz != null && clazz.getStudentCount() != null && clazz.getStudentCount() > 0
                ? clazz.getStudentCount() : total);
        return view;
    }

    private String campusName(Long campus) {
        if (campus == null) {
            return "全部校区";
        }
        Campus entity = campusMapper.selectById(campus);
        return entity == null ? "当前校区" : entity.getName();
    }

    private static int remainingLessons(Student student) {
        int total = student.getTotalLessons() == null ? 0 : student.getTotalLessons();
        int used = student.getUsedLessons() == null ? 0 : student.getUsedLessons();
        return Math.max(0, total - used);
    }

    private static LocalDate paidDate(EduOrder order) {
        if (order.getPaidAt() != null) {
            return order.getPaidAt().toLocalDate();
        }
        return order.getCreatedAt() == null ? null : order.getCreatedAt().toLocalDate();
    }

    private static int minutes(String start, String end) {
        try {
            String[] s = start.split(":");
            String[] e = end.split(":");
            int from = Integer.parseInt(s[0]) * 60 + Integer.parseInt(s[1]);
            int to = Integer.parseInt(e[0]) * 60 + Integer.parseInt(e[1]);
            return Math.max(0, to - from);
        } catch (Exception e) {
            return 60;
        }
    }

    private static BigDecimal nz(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    private static BigDecimal money(BigDecimal value) {
        return nz(value).setScale(2, RoundingMode.HALF_UP);
    }
}
