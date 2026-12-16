package com.qiming.ai.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.Course;
import com.qiming.ai.entity.EduClass;
import com.qiming.ai.entity.EduOrder;
import com.qiming.ai.entity.Lead;
import com.qiming.ai.entity.Student;
import com.qiming.ai.entity.SysTodo;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.entity.Trial;
import com.qiming.ai.mapper.CourseMapper;
import com.qiming.ai.mapper.EduClassMapper;
import com.qiming.ai.mapper.LeadMapper;
import com.qiming.ai.mapper.StudentMapper;
import com.qiming.ai.mapper.SysUserMapper;
import com.qiming.ai.mapper.TrialMapper;
import com.qiming.ai.service.CampusService;
import com.qiming.ai.service.EnrollmentService;
import com.qiming.ai.service.LessonConflictService;
import com.qiming.ai.service.LeadFollowupService;
import com.qiming.ai.service.ParentAccountService;
import com.qiming.ai.service.StudentPlacementService;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 试听转化：预约 → 试听 → 完成 → 一键转学员并生成报名单
 */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class TrialController {

    private final TrialMapper trialMapper;
    private final StudentMapper studentMapper;
    private final CourseMapper courseMapper;
    private final EduClassMapper classMapper;
    private final SysUserMapper userMapper;
    private final LeadMapper leadMapper;
    private final ParentAccountService parentAccountService;
    private final EnrollmentService enrollmentService;
    private final StudentPlacementService placementService;
    private final ScopeService scopeService;
    private final CampusService campusService;
    private final LessonConflictService conflictService;
    private final LeadFollowupService followupService;

    @GetMapping("/trials")
    public Result<List<Map<String, Object>>> list(@RequestParam(required = false) String status,
                                                  @RequestParam(required = false) Long leadId) {
        if (scopeService.isParent()) {
            throw new BizException(403, "家长账号不可访问试听管理");
        }
        LambdaQueryWrapper<Trial> query = new LambdaQueryWrapper<Trial>()
                .eq(Trial::getOrgId, UserContext.orgId());
        // 线索详情里的试听时间线：复用同一个列表查询，只按 leadId 收窄
        if (leadId != null) {
            query.eq(Trial::getLeadId, leadId);
        }
        if (status != null && !status.isBlank() && !"ALL".equals(status)) {
            query.eq(Trial::getStatus, status);
        }
        List<Trial> trials = trialMapper.selectList(query
                .orderByDesc(Trial::getTrialDate).orderByDesc(Trial::getStartTime)
                .orderByDesc(Trial::getId).last("limit 200"));
        Long campus = scopeService.campusFilter();
        if (campus != null) {
            // 校区隔离：校长 / 平台管理员切校区后只看该校区；
            // 招生顾问、老师额外保留本人预约、本人带试听的数据，避免自己建的单看不到
            boolean manager = scopeService.isBoss() || scopeService.isPlatformAdmin();
            Long me = UserContext.userId();
            Set<Long> leadIds = leadMapper.selectList(new LambdaQueryWrapper<Lead>()
                            .eq(Lead::getOrgId, UserContext.orgId())
                            .eq(Lead::getCampusId, campus))
                    .stream().map(Lead::getId).collect(Collectors.toSet());
            Set<Long> studentIds = studentMapper.selectList(new LambdaQueryWrapper<Student>()
                            .eq(Student::getOrgId, UserContext.orgId())
                            .eq(Student::getCampusId, campus))
                    .stream().map(Student::getId).collect(Collectors.toSet());
            // 招生顾问自己负责的线索：即使线索在别的校区也保留可见
            Set<Long> myLeadIds = scopeService.isSales()
                    ? leadMapper.selectList(new LambdaQueryWrapper<Lead>()
                            .eq(Lead::getOrgId, UserContext.orgId())
                            .eq(Lead::getOwnerId, me))
                    .stream().map(Lead::getId).collect(Collectors.toSet())
                    : Set.of();
            trials = trials.stream()
                    .filter(t -> Objects.equals(campus, t.getCampusId())
                            || (t.getLeadId() != null && leadIds.contains(t.getLeadId()))
                            || (t.getLeadId() != null && myLeadIds.contains(t.getLeadId()))
                            || (t.getStudentId() != null && studentIds.contains(t.getStudentId()))
                            || (!manager && (t.getCampusId() == null
                            || Objects.equals(t.getCreatedBy(), me)
                            || Objects.equals(t.getTeacherId(), me))))
                    .toList();
        }
        Map<Long, Course> courses = courseMapper.selectList(new LambdaQueryWrapper<Course>()
                        .eq(Course::getOrgId, UserContext.orgId())).stream()
                .collect(Collectors.toMap(Course::getId, Function.identity()));
        Map<Long, SysUser> users = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getOrgId, UserContext.orgId())).stream()
                .collect(Collectors.toMap(SysUser::getId, Function.identity()));
        return Result.ok(trials.stream()
                .map(trial -> toView(trial,
                        trial.getCourseId() == null ? null : courses.get(trial.getCourseId()),
                        trial.getTeacherId() == null ? null : users.get(trial.getTeacherId())))
                .toList());
    }

    /**
     * 试听详情：列表只给概要，详情抽屉里还要看线索、学员与备注等完整信息
     */
    @GetMapping("/trials/{id}")
    public Result<Map<String, Object>> detail(@PathVariable Long id) {
        if (scopeService.isParent()) {
            throw new BizException(403, "家长账号不可访问试听管理");
        }
        Trial trial = requireTrial(id);
        Course course = trial.getCourseId() == null ? null : courseMapper.selectById(trial.getCourseId());
        SysUser teacher = trial.getTeacherId() == null ? null : userMapper.selectById(trial.getTeacherId());
        Map<String, Object> view = toView(trial, course, teacher);
        if (trial.getLeadId() != null) {
            Lead lead = leadMapper.selectById(trial.getLeadId());
            view.put("leadName", lead == null ? "" : lead.getChildName());
            view.put("leadStage", lead == null ? "" : lead.getStage());
        }
        if (trial.getStudentId() != null) {
            Student student = studentMapper.selectById(trial.getStudentId());
            view.put("studentName", student == null ? "" : student.getName());
        }
        if (trial.getCreatedBy() != null) {
            SysUser creator = userMapper.selectById(trial.getCreatedBy());
            view.put("createdByName", creator == null ? "" : creator.getName());
        }
        return Result.ok(view);
    }

    private Map<String, Object> toView(Trial trial, Course course, SysUser teacher) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", trial.getId());
        view.put("leadId", trial.getLeadId());
        view.put("childName", trial.getChildName());
        view.put("phone", trial.getPhone());
        view.put("courseId", trial.getCourseId());
        view.put("courseName", course == null ? trial.getCourseName() : course.getName());
        view.put("teacherId", trial.getTeacherId());
        view.put("teacherName", teacher == null ? "" : teacher.getName());
        view.put("roomId", trial.getRoomId());
        view.put("trialDate", trial.getTrialDate());
        view.put("startTime", trial.getStartTime());
        view.put("endTime", trial.getEndTime());
        view.put("status", trial.getStatus());
        view.put("feedback", trial.getFeedback());
        view.put("studentId", trial.getStudentId());
        view.put("createdAt", trial.getCreatedAt());
        return view;
    }

    public record SaveRequest(Long leadId, Long courseId, String childName, String phone,
                              Long teacherId, Long roomId, String trialDate,
                              String startTime, String endTime, String feedback) {
    }

    @PostMapping("/trials")
    public Result<Map<String, Object>> create(@RequestBody SaveRequest request) {
        if (scopeService.isParent()) {
            throw new BizException(403, "家长账号不可创建试听");
        }
        String childName = request.childName() == null ? "" : request.childName().trim();
        if (childName.isEmpty()) {
            throw new BizException("请填写孩子姓名");
        }
        LocalDate trialDate = parseDate(request.trialDate());
        if (trialDate == null) {
            throw new BizException("请选择试听日期");
        }
        Trial trial = new Trial();
        trial.setOrgId(UserContext.orgId());
        Long campusId = campusService.currentCampusId();
        Lead lead = null;
        if (request.leadId() != null) {
            Lead found = leadMapper.selectById(request.leadId());
            if (found != null && Objects.equals(found.getOrgId(), UserContext.orgId())) {
                lead = found;
                if (lead.getCampusId() != null) {
                    campusId = lead.getCampusId();
                }
            }
        }
        trial.setCampusId(campusId);
        trial.setCreatedBy(UserContext.userId());
        trial.setLeadId(request.leadId());
        trial.setChildName(childName);
        trial.setPhone(request.phone());
        trial.setTeacherId(request.teacherId());
        trial.setRoomId(request.roomId());
        trial.setTrialDate(trialDate);
        trial.setStartTime(blank(request.startTime()) ? "18:00" : request.startTime());
        trial.setEndTime(blank(request.endTime()) ? "19:00" : request.endTime());
        trial.setStatus("BOOKED");
        trial.setFeedback(request.feedback());
        trial.setCreatedAt(LocalDateTime.now());
        if (request.courseId() != null) {
            Course course = courseMapper.selectById(request.courseId());
            if (course == null || !Objects.equals(course.getOrgId(), UserContext.orgId())) {
                throw new BizException("课程不存在");
            }
            trial.setCourseId(course.getId());
            trial.setCourseName(course.getName());
        }
        // 约上的试听立刻占住老师与教室的时段：和课次、补课、别的试听撞车就直接挡掉，不静默放过；
        // 缺老师 / 教室 / 电话时返回 warnings，说明哪一维无法校验
        List<String> warnings = conflictService.checkTrialConflict(null, trial.getTeacherId(), trial.getRoomId(),
                trial.getTrialDate(), trial.getStartTime(), trial.getEndTime(), trial.getPhone());
        trialMapper.insert(trial);
        // 约试听即推进线索阶段并把跟进任务对齐到试听日：
        // 旧的回访任务已由试听确认取代，不能继续挂着逾期
        if (lead != null) {
            followupService.onTrialBooked(lead, trialDate);
            lead.setUpdatedAt(LocalDateTime.now());
            leadMapper.updateById(lead);
        }
        Map<String, Object> created = new java.util.LinkedHashMap<>();
        created.put("id", trial.getId());
        created.put("warnings", warnings);
        return Result.ok(created);
    }

    public record UpdateRequest(String status, String feedback, String trialDate,
                                String startTime, String endTime, Long teacherId, Long roomId,
                                String childName, String phone, Long courseId) {
    }

    @PutMapping("/trials/{id}")
    public Result<Map<String, Object>> update(@PathVariable Long id, @RequestBody UpdateRequest request) {
        Trial trial = requireTrial(id);
        // 记下改动前的时段：只有时间 / 老师 / 教室真的变了才重新校验，避免历史脏数据挡住反馈保存
        LocalDate oldDate = trial.getTrialDate();
        String oldStart = trial.getStartTime();
        String oldEnd = trial.getEndTime();
        Long oldTeacherId = trial.getTeacherId();
        Long oldRoomId = trial.getRoomId();
        String oldStatus = trial.getStatus();
        if (trial.getCampusId() == null) {
            // 历史数据没有校区：谁先维护就归到谁的校区，避免一直查不到
            trial.setCampusId(campusService.currentCampusId());
        }
        boolean finished = false;
        if (request.status() != null && !request.status().isBlank()) {
            String status = request.status().trim().toUpperCase();
            if (!List.of("BOOKED", "DONE", "CANCELED", "NO_SHOW").contains(status)) {
                throw new BizException("试听状态不合法");
            }
            trial.setStatus(status);
            finished = "DONE".equals(status);
        }
        if (request.feedback() != null) {
            trial.setFeedback(request.feedback());
        }
        // 试听信息支持事后修改：家长临时改时间、写错电话、换课程都在列表里直接改
        if (!blank(request.childName())) {
            trial.setChildName(request.childName().trim());
        }
        if (request.phone() != null) {
            trial.setPhone(request.phone().trim());
        }
        if (request.courseId() != null) {
            Course course = courseMapper.selectById(request.courseId());
            if (course == null || !Objects.equals(course.getOrgId(), UserContext.orgId())) {
                throw new BizException("课程不存在");
            }
            trial.setCourseId(course.getId());
            trial.setCourseName(course.getName());
        }
        LocalDate date = parseDate(request.trialDate());
        if (date != null) {
            trial.setTrialDate(date);
        }
        if (!blank(request.startTime())) {
            trial.setStartTime(request.startTime());
        }
        if (!blank(request.endTime())) {
            trial.setEndTime(request.endTime());
        }
        if (request.teacherId() != null) {
            trial.setTeacherId(request.teacherId());
        }
        if (request.roomId() != null) {
            trial.setRoomId(request.roomId());
        }
        boolean scheduleChanged = !Objects.equals(oldDate, trial.getTrialDate())
                || !Objects.equals(oldStart, trial.getStartTime())
                || !Objects.equals(oldEnd, trial.getEndTime())
                || !Objects.equals(oldTeacherId, trial.getTeacherId())
                || !Objects.equals(oldRoomId, trial.getRoomId());
        // 改时间 / 换老师 / 换教室等于重新占用时段，取消后重新启用也要再占时段，都要重新校验冲突
        List<String> warnings = List.of();
        if (!"CANCELED".equals(trial.getStatus())
                && (scheduleChanged || "CANCELED".equals(oldStatus))) {
            warnings = conflictService.checkTrialConflict(trial.getId(), trial.getTeacherId(), trial.getRoomId(),
                    trial.getTrialDate(), trial.getStartTime(), trial.getEndTime(), trial.getPhone());
        }
        trialMapper.updateById(trial);
        // 试听状态与时间变化要联动线索跟进任务：
        // 完成 = 已到店，次日做反馈/转化；取消/爽约 = 当天重新邀约；改期 = 任务对齐到新时段
        if (trial.getLeadId() != null) {
            Lead lead = leadMapper.selectById(trial.getLeadId());
            if (lead != null && Objects.equals(lead.getOrgId(), UserContext.orgId())) {
                boolean changed = false;
                if (finished && !"DONE".equals(oldStatus)) {
                    followupService.onTrialDone(lead);
                    changed = true;
                } else if ("CANCELED".equals(trial.getStatus()) && !"CANCELED".equals(oldStatus)) {
                    followupService.onTrialCanceled(lead);
                    changed = true;
                } else if ("NO_SHOW".equals(trial.getStatus()) && !"NO_SHOW".equals(oldStatus)) {
                    // 爽约与取消一样需要当天重新邀约，避免线索跟进任务继续挂着逾期
                    followupService.onTrialCanceled(lead);
                    changed = true;
                } else if (!"CANCELED".equals(trial.getStatus()) && scheduleChanged) {
                    followupService.onTrialBooked(lead, trial.getTrialDate());
                    changed = true;
                } else if ("CANCELED".equals(oldStatus) && "BOOKED".equals(trial.getStatus())) {
                    followupService.onTrialBooked(lead, trial.getTrialDate());
                    changed = true;
                }
                if (changed) {
                    lead.setUpdatedAt(LocalDateTime.now());
                    leadMapper.updateById(lead);
                }
            }
        }
        Map<String, Object> updated = new java.util.LinkedHashMap<>();
        updated.put("id", trial.getId());
        updated.put("status", trial.getStatus());
        updated.put("warnings", warnings);
        return Result.ok(updated);
    }

    /**
     * 试听冲突预检：提交前先查，前端直接展示 409 文案与无法校验的维度，避免填完表单才被打回
     */
    @GetMapping("/trials/conflict-check")
    public Result<Map<String, Object>> conflictCheck(@RequestParam(required = false) Long id,
                                                     @RequestParam(required = false) Long teacherId,
                                                     @RequestParam(required = false) Long roomId,
                                                     @RequestParam(required = false) String date,
                                                     @RequestParam(required = false) String startTime,
                                                     @RequestParam(required = false) String endTime,
                                                     @RequestParam(required = false) String phone) {
        if (scopeService.isParent()) {
            throw new BizException(403, "家长账号不可预约试听");
        }
        return Result.ok(conflictService.previewTrialConflict(id, teacherId, roomId, parseDate(date),
                startTime, endTime, phone));
    }

    /**
     * 一键转学员：建档 + 生成报名单（课时取入参 lessons，未传默认 40），并回写线索阶段。
     * 分班二选一：带 classId 直接入班，或勾选「暂不分班」由系统生成待分班待办。
     * 收款三字段可选：0 元也允许转化，订单落 UNPAID 等补录。
     */
    public record ConvertRequest(Long classId, Boolean skipClass, BigDecimal amount,
                                 BigDecimal paid, String payMethod, Integer lessons, Integer totalLessons) {
    }

    @Transactional
    @PostMapping("/trials/{id}/convert")
    public Result<Map<String, Object>> convert(@PathVariable Long id,
                                               @RequestBody(required = false) ConvertRequest request) {
        if (scopeService.isParent()) {
            throw new BizException(403, "家长账号不可操作试听转化");
        }
        Trial trial = requireTrial(id);
        if ("CONVERTED".equals(trial.getStatus())) {
            throw new BizException("该试听已经转过学员");
        }
        ConvertRequest body = request == null
                ? new ConvertRequest(null, null, null, null, null, null, null) : request;
        // 明确表示「要分班」却没选班级时直接挡回去，避免又变成一条没人处理的待分班待办；
        // 只有显式勾选「暂不分班」（skipClass=true）或走老调用（skipClass 未传）才允许留空
        if (Boolean.FALSE.equals(body.skipClass()) && body.classId() == null) {
            throw new BizException("请选择要分入的班级，或勾选「暂不分班」");
        }
        // 转化时可以直接分班：分班后老师、点名、反馈、课时才会按"我的班级"看到这名学员
        Long classId = Boolean.TRUE.equals(body.skipClass()) ? null : body.classId();
        if (classId != null) {
            EduClass clazz = classMapper.selectById(classId);
            if (clazz == null || !Objects.equals(clazz.getOrgId(), UserContext.orgId())) {
                throw new BizException("班级不存在");
            }
            if (clazz.getCapacity() != null && clazz.getCapacity() > 0) {
                long inClass = studentMapper.selectCount(new LambdaQueryWrapper<Student>()
                        .eq(Student::getOrgId, UserContext.orgId())
                        .eq(Student::getClassId, clazz.getId())
                        .eq(Student::getStatus, "ACTIVE"));
                if (inClass >= clazz.getCapacity()) {
                    throw new BizException("班级已满（" + inClass + "/" + clazz.getCapacity()
                            + "），请选择其他班级或先调整班级容量");
                }
            }
        }
        Course course = trial.getCourseId() == null ? null : courseMapper.selectById(trial.getCourseId());
        // 转化课时：优先 lessons；兼容老调用方传的 totalLessons，仍为空时默认 40
        int lessons = body.lessons() != null ? body.lessons()
                : body.totalLessons() != null ? body.totalLessons() : 40;
        if (lessons < 0) {
            throw new BizException("转化课时不能为负");
        }
        BigDecimal amount = body.amount() == null ? BigDecimal.ZERO : body.amount();
        BigDecimal paid = body.paid() == null ? BigDecimal.ZERO : body.paid();
        if (amount.compareTo(BigDecimal.ZERO) < 0 || paid.compareTo(BigDecimal.ZERO) < 0) {
            throw new BizException("收款金额不能为负");
        }

        Student student = new Student();
        student.setOrgId(UserContext.orgId());
        // 试听转化学员沿用试听单校区，避免新学员没有校区导致各页面查不到
        Long campusId = trial.getCampusId() != null ? trial.getCampusId() : campusService.currentCampusId();
        student.setCampusId(campusId);
        student.setClassId(classId);
        // 转化人默认就是这名学员的负责人，招生顾问才看得到自己转化出来的学员
        student.setOwnerId(UserContext.userId());
        student.setName(trial.getChildName());
        student.setParentName(trial.getChildName() + "家长");
        student.setParentPhone(trial.getPhone());
        student.setStatus("ACTIVE");
        student.setTotalLessons(0);
        student.setUsedLessons(0);
        student.setContinueSignDays(0);
        student.setAvatarColor(pickColor(trial.getChildName()));
        student.setCreatedAt(LocalDateTime.now());
        studentMapper.insert(student);
        parentAccountService.ensure(student);
        if (classId != null) {
            refreshClassCount(classId);
        }

        // 0 元报名视为已结清并立即发课时；有金额但未收款才留待补录
        boolean received = paid.compareTo(BigDecimal.ZERO) > 0;
        String remark;
        if (received) {
            remark = "试听转化自动生成";
        } else if (amount.compareTo(BigDecimal.ZERO) <= 0) {
            remark = "试听转化自动生成（0 元报名，可补录金额）";
        } else {
            remark = "试听转化自动生成，未收款，请补录金额与课时";
        }
        EduOrder order = enrollmentService.createOrder(new EnrollmentService.OrderDraft(
                student.getId(), course == null ? null : course.getId(),
                course == null ? trial.getCourseName() : course.getName(), "ENROLL", lessons,
                amount, BigDecimal.ZERO, paid, body.payMethod(), remark,
                UserContext.userId()), received);

        trial.setStatus("CONVERTED");
        trial.setStudentId(student.getId());
        trialMapper.updateById(trial);

        if (trial.getLeadId() != null) {
            Lead lead = leadMapper.selectById(trial.getLeadId());
            if (lead != null && Objects.equals(lead.getOrgId(), UserContext.orgId())) {
                lead.setStage("SIGNED");
                lead.setStudentId(student.getId());
                leadMapper.updateById(lead);
            }
        }

        // 没分班就留一条待办：老师看不到未分班学员，必须有人把学员分到班上
        boolean needsClass = classId == null;
        Long todoId = null;
        if (needsClass) {
            SysTodo todo = placementService.ensurePendingClassTodo(
                    student, UserContext.userId(), "试听转化后暂未分班");
            todoId = todo == null ? null : todo.getId();
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("studentId", student.getId());
        result.put("orderId", order.getId());
        result.put("orderNo", order.getOrderNo());
        result.put("orderStatus", order.getStatus());
        result.put("lessons", lessons);
        result.put("classId", classId);
        result.put("needsClass", needsClass);
        result.put("todoId", todoId);
        return Result.ok(result);
    }

    /**
     * 分班后同步班级在读人数，班级列表与满班率才不会和实际名单对不上
     */
    private void refreshClassCount(Long classId) {
        if (classId == null) {
            return;
        }
        EduClass clazz = classMapper.selectById(classId);
        if (clazz == null) {
            return;
        }
        long count = studentMapper.selectCount(new LambdaQueryWrapper<Student>()
                .eq(Student::getClassId, classId)
                .eq(Student::getOrgId, UserContext.orgId())
                // 班级人数只计在读学员，避免把流失学员算进班额
                .eq(Student::getStatus, "ACTIVE"));
        clazz.setStudentCount((int) count);
        classMapper.updateById(clazz);
    }

    private Trial requireTrial(Long id) {
        Trial trial = trialMapper.selectById(id);
        if (trial == null || !Objects.equals(trial.getOrgId(), UserContext.orgId())) {
            throw new BizException("试听记录不存在");
        }
        // 按 id 直接操作时也要守住校区边界（老师 / 家长已按自己的班级、孩子收窄，不受影响）
        Long campus = scopeService.campusFilter();
        if (campus != null && trial.getCampusId() != null && !Objects.equals(campus, trial.getCampusId())) {
            throw new BizException(403, "该试听不属于你负责的校区");
        }
        return trial;
    }

    private String pickColor(String name) {
        String[] colors = {"#17524A", "#C0452F", "#2E7D5B", "#A96B2A", "#3E5C76", "#7A4E48"};
        return colors[Math.abs(name == null ? 0 : name.hashCode()) % colors.length];
    }

    private boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private LocalDate parseDate(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(text.trim());
        } catch (Exception e) {
            return null;
        }
    }
}
