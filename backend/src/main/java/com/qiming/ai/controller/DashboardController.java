package com.qiming.ai.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.ai.AiService;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.*;
import com.qiming.ai.mapper.*;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/dashboard")
@RequiredArgsConstructor
public class DashboardController {

    private final LeadMapper leadMapper;
    private final RenewalMapper renewalMapper;
    private final CheckinMapper checkinMapper;
    private final LessonMapper lessonMapper;
    private final AttendanceMapper attendanceMapper;
    private final StudentMapper studentMapper;
    private final EduClassMapper classMapper;
    private final SysUserMapper userMapper;
    private final AiService aiService;
    private final ScopeService scopeService;

    @GetMapping("/overview")
    public Result<Map<String, Object>> overview() {
        Long orgId = UserContext.orgId();
        Long campus = scopeService.campusFilter();
        boolean boss = scopeService.isBoss() || scopeService.isPlatformAdmin();
        boolean sales = scopeService.isSales();
        boolean teacher = scopeService.isTeacher();
        String role = boss ? "FULL" : sales ? "SALES" : teacher ? "TEACHER" : "BASIC";

        List<Lead> allLeads = leadMapper.selectList(new LambdaQueryWrapper<Lead>()
                .eq(Lead::getOrgId, orgId).eq(Lead::getDeleted, 0)
                .eq(campus != null, Lead::getCampusId, campus));
        // 老师不看线索；顾问只看自己负责的线索
        List<Lead> scopedLeads = boss ? allLeads
                : sales ? allLeads.stream()
                .filter(l -> Objects.equals(l.getOwnerId(), UserContext.userId())).toList()
                : List.of();
        List<Checkin> todayCheckins = checkinMapper.selectList(new LambdaQueryWrapper<Checkin>()
                .eq(Checkin::getOrgId, orgId).eq(Checkin::getCheckinDate, LocalDate.now()));
        List<Lesson> allLessons = lessonMapper.selectList(new LambdaQueryWrapper<Lesson>()
                .eq(Lesson::getOrgId, orgId).eq(Lesson::getLessonDate, LocalDate.now())
                .eq(campus != null, Lesson::getCampusId, campus)
                .orderByAsc(Lesson::getStartTime));

        Map<Long, Student> students = studentMapper.selectList(new LambdaQueryWrapper<Student>()
                        .eq(Student::getOrgId, orgId)
                        .eq(campus != null, Student::getCampusId, campus)).stream()
                .collect(Collectors.toMap(Student::getId, Function.identity()));
        Map<Long, EduClass> classes = classMapper.selectList(new LambdaQueryWrapper<EduClass>()
                        .eq(EduClass::getOrgId, orgId)
                        .eq(campus != null, EduClass::getCampusId, campus)).stream()
                .collect(Collectors.toMap(EduClass::getId, Function.identity()));

        List<Renewal> allRenewals = renewalMapper.selectList(new LambdaQueryWrapper<Renewal>()
                        .eq(Renewal::getOrgId, orgId)
                        .notIn(Renewal::getStatus, List.of("DONE", "IGNORED"))).stream()
                .filter(r -> students.containsKey(r.getStudentId())).toList();
        if (campus != null) {
            // 打卡没有校区字段，按学员归属校区过滤
            todayCheckins = todayCheckins.stream()
                    .filter(c -> students.containsKey(c.getStudentId())).toList();
        }
        // 续费属于经营/销售数据，只有校长与平台管理员看
        List<Renewal> scopedRenewals = boss ? allRenewals : List.of();
        Map<Long, SysUser> users = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getOrgId, orgId)).stream()
                .collect(Collectors.toMap(SysUser::getId, Function.identity()));

        List<Long> visible = scopeService.visibleStudentIds();
        // 招生顾问不看打卡与课程，老师只看自己班级
        List<Checkin> scopedCheckins = boss ? todayCheckins
                : teacher && visible != null
                ? todayCheckins.stream().filter(c -> visible.contains(c.getStudentId())).toList()
                : List.of();
        List<Lesson> scopedLessons = boss ? allLessons
                : teacher ? allLessons.stream().filter(lesson -> {
                    if (Objects.equals(lesson.getTeacherId(), UserContext.userId())) {
                        return true;
                    }
                    EduClass clazz = classes.get(lesson.getClassId());
                    return clazz != null && Objects.equals(clazz.getTeacherId(), UserContext.userId());
                }).toList()
                : List.of();

        long highRisk = scopedRenewals.stream()
                .filter(r -> "HIGH".equals(liveRisk(r, students.get(r.getStudentId())))).count();
        int avgScore = (int) Math.round(scopedCheckins.stream().filter(c -> c.getScore() != null)
                .mapToInt(Checkin::getScore).average().orElse(0));
        long pendingComments = scopedCheckins.stream().filter(c -> "PENDING".equals(c.getCommentStatus())).count();
        // 待确认点评按全部待点评统计（与移动端底部「点评」气泡、PC 侧边栏同一口径），
        // 不再只看当天，否则首页显示 0 条、点评页却有 9 条
        long pendingAllComments = 0;
        if (boss) {
            Long count = checkinMapper.selectCount(new LambdaQueryWrapper<Checkin>()
                    .eq(Checkin::getOrgId, orgId)
                    .eq(Checkin::getCommentStatus, "PENDING"));
            pendingAllComments = count == null ? 0 : count;
        } else if (teacher && visible != null && !visible.isEmpty()) {
            Long count = checkinMapper.selectCount(new LambdaQueryWrapper<Checkin>()
                    .eq(Checkin::getOrgId, orgId)
                    .eq(Checkin::getCommentStatus, "PENDING")
                    .in(Checkin::getStudentId, visible));
            pendingAllComments = count == null ? 0 : count;
        }
        pendingComments = pendingAllComments;

        List<Map<String, Object>> metrics;
        if (sales) {
            long newLeads = scopedLeads.stream().filter(l -> l.getCreatedAt() != null
                    && !l.getCreatedAt().isBefore(LocalDate.now().atStartOfDay())).count();
            // 「今日待跟进」只算今天到期的，逾期单独提示；全新未联系线索归入「待首响」，避免重复计数
            long followToday = scopedLeads.stream()
                    .filter(l -> LocalDate.now().equals(l.getNextFollowDate()))
                    .filter(l -> !List.of("SIGNED", "LOST").contains(l.getStage()))
                    .filter(l -> !("NEW".equals(l.getStage()) && l.getLastFollowAt() == null)).count();
            long overdue = scopedLeads.stream().filter(l -> l.getNextFollowDate() != null
                    && l.getNextFollowDate().isBefore(LocalDate.now())
                    && !List.of("SIGNED", "LOST").contains(l.getStage())
                    && !("NEW".equals(l.getStage()) && l.getLastFollowAt() == null)).count();
            long publicPool = allLeads.stream().filter(l -> l.getOwnerId() == null
                    && !List.of("SIGNED", "LOST").contains(l.getStage())).count();
            long trial = scopedLeads.stream()
                    .filter(l -> List.of("BOOKED", "ARRIVED", "TRIAL").contains(l.getStage())).count();
            metrics = List.of(
                    metric("newLeads", "我的今日新增", newLeads, "条", "今天的线索尽量当天首响"),
                    metric("followToday", "今日待跟进", followToday, "条",
                            overdue > 0 ? "另有 " + overdue + " 条已逾期" : "暂没有到期跟进"),
                    // 逾期单独成卡：按计划跟进日期计算，公海线索不进入个人逾期
                    metric("followOverdue", "已逾期跟进", overdue, "条", "不含公海，公海只做认领提醒"),
                    metric("publicPool", "公海待认领", publicPool, "条", "去公海挑高意向线索"),
                    metric("trial", "试听进行中", trial, "人", "约到店、催到店、催转化"));
        } else if (teacher) {
            metrics = List.of(
                    metric("lessonsToday", "今日课程", scopedLessons.size(), "节", "课前先过一遍备课"),
                    metric("pendingComments", "待确认点评", pendingComments, "条", "当天点评家长感知更强"),
                    metric("checkin", "今日打卡", scopedCheckins.size(), "人", "平均 " + avgScore + " 分"),
                    metric("students", "班级学员", visible == null ? 0 : visible.size(), "人", "重点盯连续未打卡的学员"));
        } else if (boss) {
            long newLeads = scopedLeads.stream().filter(l -> l.getCreatedAt() != null
                    && !l.getCreatedAt().isBefore(LocalDate.now().atStartOfDay())).count();
            long trialArrived = scopedLeads.stream().filter(l -> List.of("ARRIVED", "TRIAL", "SIGNED").contains(l.getStage())).count();
            long renewalTodo = scopedRenewals.stream().filter(r -> "TODO".equals(r.getStatus())).count();
            long renewalContacted = scopedRenewals.stream().filter(r -> "CONTACTED".equals(r.getStatus())).count();
            metrics = List.of(
                    metric("newLeads", "今日新增线索", newLeads, "条", "+" + newLeads + " 较昨日"),
                    metric("trial", "进入试听", trialArrived, "人", "累计转化池"),
                    // 「待跟进」含已联系：避免校长以为顾问还没联系，点开续费页只有 0 条待处理
                    metric("renewalRisk", "续费风险", highRisk, "个",
                            "续费跟进中 " + scopedRenewals.size() + "（待处理 " + renewalTodo + " · 已联系 " + renewalContacted + "）"),
                    metric("checkin", "今日打卡", scopedCheckins.size(), "人", "平均 " + avgScore + " 分"));
        } else {
            metrics = List.of();
        }

        Map<String, Long> stageCount = scopedLeads.stream()
                .collect(Collectors.groupingBy(Lead::getStage, Collectors.counting()));
        List<String> stageOrder = List.of("NEW", "CONTACTED", "BOOKED", "ARRIVED", "TRIAL", "SIGNED");
        // 漏斗按「已到达该阶段」累计统计：一个已报名线索同时计入联系、约试听、到店、试听、报名，
        // 避免各阶段取当前状态导致 已报名 > 试听完成 的倒挂
        Map<String, Integer> stageIndex = new LinkedHashMap<>();
        for (int i = 0; i < stageOrder.size(); i++) {
            stageIndex.put(stageOrder.get(i), i);
        }
        List<Map<String, Object>> funnel = stageOrder.stream().map(stage -> {
            int index = stageIndex.get(stage);
            long reached = scopedLeads.stream()
                    .filter(l -> stageIndex.getOrDefault(l.getStage(), -1) >= index)
                    .count();
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("stage", stage);
            item.put("label", stageLabel(stage));
            item.put("count", reached);
            return item;
        }).toList();

        List<Map<String, Object>> lessonViews = scopedLessons.stream().map(lesson -> {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("id", lesson.getId());
            view.put("className", classes.containsKey(lesson.getClassId()) ? classes.get(lesson.getClassId()).getName() : "");
            view.put("courseName", lesson.getCourseName());
            view.put("unitName", lesson.getUnitName());
            view.put("startTime", lesson.getStartTime());
            view.put("endTime", lesson.getEndTime());
            view.put("status", lesson.getStatus());
            SysUser teacherUser = users.get(lesson.getTeacherId());
            view.put("teacherName", teacherUser == null ? "" : teacherUser.getName());
            List<Attendance> records = attendanceMapper.selectList(new LambdaQueryWrapper<Attendance>()
                    .eq(Attendance::getLessonId, lesson.getId()));
            long present = records.stream().filter(a -> "PRESENT".equals(a.getStatus())).count();
            view.put("present", present);
            // 应到人数取班级在读学员数，与学员列表 / 移动端课表同口径
            long activeCount = lesson.getClassId() == null ? records.size()
                    : students.values().stream().filter(s -> Objects.equals(s.getClassId(), lesson.getClassId())
                    && "ACTIVE".equals(s.getStatus())).count();
            view.put("total", activeCount);
            return view;
        }).toList();

        List<Map<String, Object>> renewalViews = scopedRenewals.stream()
                .sorted(Comparator.comparing(r -> LocalDate.now().plusDays(liveDays(r, students.get(r.getStudentId())))))
                .limit(5).map(r -> {
                    Map<String, Object> view = new LinkedHashMap<>();
                    Student student = students.get(r.getStudentId());
                    view.put("id", r.getId());
                    view.put("studentId", r.getStudentId());
                    view.put("studentName", student == null ? "学员" : student.getName());
                    view.put("riskLevel", liveRisk(r, student));
                    view.put("remainingLessons", liveRemaining(r, student));
                    view.put("daysLeft", liveDays(r, student));
                    // 快照型原因按实时课时 / 天数重写，避免续报后仍显示「剩余 40 节 / 0 天」
                    String reason = r.getReason();
                    if (reason != null && reason.startsWith("剩余课时") && reason.contains("报名到期")) {
                        reason = "剩余课时 " + liveRemaining(r, student) + " 节，报名到期 "
                                + liveDays(r, student) + " 天";
                    }
                    view.put("reason", reason);
                    view.put("status", r.getStatus());
                    return view;
                }).toList();

        List<Map<String, Object>> followViews = sales ? scopedLeads.stream()
                // 今日待处理 = 今日到期 + 已逾期，逾期排在最前，首页数字与列表逐条对得上
                .filter(this::needsFollowToday)
                .sorted(Comparator.comparing(Lead::getNextFollowDate))
                .limit(6).map(lead -> {
                    Map<String, Object> view = new LinkedHashMap<>();
                    view.put("id", lead.getId());
                    view.put("childName", lead.getChildName());
                    view.put("parentName", lead.getParentName());
                    view.put("phone", lead.getPhone());
                    view.put("stage", lead.getStage());
                    view.put("stageLabel", stageLabel(lead.getStage()));
                    view.put("intentLevel", lead.getIntentLevel());
                    view.put("intentScore", lead.getIntentScore());
                    view.put("nextFollowDate", lead.getNextFollowDate());
                    view.put("overdueDays", lead.getNextFollowDate() != null
                            && lead.getNextFollowDate().isBefore(LocalDate.now())
                            ? (int) java.time.temporal.ChronoUnit.DAYS.between(lead.getNextFollowDate(), LocalDate.now())
                            : 0);
                    view.put("dueToday", LocalDate.now().equals(lead.getNextFollowDate()));
                    return view;
                }).toList() : List.of();

        Map<String, Object> checkinOverview = new LinkedHashMap<>();
        checkinOverview.put("total", scopedCheckins.size());
        checkinOverview.put("pending", pendingComments);
        checkinOverview.put("avgScore", avgScore);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("role", role);
        result.put("metrics", metrics);
        result.put("funnel", funnel);
        result.put("todayLessons", lessonViews);
        result.put("renewals", renewalViews);
        result.put("todayFollows", followViews);
        result.put("checkin", checkinOverview);
        return Result.ok(result);
    }

    /**
     * 需要今天跟进的线索：下次跟进日期已到，且线索还没成交或流失
     */
    private boolean needsFollowToday(Lead lead) {
        return lead.getNextFollowDate() != null
                && !lead.getNextFollowDate().isAfter(LocalDate.now())
                && !List.of("SIGNED", "LOST").contains(lead.getStage())
                // 全新且从未联系过的线索属于「待首响」，不在今日到期 / 逾期里重复出现
                && !("NEW".equals(lead.getStage()) && lead.getLastFollowAt() == null);
    }

    /** 续费剩余课时：以学员当前课时账户为准，续费快照只做兜底 */
    private int liveRemaining(Renewal r, Student student) {
        if (student == null) {
            return r.getRemainingLessons() == null ? 0 : r.getRemainingLessons();
        }
        int total = student.getTotalLessons() == null ? 0 : student.getTotalLessons();
        int used = student.getUsedLessons() == null ? 0 : student.getUsedLessons();
        return Math.max(0, total - used);
    }

    /** 续费到期天数：以学员当前有效期为准，避免续费后快照仍是旧值 */
    private long liveDays(Renewal r, Student student) {
        if (student != null && student.getEnrollEndDate() != null) {
            return java.time.temporal.ChronoUnit.DAYS.between(LocalDate.now(), student.getEnrollEndDate());
        }
        return r.getDaysLeft() == null ? 0 : r.getDaysLeft();
    }

    /** 续费风险等级按实时课时与有效期重算，避免快照与学员详情不一致 */
    private String liveRisk(Renewal r, Student student) {
        int remaining = liveRemaining(r, student);
        long days = liveDays(r, student);
        return days <= 7 || remaining <= 2 ? "HIGH" : (days <= 30 || remaining <= 5 ? "FOCUS" : "NORMAL");
    }

    @GetMapping("/mobile-home")
    public Result<Map<String, Object>> mobileHome() {
        Result<Map<String, Object>> overview = overview();
        Map<String, Object> data = new LinkedHashMap<>(overview.getData());
        return Result.ok(data);
    }

    @GetMapping("/mobile/brief")
    public Result<Map<String, Object>> brief() {
        return Result.ok(aiService.morningBrief());
    }

    private Map<String, Object> metric(String key, String label, Object value, String unit, String hint) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("key", key);
        item.put("label", label);
        item.put("value", value);
        item.put("unit", unit);
        item.put("hint", hint);
        return item;
    }

    private String stageLabel(String stage) {
        return switch (stage) {
            case "NEW" -> "新线索";
            case "CONTACTED" -> "已联系";
            case "BOOKED" -> "已约试听";
            case "ARRIVED" -> "已到店";
            case "TRIAL" -> "试听完成";
            case "SIGNED" -> "已报名";
            case "LOST" -> "已流失";
            default -> stage;
        };
    }
}
