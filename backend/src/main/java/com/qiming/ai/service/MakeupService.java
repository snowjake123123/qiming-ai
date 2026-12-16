package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.Classroom;
import com.qiming.ai.entity.EduClass;
import com.qiming.ai.entity.EduMakeupLesson;
import com.qiming.ai.entity.HourPackage;
import com.qiming.ai.entity.LeaveRequest;
import com.qiming.ai.entity.Lesson;
import com.qiming.ai.entity.LessonHourLog;
import com.qiming.ai.entity.Student;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.ClassroomMapper;
import com.qiming.ai.mapper.EduClassMapper;
import com.qiming.ai.mapper.EduMakeupLessonMapper;
import com.qiming.ai.mapper.HourPackageMapper;
import com.qiming.ai.mapper.LessonHourLogMapper;
import com.qiming.ai.mapper.LessonMapper;
import com.qiming.ai.mapper.LeaveRequestMapper;
import com.qiming.ai.mapper.StudentMapper;
import com.qiming.ai.mapper.SysUserMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 补课闭环：请假审批通过自动生成补课单 → 教务排课 → 上完结单（按 1 节核销课时）
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MakeupService {

    private final EduMakeupLessonMapper makeupMapper;
    private final StudentMapper studentMapper;
    private final EduClassMapper classMapper;
    private final LessonMapper lessonMapper;
    private final SysUserMapper userMapper;
    private final ClassroomMapper classroomMapper;
    private final LeaveRequestMapper leaveMapper;
    private final HourPackageMapper packageMapper;
    private final LessonHourLogMapper hourLogMapper;
    private final LessonConflictService conflictService;
    private final TodoService todoService;
    private final ScopeService scopeService;
    private final MessageService messageService;

    /**
     * 请假审批通过时调用：同一张请假单只保留一条未完成的补课单
     */
    @Transactional
    public EduMakeupLesson createFromLeave(LeaveRequest leave) {
        return applyFromLeave(leave).makeup();
    }

    /**
     * 请假转补课的结果：status 说明是否真的建单，审批接口据此给审批人明确提示，不再静默失败
     * CREATED 已建单 / EXISTS 已有补课单 / NEED_LESSON 未绑定且当天没有课次 /
     * MULTIPLE_LESSONS 未绑定且当天有多节课需人工补选 / SKIPPED 数据不完整 / FAILED 建单异常
     */
    public record LeaveMakeupResult(EduMakeupLesson makeup, Long matchedLessonId, boolean todoCreated,
                                    String status, String message) {
        public boolean needLessonSelection() {
            return "NEED_LESSON".equals(status) || "MULTIPLE_LESSONS".equals(status);
        }
    }

    /**
     * 请假转补课：已绑定课次按课次建单；只有日期时按「学员 + 日期」唯一匹配课次并回填绑定；
     * 匹配不到或匹配到多节都不猜课次，返回明确提示交给审批人补选，同时落一条待排补课待办兜底。
     */
    @Transactional
    public LeaveMakeupResult applyFromLeave(LeaveRequest leave) {
        if (leave == null || leave.getStudentId() == null) {
            return new LeaveMakeupResult(null, null, false, "SKIPPED", "请假记录缺少学员，无法生成补课单");
        }
        Long orgId = leave.getOrgId() == null ? UserContext.orgId() : leave.getOrgId();
        try {
            Long exists = makeupMapper.selectCount(new LambdaQueryWrapper<EduMakeupLesson>()
                    .eq(EduMakeupLesson::getOrgId, orgId)
                    .eq(EduMakeupLesson::getLeaveId, leave.getId())
                    // 已完成也算「已生成」：重复审批/重复补选不能再建第二张，否则会重复核销课时
                    .in(EduMakeupLesson::getStatus, List.of("PENDING", "SCHEDULED", "DONE")));
            if (exists != null && exists > 0) {
                return new LeaveMakeupResult(null, null, false, "EXISTS", "该请假单已生成补课单，未重复生成");
            }
            Student student = studentMapper.selectById(leave.getStudentId());
            if (student == null || !Objects.equals(student.getOrgId(), orgId)) {
                return new LeaveMakeupResult(null, null, false, "SKIPPED", "学员不存在，无法生成补课单");
            }
            Lesson lesson = null;
            if (leave.getLessonId() != null) {
                Lesson bound = lessonMapper.selectById(leave.getLessonId());
                if (bound != null && Objects.equals(bound.getOrgId(), orgId)) {
                    lesson = bound;
                }
            }
            // 没绑定课次时按「学员 + 日期」找当天课次：唯一一节才自动补齐绑定，多节不猜
            List<Lesson> sameDay = lesson == null ? lessonsOnDate(orgId, student, leave.getLeaveDate()) : List.of();
            boolean autoBound = false;
            if (lesson == null && sameDay.size() == 1) {
                lesson = sameDay.get(0);
                autoBound = true;
            }
            if (lesson == null) {
                boolean multiple = sameDay.size() > 1;
                String message = multiple
                        ? "请假未绑定课次：当天有 " + sameDay.size() + " 节课，请补选课次后再生成补课"
                        : "请假未绑定课次，请补选后再生成补课";
                // 提示之外再落一条待排补课待办，避免闭环在这里断掉（同一学员只保留一条）
                todoService.createIfAbsent(orgId, student.getCampusId(), "MAKEUP_PENDING",
                        "待排补课：" + student.getName(),
                        "学员 " + student.getName() + " " + leave.getLeaveDate() + " 的请假已通过"
                                + (leave.getReason() == null || leave.getReason().isBlank()
                                ? "" : "（" + leave.getReason() + "）")
                                + "，" + message + "。",
                        "STUDENT", student.getId(), student.getOwnerId(), LocalDateTime.now().plusDays(1));
                return new LeaveMakeupResult(null, null, true,
                        multiple ? "MULTIPLE_LESSONS" : "NEED_LESSON", message);
            }
            if (autoBound) {
                // 回填来源课次，审批记录与补课单都能追溯到具体课次
                leave.setLessonId(lesson.getId());
                leaveMapper.updateById(leave);
            }
            EduMakeupLesson makeup = new EduMakeupLesson();
            makeup.setOrgId(orgId);
            makeup.setStudentId(student.getId());
            makeup.setClassId(lesson.getClassId() != null ? lesson.getClassId() : student.getClassId());
            makeup.setLeaveId(leave.getId());
            makeup.setLessonId(lesson.getId());
            makeup.setCourseId(lesson.getCourseId());
            makeup.setTitle(makeupTitle(student, lesson));
            makeup.setMakeupDate(leave.getLeaveDate() == null ? lesson.getLessonDate() : leave.getLeaveDate());
            makeup.setStartTime(lesson.getStartTime());
            makeup.setEndTime(lesson.getEndTime());
            makeup.setTeacherId(lesson.getTeacherId());
            makeup.setRoomId(lesson.getRoomId());
            makeup.setStatus("PENDING");
            makeup.setRemark("请假审批通过自动生成" + (autoBound ? "（按请假日期唯一匹配课次）" : "")
                    + (leave.getReason() == null || leave.getReason().isBlank()
                    ? "" : "：" + leave.getReason()));
            makeup.setCreatedBy(UserContext.userId());
            makeup.setCreatedAt(LocalDateTime.now());
            makeupMapper.insert(makeup);
            return new LeaveMakeupResult(makeup, autoBound ? lesson.getId() : null, false, "CREATED",
                    autoBound ? "请假未绑定课次，已按请假日期唯一匹配课次并生成补课单" : "请假已通过，已生成补课单");
        } catch (Exception e) {
            // 补课单生成失败不能影响请假审批本身，但要回传失败原因给审批人
            log.warn("create makeup from leave failed: {}", e.getMessage());
            return new LeaveMakeupResult(null, null, false, "FAILED", "补课单生成失败，请到补课管理手工建单");
        }
    }

    /**
     * 该学员班级在指定日期的课次；仅用于「唯一匹配」判断与补选候选，不做最近课次猜测
     */
    private List<Lesson> lessonsOnDate(Long orgId, Student student, LocalDate date) {
        if (student.getClassId() == null || date == null) {
            return List.of();
        }
        return lessonMapper.selectList(new LambdaQueryWrapper<Lesson>()
                .eq(Lesson::getOrgId, orgId)
                .eq(Lesson::getClassId, student.getClassId())
                .eq(Lesson::getLessonDate, date)
                .ne(Lesson::getStatus, "CANCELED")
                .orderByAsc(Lesson::getStartTime));
    }

    /**
     * 审批页「补选课次」候选：请假当天前后 7 天该学员班级的课次，当天排在最前
     */
    public List<Map<String, Object>> lessonOptions(LeaveRequest leave) {
        if (leave == null || leave.getStudentId() == null) {
            return List.of();
        }
        Long orgId = leave.getOrgId() == null ? UserContext.orgId() : leave.getOrgId();
        Student student = studentMapper.selectById(leave.getStudentId());
        if (student == null || !Objects.equals(student.getOrgId(), orgId) || student.getClassId() == null) {
            return List.of();
        }
        LocalDate base = leave.getLeaveDate() == null ? LocalDate.now() : leave.getLeaveDate();
        List<Lesson> lessons = lessonMapper.selectList(new LambdaQueryWrapper<Lesson>()
                .eq(Lesson::getOrgId, orgId)
                .eq(Lesson::getClassId, student.getClassId())
                .between(Lesson::getLessonDate, base.minusDays(7), base.plusDays(7))
                .ne(Lesson::getStatus, "CANCELED")
                .orderByAsc(Lesson::getLessonDate)
                .orderByAsc(Lesson::getStartTime));
        if (lessons.isEmpty()) {
            return List.of();
        }
        EduClass clazz = classMapper.selectById(student.getClassId());
        String className = clazz == null ? "" : clazz.getName();
        List<Map<String, Object>> options = new ArrayList<>();
        for (Lesson lesson : lessons) {
            Map<String, Object> option = new LinkedHashMap<>();
            option.put("id", lesson.getId());
            option.put("lessonDate", lesson.getLessonDate());
            option.put("startTime", lesson.getStartTime());
            option.put("endTime", lesson.getEndTime());
            option.put("courseName", lesson.getCourseName());
            option.put("unitName", lesson.getUnitName());
            option.put("status", lesson.getStatus());
            option.put("className", className);
            option.put("sameDay", lesson.getLessonDate() != null && lesson.getLessonDate().equals(leave.getLeaveDate()));
            option.put("label", (lesson.getLessonDate() == null ? "" : lesson.getLessonDate().toString())
                    + " " + (lesson.getStartTime() == null ? "" : lesson.getStartTime())
                    + "-" + (lesson.getEndTime() == null ? "" : lesson.getEndTime())
                    + (lesson.getCourseName() == null || lesson.getCourseName().isBlank()
                    ? "" : " · " + lesson.getCourseName()));
            options.add(option);
        }
        return options;
    }

    /**
     * 补数据：已通过但没有补课单的请假记录补建一次（幂等，已有补课单的跳过）
     */
    public Map<String, Object> backfillApprovedLeaves() {
        Long orgId = UserContext.orgId();
        List<LeaveRequest> leaves = leaveMapper.selectList(new LambdaQueryWrapper<LeaveRequest>()
                .eq(LeaveRequest::getOrgId, orgId)
                .eq(LeaveRequest::getStatus, "APPROVED")
                .orderByAsc(LeaveRequest::getId));
        int created = 0;
        int todoCreated = 0;
        int skipped = 0;
        List<Map<String, Object>> items = new ArrayList<>();
        for (LeaveRequest leave : leaves) {
            Long exists = makeupMapper.selectCount(new LambdaQueryWrapper<EduMakeupLesson>()
                    .eq(EduMakeupLesson::getOrgId, orgId)
                    .eq(EduMakeupLesson::getLeaveId, leave.getId())
                    .in(EduMakeupLesson::getStatus, List.of("PENDING", "SCHEDULED", "DONE")));
            Student student = studentMapper.selectById(leave.getStudentId());
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("leaveId", leave.getId());
            item.put("studentId", leave.getStudentId());
            item.put("studentName", student == null ? "" : student.getName());
            item.put("leaveDate", leave.getLeaveDate());
            if (exists != null && exists > 0) {
                skipped++;
                item.put("result", "已有补课单，跳过");
                items.add(item);
                continue;
            }
            LeaveMakeupResult result = applyFromLeave(leave);
            if (result.makeup() != null) {
                created++;
                item.put("result", result.message());
                item.put("makeupId", result.makeup().getId());
                item.put("title", result.makeup().getTitle());
                item.put("matchedLessonId", result.matchedLessonId());
                item.put("status", result.makeup().getStatus());
            } else if (result.todoCreated()) {
                todoCreated++;
                item.put("result", result.message() + "（已生成待排补课待办）");
            } else {
                skipped++;
                item.put("result", result.message());
            }
            items.add(item);
        }
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("approvedLeaves", leaves.size());
        summary.put("createdMakeups", created);
        summary.put("createdTodos", todoCreated);
        summary.put("skipped", skipped);
        summary.put("items", items);
        log.info("请假补课补数据：已通过 {} 条，补建补课单 {} 条，待排补课待办 {} 条，跳过 {} 条",
                leaves.size(), created, todoCreated, skipped);
        return summary;
    }

    private String makeupTitle(Student student, Lesson lesson) {
        String courseName = lesson == null ? null : lesson.getCourseName();
        if (courseName == null || courseName.isBlank()) {
            return "补课：" + student.getName();
        }
        String unitName = lesson.getUnitName();
        return "补课：" + courseName + (unitName == null || unitName.isBlank() ? "" : " " + unitName);
    }

    @Transactional
    public Map<String, Object> createManual(Long orgId, Long studentId, String title, LocalDate makeupDate,
                                            String startTime, String endTime, Long teacherId, Long lessonId) {
        Student student = requireStudent(orgId, studentId);
        Lesson source = null;
        if (lessonId != null) {
            source = lessonMapper.selectById(lessonId);
            if (source == null || !Objects.equals(source.getOrgId(), orgId)) {
                throw new BizException("原课次不存在");
            }
            if (source.getClassId() != null && student.getClassId() != null
                    && !Objects.equals(source.getClassId(), student.getClassId())) {
                throw new BizException("原课次不属于该学员所在班级");
            }
        }
        EduMakeupLesson makeup = new EduMakeupLesson();
        makeup.setOrgId(orgId);
        makeup.setStudentId(student.getId());
        makeup.setClassId(source != null && source.getClassId() != null ? source.getClassId() : student.getClassId());
        if (source != null) {
            // 手工建单选择原课次：来源课次、课程与默认时间都对齐，便于后续对账
            makeup.setLessonId(source.getId());
            makeup.setCourseId(source.getCourseId());
            makeup.setMakeupDate(makeupDate == null ? source.getLessonDate() : makeupDate);
            makeup.setStartTime(startTime == null || startTime.isBlank() ? source.getStartTime() : startTime);
            makeup.setEndTime(endTime == null || endTime.isBlank() ? source.getEndTime() : endTime);
            if (teacherId == null) {
                makeup.setTeacherId(source.getTeacherId());
            }
            // 已通过的请假单自动关联，保证「请假 → 原课次 → 补课」链路完整
            LeaveRequest leave = matchingApprovedLeave(orgId, student.getId(), source);
            if (leave != null) {
                makeup.setLeaveId(leave.getId());
            }
        } else {
            makeup.setMakeupDate(makeupDate == null ? LocalDate.now() : makeupDate);
            makeup.setStartTime(startTime);
            makeup.setEndTime(endTime);
        }
        if (teacherId != null) {
            makeup.setTeacherId(teacherId);
        }
        makeup.setTitle(title == null || title.isBlank()
                ? (source == null ? "补课：" + student.getName() : makeupTitle(student, source))
                : title.trim());
        makeup.setStatus("PENDING");
        makeup.setCreatedBy(UserContext.userId());
        makeup.setCreatedAt(LocalDateTime.now());
        makeupMapper.insert(makeup);
        Map<String, String> vars = new LinkedHashMap<>();
        vars.put("makeupDate", String.valueOf(makeup.getMakeupDate()));
        vars.put("makeupTime", (makeup.getStartTime() == null ? "" : makeup.getStartTime()) + "-"
                + (makeup.getEndTime() == null ? "" : makeup.getEndTime()));
        vars.put("className", makeup.getTitle() == null ? "补课" : makeup.getTitle());
        messageService.sendToStudent("MAKEUP_NOTICE", studentId, "MAKEUP", makeup.getId(), vars);
        return view(makeup);
    }

    /**
     * 手工建单选择原课次时，找该学员对这节课的已通过请假：优先按 lesson_id 绑定，其次按日期匹配
     */
    private LeaveRequest matchingApprovedLeave(Long orgId, Long studentId, Lesson lesson) {
        if (lesson == null) {
            return null;
        }
        return leaveMapper.selectOne(new LambdaQueryWrapper<LeaveRequest>()
                .eq(LeaveRequest::getOrgId, orgId)
                .eq(LeaveRequest::getStudentId, studentId)
                .eq(LeaveRequest::getStatus, "APPROVED")
                .and(w -> w.eq(LeaveRequest::getLessonId, lesson.getId())
                        .or(q -> q.isNull(LeaveRequest::getLessonId)
                                .eq(LeaveRequest::getLeaveDate, lesson.getLessonDate())))
                .orderByDesc(LeaveRequest::getId)
                .last("limit 1"));
    }

    /**
     * 手工建单的原课次候选：学员所在班近 30 天到未来 7 天的课次
     */
    public List<Map<String, Object>> lessonOptionsForStudent(Long studentId) {
        Long orgId = UserContext.orgId();
        Student student = requireStudent(orgId, studentId);
        if (student.getClassId() == null) {
            return List.of();
        }
        LocalDate today = LocalDate.now();
        List<Lesson> lessons = lessonMapper.selectList(new LambdaQueryWrapper<Lesson>()
                .eq(Lesson::getOrgId, orgId)
                .eq(Lesson::getClassId, student.getClassId())
                .between(Lesson::getLessonDate, today.minusDays(30), today.plusDays(7))
                .ne(Lesson::getStatus, "CANCELED")
                .orderByDesc(Lesson::getLessonDate)
                .orderByDesc(Lesson::getStartTime));
        if (lessons.isEmpty()) {
            return List.of();
        }
        EduClass clazz = classMapper.selectById(student.getClassId());
        Map<Long, SysUser> users = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getOrgId, orgId)).stream()
                .collect(Collectors.toMap(SysUser::getId, Function.identity(), (a, b) -> a));
        List<Map<String, Object>> options = new ArrayList<>();
        for (Lesson lesson : lessons) {
            SysUser teacher = lesson.getTeacherId() == null ? null : users.get(lesson.getTeacherId());
            Map<String, Object> option = new LinkedHashMap<>();
            option.put("id", lesson.getId());
            option.put("lessonDate", lesson.getLessonDate());
            option.put("startTime", lesson.getStartTime());
            option.put("endTime", lesson.getEndTime());
            option.put("className", clazz == null ? "" : clazz.getName());
            option.put("courseName", lesson.getCourseName());
            option.put("unitName", lesson.getUnitName());
            option.put("teacherName", teacher == null ? "" : teacher.getName());
            option.put("label", (lesson.getLessonDate() == null ? "" : lesson.getLessonDate().toString())
                    + " " + (lesson.getStartTime() == null ? "" : lesson.getStartTime())
                    + "-" + (lesson.getEndTime() == null ? "" : lesson.getEndTime())
                    + (lesson.getCourseName() == null || lesson.getCourseName().isBlank()
                    ? "" : " · " + lesson.getCourseName())
                    + (clazz == null ? "" : " · " + clazz.getName()));
            options.add(option);
        }
        return options;
    }

    public List<Map<String, Object>> list(String status, Long studentId) {
        Long orgId = UserContext.orgId();
        LambdaQueryWrapper<EduMakeupLesson> query = new LambdaQueryWrapper<EduMakeupLesson>()
                .eq(EduMakeupLesson::getOrgId, orgId)
                .orderByAsc(EduMakeupLesson::getMakeupDate)
                .orderByDesc(EduMakeupLesson::getId);
        if (status != null && !status.isBlank() && !"ALL".equalsIgnoreCase(status)) {
            query.eq(EduMakeupLesson::getStatus, status.trim().toUpperCase());
        }
        if (studentId != null) {
            query.eq(EduMakeupLesson::getStudentId, studentId);
        }
        List<Long> visible = scopeService.visibleStudentIds();
        if (visible != null) {
            if (visible.isEmpty()) {
                return List.of();
            }
            query.in(EduMakeupLesson::getStudentId, visible);
        }
        List<EduMakeupLesson> records = makeupMapper.selectList(query.last("limit 300"));
        if (records.isEmpty()) {
            return List.of();
        }
        Map<Long, Student> students = studentMapper.selectList(new LambdaQueryWrapper<Student>()
                        .eq(Student::getOrgId, orgId)).stream()
                .collect(Collectors.toMap(Student::getId, Function.identity(), (a, b) -> a));
        Map<Long, EduClass> classes = classMapper.selectList(new LambdaQueryWrapper<EduClass>()
                        .eq(EduClass::getOrgId, orgId)).stream()
                .collect(Collectors.toMap(EduClass::getId, Function.identity(), (a, b) -> a));
        Map<Long, SysUser> users = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getOrgId, orgId)).stream()
                .collect(Collectors.toMap(SysUser::getId, Function.identity(), (a, b) -> a));
        Map<Long, Classroom> rooms = classroomMapper.selectList(new LambdaQueryWrapper<Classroom>()
                        .eq(Classroom::getOrgId, orgId)).stream()
                .collect(Collectors.toMap(Classroom::getId, Function.identity(), (a, b) -> a));
        List<Long> lessonIds = records.stream().map(EduMakeupLesson::getLessonId)
                .filter(Objects::nonNull).distinct().toList();
        Map<Long, Lesson> lessons = lessonIds.isEmpty() ? Map.of()
                : lessonMapper.selectBatchIds(lessonIds).stream()
                .collect(Collectors.toMap(Lesson::getId, Function.identity(), (a, b) -> a));
        return records.stream().map(record -> view(record, students, classes, users, rooms, lessons)).toList();
    }

    /**
     * 课表聚合：把已排课 / 已完成的补课按课次视角返回，老师课表与家长课表合并展示时直接追加。
     * id 用 "makeup-<id>" 前缀，避免和课次 id 撞车被当成课次去做点名、结课。
     */
    public List<Map<String, Object>> scheduleEntries(Long orgId, LocalDate from, LocalDate to,
                                                     Long teacherId, Long studentId, Long classId) {
        if (orgId == null) {
            return List.of();
        }
        LambdaQueryWrapper<EduMakeupLesson> query = new LambdaQueryWrapper<EduMakeupLesson>()
                .eq(EduMakeupLesson::getOrgId, orgId)
                .in(EduMakeupLesson::getStatus, List.of("SCHEDULED", "DONE"))
                .orderByAsc(EduMakeupLesson::getMakeupDate)
                .orderByAsc(EduMakeupLesson::getStartTime);
        if (from != null && to != null) {
            query.between(EduMakeupLesson::getMakeupDate, from, to);
        }
        if (teacherId != null) {
            query.eq(EduMakeupLesson::getTeacherId, teacherId);
        }
        if (studentId != null) {
            query.eq(EduMakeupLesson::getStudentId, studentId);
        }
        if (classId != null) {
            query.eq(EduMakeupLesson::getClassId, classId);
        }
        if (studentId == null) {
            // 没有指定学员时按当前账号的学员范围收窄（老师只看本班学员），
            // 老师自己被指派的补课（学员还没分到本班）也要能在课表里看到
            List<Long> visible = scopeService.visibleStudentIds();
            if (visible != null) {
                Long selfTeacherId = scopeService.isTeacher() ? UserContext.userId() : null;
                if (visible.isEmpty()) {
                    if (selfTeacherId == null) {
                        return List.of();
                    }
                    query.eq(EduMakeupLesson::getTeacherId, selfTeacherId);
                } else if (selfTeacherId == null) {
                    query.in(EduMakeupLesson::getStudentId, visible);
                } else {
                    List<Long> ids = visible;
                    query.and(w -> w.in(EduMakeupLesson::getStudentId, ids)
                            .or().eq(EduMakeupLesson::getTeacherId, selfTeacherId));
                }
            }
        }
        List<EduMakeupLesson> records = makeupMapper.selectList(query);
        if (records.isEmpty()) {
            return List.of();
        }
        List<Long> studentIds = records.stream().map(EduMakeupLesson::getStudentId)
                .filter(Objects::nonNull).distinct().toList();
        Map<Long, Student> students = studentIds.isEmpty() ? Map.of()
                : studentMapper.selectBatchIds(studentIds).stream()
                .collect(Collectors.toMap(Student::getId, Function.identity(), (a, b) -> a));
        List<Long> classIds = records.stream().map(EduMakeupLesson::getClassId)
                .filter(Objects::nonNull).distinct().toList();
        Map<Long, EduClass> classes = classIds.isEmpty() ? Map.of()
                : classMapper.selectBatchIds(classIds).stream()
                .collect(Collectors.toMap(EduClass::getId, Function.identity(), (a, b) -> a));
        List<Long> teacherIds = records.stream().map(EduMakeupLesson::getTeacherId)
                .filter(Objects::nonNull).distinct().toList();
        Map<Long, SysUser> users = teacherIds.isEmpty() ? Map.of()
                : userMapper.selectBatchIds(teacherIds).stream()
                .collect(Collectors.toMap(SysUser::getId, Function.identity(), (a, b) -> a));
        List<Long> roomIds = records.stream().map(EduMakeupLesson::getRoomId)
                .filter(Objects::nonNull).distinct().toList();
        Map<Long, Classroom> rooms = roomIds.isEmpty() ? Map.of()
                : classroomMapper.selectBatchIds(roomIds).stream()
                .collect(Collectors.toMap(Classroom::getId, Function.identity(), (a, b) -> a));

        return records.stream().map(record -> {
            Student student = students.get(record.getStudentId());
            EduClass clazz = record.getClassId() == null ? null : classes.get(record.getClassId());
            SysUser teacher = record.getTeacherId() == null ? null : users.get(record.getTeacherId());
            Classroom room = record.getRoomId() == null ? null : rooms.get(record.getRoomId());
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", "makeup-" + record.getId());
            item.put("makeupId", record.getId());
            item.put("isMakeup", true);
            item.put("classId", record.getClassId());
            item.put("className", clazz == null ? "" : clazz.getName());
            item.put("courseId", record.getCourseId());
            item.put("courseName", record.getTitle());
            item.put("unitName", "");
            item.put("lessonDate", record.getMakeupDate());
            item.put("startTime", record.getStartTime());
            item.put("endTime", record.getEndTime());
            item.put("status", record.getStatus());
            item.put("teacherId", record.getTeacherId());
            item.put("teacherName", teacher == null ? "" : teacher.getName());
            item.put("roomId", record.getRoomId());
            item.put("roomName", room == null ? "" : room.getName());
            item.put("studentId", record.getStudentId());
            item.put("studentName", student == null ? "" : student.getName());
            item.put("studentCount", 0);
            item.put("present", 0);
            item.put("late", 0);
            item.put("absent", 0);
            item.put("leave", 0);
            item.put("remark", record.getRemark());
            return item;
        }).toList();
    }

    @Transactional
    public Map<String, Object> schedule(Long id, LocalDate makeupDate, String startTime, String endTime,
                                        Long teacherId, Long roomId) {
        EduMakeupLesson makeup = requireMakeup(id);
        if (!List.of("PENDING", "SCHEDULED").contains(makeup.getStatus())) {
            throw new BizException("该补课单已结单或已取消，不能再排课");
        }
        if (makeupDate != null) {
            makeup.setMakeupDate(makeupDate);
        }
        if (startTime != null && !startTime.isBlank()) {
            makeup.setStartTime(startTime.trim());
        }
        if (endTime != null && !endTime.isBlank()) {
            makeup.setEndTime(endTime.trim());
        }
        if (teacherId != null) {
            makeup.setTeacherId(teacherId);
        }
        if (roomId != null) {
            makeup.setRoomId(roomId);
        }
        if (makeup.getMakeupDate() == null) {
            throw new BizException("请选择补课日期");
        }
        // 补课和课次共用同一套时段占用：同老师 / 同教室同时段只允许排一件事
        conflictService.checkMakeupConflict(makeup.getId(), makeup.getTeacherId(), makeup.getRoomId(),
                makeup.getMakeupDate(), makeup.getStartTime(), makeup.getEndTime());
        makeup.setStatus("SCHEDULED");
        makeupMapper.updateById(makeup);
        return view(makeup);
    }

    /**
     * 补课结单：按 1 节核销学员课时（DEDUCT 流水 + 课包同步扣减）。
     * 重复点击结单不会重复扣课：只有把状态从 SCHEDULED 改成 DONE 的那一次才扣。
     */
    @Transactional
    public Map<String, Object> done(Long id) {
        EduMakeupLesson makeup = requireMakeup(id);
        if ("DONE".equals(makeup.getStatus())) {
            return view(makeup);
        }
        if ("CANCELED".equals(makeup.getStatus())) {
            throw new BizException("已取消的补课单不能结单");
        }
        LocalDateTime doneAt = LocalDateTime.now();
        // 条件更新兜住并发与重复提交：状态已经不是待结单时更新 0 行，直接按已核销返回
        int updated = makeupMapper.update(null, new LambdaUpdateWrapper<EduMakeupLesson>()
                .eq(EduMakeupLesson::getId, makeup.getId())
                .eq(EduMakeupLesson::getOrgId, makeup.getOrgId())
                .ne(EduMakeupLesson::getStatus, "DONE")
                .set(EduMakeupLesson::getStatus, "DONE")
                .set(EduMakeupLesson::getDoneAt, doneAt));
        if (updated == 0) {
            return view(makeupMapper.selectById(makeup.getId()));
        }
        makeup.setStatus("DONE");
        makeup.setDoneAt(doneAt);
        deductMakeupHours(makeup);
        return view(makeup);
    }

    /**
     * 补课核销消课：可用课时优先扣课包，没有课包就扣学员汇总课时；
     * 课时不足时先扣到 0 并把差额记成欠课时，账面不出现负数，口径与结课消课保持一致。
     */
    private void deductMakeupHours(EduMakeupLesson makeup) {
        Student student = makeup.getStudentId() == null ? null : studentMapper.selectById(makeup.getStudentId());
        if (student == null || !Objects.equals(student.getOrgId(), makeup.getOrgId())) {
            return;
        }
        Long orgId = makeup.getOrgId();
        int total = student.getTotalLessons() == null ? 0 : student.getTotalLessons();
        int used = student.getUsedLessons() == null ? 0 : student.getUsedLessons();
        HourPackage pkg = availablePackage(orgId, student, makeup.getCourseId());
        int owed = 0;
        if (total - used <= 0 && pkg == null) {
            // 可用课时不足：先扣到 0，差额记进欠课时台账
            student.setUsedLessons(Math.min(total, used + 1));
            owed = 1;
            student.setOwedLessons((student.getOwedLessons() == null ? 0 : student.getOwedLessons()) + owed);
        } else {
            student.setUsedLessons(used + 1);
        }
        if (makeup.getMakeupDate() != null) {
            student.setLastStudyDate(makeup.getMakeupDate());
        }
        studentMapper.updateById(student);

        if (pkg != null) {
            int pkgTotal = pkg.getTotalHours() == null ? 0 : pkg.getTotalHours();
            int pkgUsed = pkg.getUsedHours() == null ? 0 : pkg.getUsedHours();
            pkg.setUsedHours(pkgUsed + 1);
            if (pkgUsed + 1 >= pkgTotal) {
                pkg.setStatus("EXHAUSTED");
            }
            packageMapper.updateById(pkg);
        }

        LessonHourLog hourLog = new LessonHourLog();
        hourLog.setOrgId(orgId);
        hourLog.setStudentId(student.getId());
        hourLog.setPackageId(pkg == null ? null : pkg.getId());
        hourLog.setType("DEDUCT");
        hourLog.setHours(-1);
        hourLog.setBalanceAfter(Math.max(0, (student.getTotalLessons() == null ? 0 : student.getTotalLessons())
                - (student.getUsedLessons() == null ? 0 : student.getUsedLessons())));
        String remark = "补课核销 " + makeup.getMakeupDate() + " "
                + (makeup.getStartTime() == null ? "" : makeup.getStartTime())
                + "（补课单 " + makeup.getId() + "）";
        if (owed > 0) {
            remark += " · 欠课时 " + owed + " 节（可用课时不足，先扣到 0）";
        }
        hourLog.setRemark(remark);
        hourLog.setOperatorId(UserContext.userId());
        hourLog.setCreatedAt(LocalDateTime.now());
        hourLogMapper.insert(hourLog);
    }

    /**
     * 找到可扣的课包：同学科课程、未过期、还有剩余课时，先到期先用
     */
    private HourPackage availablePackage(Long orgId, Student student, Long courseId) {
        List<HourPackage> packages = packageMapper.selectList(new LambdaQueryWrapper<HourPackage>()
                .eq(HourPackage::getOrgId, orgId)
                .eq(HourPackage::getStudentId, student.getId())
                .eq(HourPackage::getStatus, "ACTIVE")
                .orderByAsc(HourPackage::getExpireDate)
                .orderByAsc(HourPackage::getId));
        for (HourPackage pkg : packages) {
            int pkgTotal = pkg.getTotalHours() == null ? 0 : pkg.getTotalHours();
            int pkgUsed = pkg.getUsedHours() == null ? 0 : pkg.getUsedHours();
            if (pkgUsed >= pkgTotal) {
                continue;
            }
            if (pkg.getExpireDate() != null && pkg.getExpireDate().isBefore(LocalDate.now())) {
                continue;
            }
            if (courseId != null && pkg.getCourseId() != null && !Objects.equals(pkg.getCourseId(), courseId)) {
                continue;
            }
            return pkg;
        }
        return null;
    }

    @Transactional
    public Map<String, Object> cancel(Long id) {
        EduMakeupLesson makeup = requireMakeup(id);
        if ("DONE".equals(makeup.getStatus())) {
            throw new BizException("已完成的补课单不能取消");
        }
        makeup.setStatus("CANCELED");
        makeupMapper.updateById(makeup);
        return view(makeup);
    }

    private Map<String, Object> view(EduMakeupLesson makeup) {
        Map<Long, Student> students = new HashMap<>();
        Map<Long, EduClass> classes = new HashMap<>();
        Map<Long, SysUser> users = new HashMap<>();
        Map<Long, Classroom> rooms = new HashMap<>();
        Student student = makeup.getStudentId() == null ? null : studentMapper.selectById(makeup.getStudentId());
        if (student != null) {
            students.put(student.getId(), student);
        }
        EduClass clazz = makeup.getClassId() == null ? null : classMapper.selectById(makeup.getClassId());
        if (clazz != null) {
            classes.put(clazz.getId(), clazz);
        }
        SysUser teacher = makeup.getTeacherId() == null ? null : userMapper.selectById(makeup.getTeacherId());
        if (teacher != null) {
            users.put(teacher.getId(), teacher);
        }
        Classroom room = makeup.getRoomId() == null ? null : classroomMapper.selectById(makeup.getRoomId());
        if (room != null) {
            rooms.put(room.getId(), room);
        }
        Map<Long, Lesson> lessons = new HashMap<>();
        Lesson source = makeup.getLessonId() == null ? null : lessonMapper.selectById(makeup.getLessonId());
        if (source != null) {
            lessons.put(source.getId(), source);
            EduClass sourceClass = source.getClassId() == null ? null : classMapper.selectById(source.getClassId());
            if (sourceClass != null) {
                classes.put(sourceClass.getId(), sourceClass);
            }
            SysUser sourceTeacher = source.getTeacherId() == null ? null : userMapper.selectById(source.getTeacherId());
            if (sourceTeacher != null) {
                users.put(sourceTeacher.getId(), sourceTeacher);
            }
        }
        return view(makeup, students, classes, users, rooms, lessons);
    }

    private Map<String, Object> view(EduMakeupLesson makeup, Map<Long, Student> students, Map<Long, EduClass> classes,
                                     Map<Long, SysUser> users, Map<Long, Classroom> rooms,
                                     Map<Long, Lesson> lessons) {
        Student student = students.get(makeup.getStudentId());
        EduClass clazz = makeup.getClassId() == null ? null : classes.get(makeup.getClassId());
        SysUser teacher = makeup.getTeacherId() == null ? null : users.get(makeup.getTeacherId());
        Classroom room = makeup.getRoomId() == null ? null : rooms.get(makeup.getRoomId());
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", makeup.getId());
        view.put("studentId", makeup.getStudentId());
        view.put("studentName", student == null ? "学员" : student.getName());
        view.put("avatarColor", student == null ? "#17524A" : student.getAvatarColor());
        view.put("classId", makeup.getClassId());
        view.put("className", clazz == null ? "" : clazz.getName());
        view.put("leaveId", makeup.getLeaveId());
        view.put("lessonId", makeup.getLessonId());
        // 原课次信息：补课从哪一节请假转来，列表与详情都能直接看到日期 / 班级 / 任课老师
        Lesson source = makeup.getLessonId() == null ? null : lessons.get(makeup.getLessonId());
        EduClass sourceClass = source == null || source.getClassId() == null ? null : classes.get(source.getClassId());
        SysUser sourceTeacher = source == null || source.getTeacherId() == null ? null : users.get(source.getTeacherId());
        view.put("sourceLessonDate", source == null ? null : source.getLessonDate());
        view.put("sourceLessonStartTime", source == null ? null : source.getStartTime());
        view.put("sourceLessonEndTime", source == null ? null : source.getEndTime());
        view.put("sourceLessonCourseName", source == null ? "" : source.getCourseName());
        view.put("sourceLessonUnitName", source == null ? "" : source.getUnitName());
        view.put("sourceLessonClassName", sourceClass == null ? "" : sourceClass.getName());
        view.put("sourceLessonTeacherName", sourceTeacher == null ? "" : sourceTeacher.getName());
        view.put("deductText", "DONE".equals(makeup.getStatus())
                ? "已扣 1 课时" : "结单扣 1 课时（可用课时不足记欠课时）");
        view.put("courseId", makeup.getCourseId());
        view.put("title", makeup.getTitle());
        view.put("makeupDate", makeup.getMakeupDate());
        view.put("startTime", makeup.getStartTime());
        view.put("endTime", makeup.getEndTime());
        view.put("teacherId", makeup.getTeacherId());
        view.put("teacherName", teacher == null ? "" : teacher.getName());
        view.put("roomId", makeup.getRoomId());
        view.put("roomName", room == null ? "" : room.getName());
        view.put("status", makeup.getStatus());
        view.put("remark", makeup.getRemark());
        view.put("createdAt", makeup.getCreatedAt());
        view.put("doneAt", makeup.getDoneAt());
        return view;
    }

    private EduMakeupLesson requireMakeup(Long id) {
        EduMakeupLesson makeup = makeupMapper.selectById(id);
        if (makeup == null || !Objects.equals(makeup.getOrgId(), UserContext.orgId())) {
            throw new BizException("补课单不存在");
        }
        List<Long> visible = scopeService.visibleStudentIds();
        if (visible != null && !visible.contains(makeup.getStudentId())) {
            throw new BizException(403, "该补课单不在你负责的班级");
        }
        return makeup;
    }

    private Student requireStudent(Long orgId, Long studentId) {
        Student student = studentId == null ? null : studentMapper.selectById(studentId);
        if (student == null || !Objects.equals(student.getOrgId(), orgId)) {
            throw new BizException("学员不存在");
        }
        if (!scopeService.canAccessStudent(student)) {
            throw new BizException(403, "该学员不在你负责的班级");
        }
        return student;
    }
}
