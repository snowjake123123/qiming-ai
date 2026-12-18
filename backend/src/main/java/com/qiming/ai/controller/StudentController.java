package com.qiming.ai.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.SubjectProfile;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.*;
import com.qiming.ai.mapper.*;
import com.qiming.ai.service.CampusService;
import com.qiming.ai.service.ParentAccountService;
import com.qiming.ai.service.PermissionService;
import com.qiming.ai.service.ReferralService;
import com.qiming.ai.service.StudentPlacementService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class StudentController {

    private final StudentMapper studentMapper;
    private final EduClassMapper classMapper;
    private final CheckinMapper checkinMapper;
    private final FeedbackMapper feedbackMapper;
    private final GrowthMetricMapper growthMapper;
    private final AssessmentMapper assessmentMapper;
    private final RenewalMapper renewalMapper;
    private final CourseMapper courseMapper;
    private final OrgMapper orgMapper;
    private final ScopeService scopeService;
    private final ParentAccountService parentAccountService;
    private final CampusService campusService;
    private final ReferralService referralService;
    private final StudentPlacementService placementService;
    private final PermissionService permissionService;
    private final com.qiming.ai.wecom.WecomReadService readService;

    @GetMapping("/students")
    public Result<List<Map<String, Object>>> list(@RequestParam(required = false) String keyword,
                                                  @RequestParam(required = false) String status,
                                                  @RequestParam(required = false) Long classId,
                                                  @RequestParam(required = false) Boolean unassigned,
                                                  @RequestParam(required = false) Long page,
                                                  @RequestParam(required = false) Long size) {
        if (page != null && page < 1) {
            throw new BizException(400, "页码从 1 开始");
        }
        if (size != null && (size < 1 || size > 100)) {
            throw new BizException(400, "每页数量需在 1~100 之间");
        }
        LambdaQueryWrapper<Student> query = new LambdaQueryWrapper<Student>()
                .eq(Student::getOrgId, UserContext.orgId());
        Long campus = scopeService.campusFilter();
        if (campus != null) {
            query.eq(Student::getCampusId, campus);
        }
        if (keyword != null && !keyword.isBlank()) {
            query.and(w -> w.like(Student::getName, keyword).or().like(Student::getParentName, keyword));
        }
        if (status != null && !status.isBlank() && !"ALL".equals(status)) {
            query.eq(Student::getStatus, status);
        }
        if (classId != null) {
            query.eq(Student::getClassId, classId);
        }
        boolean onlyUnassigned = Boolean.TRUE.equals(unassigned);
        if (onlyUnassigned) {
            query.isNull(Student::getClassId);
            // 未分班视图只服务在读学员：已流失学员待分班没有意义，且会连同姓名手机号暴露给非责任老师
            query.ne(Student::getStatus, "LOST");
        }
        // 数据权限与详情接口保持同一口径：老师只能看自己班级的学员，销售只能看自己负责的学员。
        // 早期「未分班」视图为了能看到待分班学员放开了老师过滤，导致列表返回全机构名单（含已流失学员）
        List<Long> visible = scopeService.businessVisibleStudentIds();
        if (visible != null) {
            if (visible.isEmpty()) {
                return Result.ok(List.of());
            }
            query.in(Student::getId, visible);
        }
        query.orderByAsc(Student::getId);

        Map<Long, EduClass> classes = classMapper.selectList(new LambdaQueryWrapper<EduClass>()
                        .eq(EduClass::getOrgId, UserContext.orgId())).stream()
                .collect(Collectors.toMap(EduClass::getId, Function.identity()));

        List<Student> students = studentMapper.selectList(query);
        Map<Long, Map<String, Object>> parentAccounts =
                parentAccountService.views(UserContext.orgId(), students);
        // 字段级权限：角色配置 fields.studentPhone=false 时家长手机号脱敏为 138****0001
        boolean phoneVisible = permissionService.canSeeField(UserContext.orgId(),
                UserContext.get().role(), PermissionService.FIELD_STUDENT_PHONE);

        List<Map<String, Object>> items = students.stream().map(s -> {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("id", s.getId());
            view.put("name", s.getName());
            view.put("gender", s.getGender());
            view.put("birthday", s.getBirthday());
            view.put("classId", s.getClassId());
            EduClass clazz = classes.get(s.getClassId());
            view.put("className", clazz == null ? "" : clazz.getName());
            view.put("parentName", s.getParentName());
            view.put("parentPhone", phoneVisible ? s.getParentPhone() : PermissionService.maskPhone(s.getParentPhone()));
            view.put("status", s.getStatus());
            view.put("enrollEndDate", s.getEnrollEndDate());
            view.put("remainingLessons", Math.max(0,
                    (s.getTotalLessons() == null ? 0 : s.getTotalLessons())
                            - (s.getUsedLessons() == null ? 0 : s.getUsedLessons())));
            view.put("lastStudyDate", s.getLastStudyDate());
            view.put("continueSignDays", s.getContinueSignDays());
            view.put("rankLevel", s.getRankLevel());
            view.put("avatarColor", s.getAvatarColor());
            view.put("referralCode", s.getReferralCode());
            // 家长微信绑定状态：提醒触达降级链按同一个字段判断能否发企微客服消息
            view.put("bound", s.getWecomExternalUserId() != null && !s.getWecomExternalUserId().isBlank());
            view.put("parentAccount", parentAccounts.get(s.getId()));
            return view;
        }).toList();
        return Result.ok(items);
    }

    @GetMapping("/students/{id}")
    public Result<Map<String, Object>> detail(@PathVariable Long id) {
        Student student = requireStudent(id);
        EduClass clazz = student.getClassId() == null ? null : classMapper.selectById(student.getClassId());
        List<Checkin> checkins = checkinMapper.selectList(new LambdaQueryWrapper<Checkin>()
                .eq(Checkin::getStudentId, id).orderByDesc(Checkin::getCheckinDate).last("limit 10"));
        List<Feedback> feedbacks = feedbackMapper.selectList(new LambdaQueryWrapper<Feedback>()
                .eq(Feedback::getStudentId, id).orderByDesc(Feedback::getFeedbackDate).last("limit 5"));
        Assessment latestAssessment = assessmentMapper.selectOne(new LambdaQueryWrapper<Assessment>()
                .eq(Assessment::getStudentId, id).orderByDesc(Assessment::getAssessDate).last("limit 1"));
        Renewal renewal = renewalMapper.selectOne(new LambdaQueryWrapper<Renewal>()
                .eq(Renewal::getStudentId, id)
                .notIn(Renewal::getStatus, List.of("DONE", "IGNORED")).last("limit 1"));
        // 续费风险以学员当前课时与有效期实时计算：续报收款后快照不会回写，
        // 直接返回 renewal 实体就会出现「课时账户 80 节、风险区 40 节」两套数据
        Map<String, Object> renewalView = null;
        if (renewal != null) {
            int total = student.getTotalLessons() == null ? 0 : student.getTotalLessons();
            int used = student.getUsedLessons() == null ? 0 : student.getUsedLessons();
            int remaining = Math.max(0, total - used);
            long daysLeft = renewal.getDaysLeft() == null ? 0 : renewal.getDaysLeft();
            if (student.getEnrollEndDate() != null) {
                daysLeft = java.time.temporal.ChronoUnit.DAYS.between(LocalDate.now(), student.getEnrollEndDate());
            }
            String risk = daysLeft <= 7 || remaining <= 2 ? "HIGH"
                    : (daysLeft <= 30 || remaining <= 5 ? "FOCUS" : "NORMAL");
            renewalView = new LinkedHashMap<>();
            renewalView.put("id", renewal.getId());
            renewalView.put("studentId", renewal.getStudentId());
            renewalView.put("status", renewal.getStatus());
            String reason = renewal.getReason();
            if (reason != null && reason.startsWith("剩余课时") && reason.contains("报名到期")) {
                reason = "剩余课时 " + remaining + " 节，报名到期 " + daysLeft + " 天";
            }
            renewalView.put("reason", reason);
            renewalView.put("suggestion", renewal.getSuggestion());
            renewalView.put("dueDate", renewal.getDueDate());
            renewalView.put("orderId", renewal.getOrderId());
            renewalView.put("remainingLessons", remaining);
            renewalView.put("daysLeft", daysLeft);
            renewalView.put("riskLevel", risk);
        }

        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", student.getId());
        view.put("name", student.getName());
        view.put("gender", student.getGender());
        view.put("birthday", student.getBirthday());
        view.put("classId", student.getClassId());
        view.put("className", clazz == null ? "" : clazz.getName());
        view.put("courseName", clazz == null ? "" : clazz.getCourseName());
        view.put("unitName", clazz == null ? "" : clazz.getUnitName());
        view.put("parentName", student.getParentName());
        // 学员详情与列表同口径脱敏；脱敏值回写时由 apply 拦截，不会覆盖真实号码
        view.put("parentPhone", permissionService.studentPhone(UserContext.orgId(),
                UserContext.get().role(), student.getParentPhone()));
        view.put("wechatOpenid", student.getWechatOpenid());
        view.put("status", student.getStatus());
        view.put("enrollEndDate", student.getEnrollEndDate());
        view.put("totalLessons", student.getTotalLessons());
        view.put("usedLessons", student.getUsedLessons());
        view.put("owedLessons", student.getOwedLessons() == null ? 0 : student.getOwedLessons());
        view.put("lastStudyDate", student.getLastStudyDate());
        view.put("continueSignDays", student.getContinueSignDays());
        view.put("rankLevel", student.getRankLevel());
        view.put("avatarColor", student.getAvatarColor());
        view.put("checkins", checkins);
        view.put("feedbacks", feedbacks);
        view.put("assessment", latestAssessment);
        view.put("renewal", renewalView);
        view.put("growth", growthData(id));
        view.put("parentAccount", parentAccountService.view(UserContext.orgId(), id));
        return Result.ok(view);
    }

    @GetMapping("/students/{id}/growth")
    public Result<Map<String, Object>> growth(@PathVariable Long id) {
        requireStudent(id);
        return Result.ok(growthData(id));
    }

    private Map<String, Object> growthData(Long studentId) {
        Student student = studentMapper.selectById(studentId);
        SubjectProfile.Profile subject = subjectOf(student);
        List<GrowthMetric> metrics = growthMapper.selectList(new LambdaQueryWrapper<GrowthMetric>()
                .eq(GrowthMetric::getStudentId, studentId).orderByAsc(GrowthMetric::getRecordedAt));
        Map<String, Integer> latest = new LinkedHashMap<>();
        for (GrowthMetric metric : metrics) {
            latest.put(metric.getDimension(), metric.getScore());
        }
        List<Map<String, Object>> radar = subject.dimensions().stream().map(d -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("dimension", d.key());
            item.put("label", d.label());
            item.put("score", latest.getOrDefault(d.key(), 0));
            return item;
        }).toList();

        Map<LocalDate, List<GrowthMetric>> byDate = metrics.stream()
                .collect(Collectors.groupingBy(GrowthMetric::getRecordedAt, TreeMap::new, Collectors.toList()));
        List<Map<String, Object>> trend = new ArrayList<>();
        byDate.forEach((date, list) -> {
            Map<String, Object> point = new LinkedHashMap<>();
            point.put("date", date.toString());
            point.put("score", (int) Math.round(list.stream()
                    .mapToInt(GrowthMetric::getScore).average().orElse(0)));
            trend.add(point);
        });

        List<Checkin> checkins = checkinMapper.selectList(new LambdaQueryWrapper<Checkin>()
                .eq(Checkin::getStudentId, studentId).isNotNull(Checkin::getScore)
                .orderByAsc(Checkin::getCheckinDate));
        List<Map<String, Object>> checkinTrend = checkins.stream().map(c -> {
            Map<String, Object> point = new LinkedHashMap<>();
            point.put("date", c.getCheckinDate().toString());
            point.put("score", c.getScore());
            return point;
        }).toList();

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("radar", radar);
        result.put("trend", trend);
        result.put("checkinTrend", checkinTrend);
        result.put("term", metrics.isEmpty() ? "本学期" : metrics.get(0).getTerm());
        result.put("subject", subject.code());
        result.put("subjectName", subject.name());
        result.put("currentAvg", radar.stream().mapToInt(m -> (int) m.get("score")).average().orElse(0));
        return result;
    }

    public record SaveRequest(String name, String gender, LocalDate birthday, Long classId,
                              String parentName, String parentPhone, String status, LocalDate enrollEndDate,
                              Integer totalLessons, Integer usedLessons, String rankLevel, Integer continueSignDays,
                              String wechatOpenid) {
    }

    @PostMapping("/students")
    public Result<Map<String, Object>> create(@RequestBody SaveRequest request) {
        if (request.name() == null || request.name().isBlank()) {
            throw new BizException("请填写学员姓名");
        }
        Student student = new Student();
        student.setOrgId(UserContext.orgId());
        student.setCampusId(campusService.currentCampusId());
        student.setOwnerId(UserContext.userId());
        apply(student, request);
        student.setStatus(request.status() == null ? "ACTIVE" : request.status());
        student.setTotalLessons(request.totalLessons() == null ? 0 : Math.max(0, request.totalLessons()));
        student.setUsedLessons(request.usedLessons() == null ? 0 : Math.max(0, request.usedLessons()));
        student.setContinueSignDays(request.continueSignDays() == null ? 0 : request.continueSignDays());
        student.setAvatarColor(pickColor(request.name()));
        student.setCreatedAt(java.time.LocalDateTime.now());
        studentMapper.insert(student);
        refreshClassCount(student.getClassId());
        parentAccountService.ensure(student);
        referralService.ensureReferralCode(student);
        // 建档即挂负责人：已绑定企微家长时补交接基线，历史消息不算新负责人的未读
        readService.onOwnerChanged(UserContext.orgId(), student.getWecomExternalUserId(), student.getOwnerId(),
                "STUDENT_CREATE", java.time.LocalDateTime.now());
        return Result.ok(Map.of("id", student.getId()));
    }

    @PutMapping("/students/{id}")
    public Result<Map<String, Object>> update(@PathVariable Long id, @RequestBody SaveRequest request) {
        Student student = requireStudent(id);
        Long oldClassId = student.getClassId();
        // 完整表单提交时 classId=null 表示移出班级；MyBatis-Plus updateById 会忽略 null，
        // 必须用显式 set(class_id, null) 才能真正清空
        boolean clearClass = request.name() != null && request.classId() == null
                && student.getClassId() != null;
        apply(student, request);
        if (request.status() != null) student.setStatus(request.status());
        if (request.totalLessons() != null) student.setTotalLessons(Math.max(0, request.totalLessons()));
        if (request.usedLessons() != null) student.setUsedLessons(Math.max(0, request.usedLessons()));
        if (request.continueSignDays() != null) student.setContinueSignDays(request.continueSignDays());
        studentMapper.updateById(student);
        if (clearClass) {
            studentMapper.update(null, new LambdaUpdateWrapper<Student>()
                    .eq(Student::getId, student.getId())
                    .set(Student::getClassId, null));
            student.setClassId(null);
            placementService.ensurePendingClassTodo(student, UserContext.userId(), "学员已被移出班级，请重新分班");
        }
        if (!Objects.equals(oldClassId, student.getClassId())) {
            refreshClassCount(oldClassId);
            refreshClassCount(student.getClassId());
            if (student.getClassId() != null) {
                // 分班完成：这条学员的「待分班」待办自动完成，待办列表里不再挂着已完成的事
                placementService.closePendingClassTodo(student.getId());
            }
        }
        parentAccountService.ensure(student);
        return Result.ok(Map.of("id", student.getId()));
    }

    public record AssignClassRequest(Long classId) {
    }

    /**
     * 明确的分班动作：只写班级，不动其它档案字段。
     * 待办中心的「待分班」待办点进来选班就调这里，成功后同一条待办自动关闭，不用再回头点完成。
     */
    @PutMapping("/students/{id}/class")
    public Result<Map<String, Object>> assignClass(@PathVariable Long id,
                                                    @RequestBody(required = false) AssignClassRequest request) {
        // 分班影响老师能看到哪些学员、能不能排课，只开放给校长 / 招生顾问 / 平台管理员
        if (scopeService.isTeacher() || scopeService.isParent()) {
            throw new BizException(403, "只有校长、招生顾问或平台管理员可以给学员分班");
        }
        if (request == null || request.classId() == null) {
            throw new BizException("请选择要分入的班级");
        }
        Student student = requireStudent(id);
        Long oldClassId = student.getClassId();
        EduClass clazz = requireAvailableClass(request.classId(), oldClassId);
        student.setClassId(clazz.getId());
        studentMapper.updateById(student);
        refreshClassCount(oldClassId);
        refreshClassCount(clazz.getId());
        // 分班即闭环：该学员的「待分班」待办标记完成，找不到就直接跳过
        placementService.closePendingClassTodo(student.getId());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", student.getId());
        result.put("classId", clazz.getId());
        result.put("className", clazz.getName() == null ? "" : clazz.getName());
        return Result.ok(result);
    }

    /**
     * 把学员移出班级：管理员 / 招生顾问可用，移出后重新进入「待分班」并生成待办，
     * 这样班级里没有学员后可以正常解散，不会留下指向班级的孤儿学员。
     */
    @DeleteMapping("/students/{id}/class")
    public Result<Map<String, Object>> removeClass(@PathVariable Long id) {
        if (scopeService.isTeacher() || scopeService.isParent()) {
            throw new BizException(403, "只有校长、招生顾问或平台管理员可以移出学员");
        }
        Student student = requireStudent(id);
        Long oldClassId = student.getClassId();
        if (oldClassId == null) {
            return Result.ok(Map.of("id", student.getId(), "classId", "", "removed", false));
        }
        student.setClassId(null);
        // MyBatis-Plus updateById 默认忽略 null 字段，班级要用显式 set 才能真正清空
        studentMapper.update(null, new LambdaUpdateWrapper<Student>()
                .eq(Student::getId, student.getId())
                .eq(Student::getOrgId, UserContext.orgId())
                .set(Student::getClassId, null));
        refreshClassCount(oldClassId);
        placementService.ensurePendingClassTodo(student, UserContext.userId(), "管理员移出班级，待重新分班");
        return Result.ok(Map.of("id", student.getId(), "classId", "", "removed", true));
    }

    /**
     * 手动开通 / 重置家长账号，返回账号与初始密码
     */
    @PostMapping("/students/{id}/parent-account")
    public Result<Map<String, Object>> parentAccount(@PathVariable Long id) {
        Student student = requireStudent(id);
        if (student.getParentPhone() == null || student.getParentPhone().isBlank()) {
            throw new BizException("请先填写家长手机号");
        }
        return Result.ok(parentAccountService.reset(student));
    }

    /**
     * 为已有学员批量开通家长账号（只补缺失的，不改已有密码）
     */
    @PostMapping("/students/parent-accounts/backfill")
    public Result<Map<String, Object>> backfillParentAccounts() {
        if (scopeService.isTeacher() || scopeService.isSales() || scopeService.isParent()) {
            throw new BizException(403, "仅校长或平台管理员可批量开通家长账号");
        }
        List<Student> students = studentMapper.selectList(new LambdaQueryWrapper<Student>()
                .eq(Student::getOrgId, UserContext.orgId()));
        int created = 0;
        int total = 0;
        int skipped = 0;
        for (Student student : students) {
            if (student.getParentPhone() == null || student.getParentPhone().isBlank()) {
                skipped++;
                continue;
            }
            Map<String, Object> result = parentAccountService.ensure(student);
            if (Boolean.TRUE.equals(result.get("created"))) {
                created++;
            }
            if (result.get("username") != null) {
                total++;
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("created", created);
        result.put("total", total);
        result.put("skipped", skipped);
        return Result.ok(result);
    }

    private void apply(Student student, SaveRequest request) {
        if (request.name() != null && !request.name().isBlank()) student.setName(request.name().trim());
        if (request.gender() != null) student.setGender(request.gender());
        if (request.birthday() != null) student.setBirthday(request.birthday());
        if (request.classId() != null) {
            student.setClassId(requireAvailableClass(request.classId(), student.getClassId()).getId());
        }
        if (request.parentName() != null) student.setParentName(request.parentName());
        // 脱敏号码（含 *）不回写，避免把 138****0001 存成真实号码
        if (request.parentPhone() != null && !request.parentPhone().contains("*")) {
            student.setParentPhone(request.parentPhone());
        }
        if (request.wechatOpenid() != null) student.setWechatOpenid(request.wechatOpenid().trim());
        if (request.enrollEndDate() != null) student.setEnrollEndDate(request.enrollEndDate());
        if (request.rankLevel() != null) student.setRankLevel(request.rankLevel());
    }

    /**
     * 学员所属学科：班级课程优先，其次机构品类
     */
    private SubjectProfile.Profile subjectOf(Student student) {
        EduClass clazz = student == null || student.getClassId() == null
                ? null : classMapper.selectById(student.getClassId());
        Course course = clazz == null || clazz.getCourseId() == null
                ? null : courseMapper.selectById(clazz.getCourseId());
        Org org = orgMapper.selectById(UserContext.orgId());
        return SubjectProfile.resolve(course == null ? null : course.getSubject(),
                org == null ? null : org.getCategory());
    }

    /**
     * 分班校验：班级必须属于本机构，且不能超过容量。
     * 与试听转化入班的校验保持同一口径，避免一个入口能塞进满班、另一个入口被拦。
     */
    private EduClass requireAvailableClass(Long classId, Long currentClassId) {
        EduClass clazz = classMapper.selectById(classId);
        if (clazz == null || !Objects.equals(clazz.getOrgId(), UserContext.orgId())) {
            throw new BizException("班级不存在");
        }
        if (!Objects.equals(currentClassId, clazz.getId())
                && clazz.getCapacity() != null && clazz.getCapacity() > 0) {
            long inClass = studentMapper.selectCount(new LambdaQueryWrapper<Student>()
                    .eq(Student::getOrgId, UserContext.orgId())
                    .eq(Student::getClassId, clazz.getId())
                    .eq(Student::getStatus, "ACTIVE"));
            if (inClass >= clazz.getCapacity()) {
                throw new BizException("班级已满（" + inClass + "/" + clazz.getCapacity()
                        + "），请选择其他班级或先调整班级容量");
            }
        }
        return clazz;
    }

    private void refreshClassCount(Long classId) {        if (classId == null) {
            return;
        }
        EduClass clazz = classMapper.selectById(classId);
        if (clazz == null) {
            return;
        }
        // 班级人数只统计在读学员，退班 / 休学学员不再占名额
        long count = studentMapper.selectCount(new LambdaQueryWrapper<Student>()
                .eq(Student::getClassId, classId)
                .eq(Student::getOrgId, UserContext.orgId())
                .eq(Student::getStatus, "ACTIVE"));
        clazz.setStudentCount((int) count);
        classMapper.updateById(clazz);
    }

    private String pickColor(String name) {
        String[] colors = {"#17524A", "#C0452F", "#2E7D5B", "#A96B2A", "#3E5C76", "#7A4E48"};
        int index = name == null ? 0 : Math.abs(name.hashCode()) % colors.length;
        return colors[index];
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
}
