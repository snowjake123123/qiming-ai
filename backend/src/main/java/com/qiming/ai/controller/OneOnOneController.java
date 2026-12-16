package com.qiming.ai.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.*;
import com.qiming.ai.mapper.*;
import com.qiming.ai.service.CampusService;
import com.qiming.ai.service.LessonConflictService;
import com.qiming.ai.service.ActionPermissionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 1对1 排课与教师调度：1对1 课次同样落在 edu_lesson（班级为空 + 学员有值），
 * 因此老师 / 教室冲突校验、点名、结课消课全部复用班级课次那套逻辑。
 * 老师不限制校区，跨校区上课时按所选校区的教室资源排课。
 */
@Slf4j
@RestController
@RequestMapping("/api/one-on-one")
@RequiredArgsConstructor
public class OneOnOneController {

    private final LessonMapper lessonMapper;
    private final StudentMapper studentMapper;
    private final SysUserMapper userMapper;
    private final ClassroomMapper classroomMapper;
    private final CampusMapper campusMapper;
    private final AttendanceMapper attendanceMapper;
    private final EduMakeupLessonMapper makeupMapper;
    private final TrialMapper trialMapper;
    private final HourPackageMapper packageMapper;
    private final LessonHourLogMapper hourLogMapper;
    private final ScopeService scopeService;
    private final CampusService campusService;
    private final LessonConflictService conflictService;
    private final ActionPermissionService actionPermissionService;

    /** 可排窗口：09:00-21:00，按 30 分钟粒度给空档 */
    private static final String WINDOW_START = "09:00";
    private static final String WINDOW_END = "21:00";
    private static final int SLOT_MINUTES = 30;

    /** 占用老师时间的补课 / 试听状态，与 LessonConflictService 口径一致 */
    private static final List<String> BUSY_MAKEUP_STATUS = List.of("SCHEDULED", "DONE");
    private static final List<String> BUSY_TRIAL_STATUS = List.of("BOOKED", "DONE", "CONVERTED");

    // ==================== 1对1 课次 ====================

    @GetMapping("/lessons")
    public Result<List<Map<String, Object>>> list(@RequestParam(required = false) String date,
                                                  @RequestParam(required = false) String from,
                                                  @RequestParam(required = false) String to,
                                                  @RequestParam(required = false) Long teacherId,
                                                  @RequestParam(required = false) Long studentId,
                                                  @RequestParam(required = false) Long campusId) {
        LambdaQueryWrapper<Lesson> query = new LambdaQueryWrapper<Lesson>()
                .eq(Lesson::getOrgId, UserContext.orgId())
                .isNull(Lesson::getClassId)
                .isNotNull(Lesson::getStudentId);
        if (notBlank(from) && notBlank(to)) {
            query.between(Lesson::getLessonDate, parseDay(from, LocalDate.now()), parseDay(to, LocalDate.now()));
        } else {
            query.eq(Lesson::getLessonDate, parseDay(date, LocalDate.now()));
        }
        Long teacher = teacherFilter(teacherId);
        if (teacher != null) {
            query.eq(Lesson::getTeacherId, teacher);
        }
        if (studentId != null) {
            if (scopeService.isTeacher()) {
                requireStudent(studentId);
            }
            query.eq(Lesson::getStudentId, studentId);
        }
        if (scopeService.isTeacher()) {
            List<Long> visibleStudentIds = scopeService.visibleStudentIds();
            if (visibleStudentIds != null) {
                if (visibleStudentIds.isEmpty()) {
                    return Result.ok(List.of());
                }
                query.in(Lesson::getStudentId, visibleStudentIds);
            }
        }
        Long campus = campusId != null ? campusId : scopeService.campusFilter();
        if (campus != null) {
            query.eq(Lesson::getCampusId, campus);
        }
        List<Lesson> lessons = lessonMapper.selectList(query
                .orderByAsc(Lesson::getLessonDate).orderByAsc(Lesson::getStartTime));
        return Result.ok(views(lessons));
    }

    /**
     * 1对1 课次详情：深链、刷新与跨模块回查共用
     */
    @GetMapping("/lessons/{id}")
    public Result<Map<String, Object>> detail(@PathVariable Long id) {
        Lesson lesson = requireOneOnOne(id);
        Student student = lesson.getStudentId() == null ? null : studentMapper.selectById(lesson.getStudentId());
        SysUser teacher = lesson.getTeacherId() == null ? null : userMapper.selectById(lesson.getTeacherId());
        Classroom room = lesson.getRoomId() == null ? null : classroomMapper.selectById(lesson.getRoomId());
        Campus campus = lesson.getCampusId() == null ? null : campusMapper.selectById(lesson.getCampusId());
        return Result.ok(view(lesson, student, teacher, room, campus));
    }

    public record SaveRequest(Long studentId, Long teacherId, Long roomId, Long campusId,
                              LocalDate lessonDate, String startTime, String endTime,
                              String courseName, String unitName) {
    }

    @PostMapping("/lessons")
    public Result<Map<String, Object>> create(@RequestBody SaveRequest request) {
        requireAcademicWrite();
        Student student = requireStudent(request.studentId());
        Long teacherId = resolveWriteTeacher(request.teacherId());
        LocalDate date = request.lessonDate() == null ? LocalDate.now() : request.lessonDate();
        String start = requireTime(request.startTime(), "开始时间");
        String end = requireTime(request.endTime(), "结束时间");
        ensureOrder(start, end);
        ensureWindow(start, end);
        ensureNotPast(date, start);
        checkConflicts(student, teacherId, request.roomId(), date, start, end, null);

        Lesson lesson = new Lesson();
        lesson.setOrgId(UserContext.orgId());
        lesson.setCampusId(resolveCampus(request.roomId(), request.campusId()));
        // 班级为空是 1对1 的唯一标识，容量、班级时段等校验都不再适用
        lesson.setClassId(null);
        lesson.setStudentId(student.getId());
        lesson.setCourseName(courseName(request.courseName()));
        lesson.setUnitName(unitName(request.unitName()));
        lesson.setLessonDate(date);
        lesson.setStartTime(start);
        lesson.setEndTime(end);
        lesson.setTeacherId(teacherId);
        lesson.setRoomId(request.roomId());
        lesson.setStatus("PLANNED");
        lessonMapper.insert(lesson);
        Classroom room = lesson.getRoomId() == null ? null : classroomMapper.selectById(lesson.getRoomId());
        Campus campus = lesson.getCampusId() == null ? null : campusMapper.selectById(lesson.getCampusId());
        return Result.ok(view(lesson, student, userMapper.selectById(teacherId), room, campus));
    }

    @PutMapping("/lessons/{id}")
    public Result<Map<String, Object>> update(@PathVariable Long id, @RequestBody SaveRequest request) {
        requireAcademicWrite();
        Lesson lesson = requireOneOnOne(id);
        if ("FINISHED".equals(lesson.getStatus())) {
            throw new BizException("已结课的 1对1 课次不能改期或换老师");
        }
        // PUT 按全量更新校验：缺日期、时间、教师直接 400，不再「只改传了的字段」静默成功
        if (request.lessonDate() == null || !notBlank(request.startTime())
                || !notBlank(request.endTime()) || request.teacherId() == null) {
            throw new BizException(400, "请完整填写课次日期、开始时间、结束时间与教师");
        }
        Student student = request.studentId() != null
                ? requireStudent(request.studentId()) : requireStudent(lesson.getStudentId());
        lesson.setLessonDate(request.lessonDate());
        lesson.setStartTime(requireTime(request.startTime(), "开始时间"));
        lesson.setEndTime(requireTime(request.endTime(), "结束时间"));
        lesson.setTeacherId(resolveWriteTeacher(request.teacherId()));
        if (request.roomId() != null) {
            lesson.setRoomId(request.roomId() == 0 ? null : request.roomId());
        }
        if (notBlank(request.courseName())) {
            lesson.setCourseName(courseName(request.courseName()));
        }
        if (request.unitName() != null) {
            lesson.setUnitName(unitName(request.unitName()));
        }
        lesson.setStudentId(student.getId());
        ensureOrder(lesson.getStartTime(), lesson.getEndTime());
        ensureWindow(lesson.getStartTime(), lesson.getEndTime());
        ensureNotPast(lesson.getLessonDate(), lesson.getStartTime());
        checkConflicts(student, lesson.getTeacherId(), lesson.getRoomId(), lesson.getLessonDate(),
                lesson.getStartTime(), lesson.getEndTime(), lesson.getId());
        if (request.roomId() != null || request.campusId() != null) {
            lesson.setCampusId(resolveCampus(lesson.getRoomId(), request.campusId()));
        }
        lessonMapper.updateById(lesson);
        Classroom room = lesson.getRoomId() == null ? null : classroomMapper.selectById(lesson.getRoomId());
        Campus campus = lesson.getCampusId() == null ? null : campusMapper.selectById(lesson.getCampusId());
        return Result.ok(view(lesson, student, userMapper.selectById(lesson.getTeacherId()), room, campus));
    }

    @DeleteMapping("/lessons/{id}")
    public Result<Map<String, Object>> delete(@PathVariable Long id) {
        requireAcademicWrite();
        Lesson lesson = requireOneOnOne(id);
        if ("FINISHED".equals(lesson.getStatus())) {
            throw new BizException("已结课的 1对1 课次不能取消");
        }
        // 与班级课次一致：取消即删除课次，并把挂在它上面的考勤一起清掉
        attendanceMapper.delete(new LambdaQueryWrapper<Attendance>().eq(Attendance::getLessonId, id));
        lessonMapper.deleteById(id);
        return Result.ok(Map.of("deleted", id));
    }

    /**
     * 1对1 完课核销：标记已结束并按学员课时余额消 1 节，记录到课以便家长端课表展示；
     * 与班级课次一致，重复完课不会重复扣课时，课时不足时返回 409，force=true 可继续扣并记欠课时。
     */
    @Transactional
    @PutMapping("/lessons/{id}/finish")
    public Result<Map<String, Object>> finish(@PathVariable Long id,
                                              @RequestParam(defaultValue = "false") boolean force) {
        requireAcademicWrite();
        Lesson lesson = requireOneOnOne(id);
        Student student = requireStudent(lesson.getStudentId());
        Map<String, Object> result = new LinkedHashMap<>();
        if ("FINISHED".equals(lesson.getStatus())) {
            result.put("alreadyFinished", true);
            result.put("deducted", 0);
            result.putAll(view(lesson, student, userMapper.selectById(lesson.getTeacherId()),
                    lesson.getRoomId() == null ? null : classroomMapper.selectById(lesson.getRoomId()),
                    lesson.getCampusId() == null ? null : campusMapper.selectById(lesson.getCampusId())));
            return Result.ok(result);
        }
        boolean available = hasAvailableHours(student);
        if (!available && !force) {
            throw new BizException(409, "学员「" + student.getName()
                    + "」已无可用课时，请先联系家长续费；如确认继续扣课，请传 force=true");
        }
        int total = student.getTotalLessons() == null ? 0 : student.getTotalLessons();
        int used = student.getUsedLessons() == null ? 0 : student.getUsedLessons();
        int owed = 0;
        if (available) {
            student.setUsedLessons(used + 1);
        } else {
            student.setUsedLessons(Math.min(total, used + 1));
            owed = 1;
            student.setOwedLessons((student.getOwedLessons() == null ? 0 : student.getOwedLessons()) + 1);
        }
        student.setLastStudyDate(lesson.getLessonDate());
        studentMapper.updateById(student);
        HourPackage pkg = available ? deductPackage(student) : null;
        lesson.setStatus("FINISHED");
        lessonMapper.updateById(lesson);
        // 写消课流水：报表、大屏课消与教师课酬都按 DEDUCT 统计，1对1 完课不能漏
        LessonHourLog hourLog = new LessonHourLog();
        hourLog.setOrgId(UserContext.orgId());
        hourLog.setStudentId(student.getId());
        hourLog.setLessonId(lesson.getId());
        hourLog.setPackageId(pkg == null ? null : pkg.getId());
        hourLog.setType("DEDUCT");
        hourLog.setHours(-1);
        hourLog.setBalanceAfter(Math.max(0,
                (student.getTotalLessons() == null ? 0 : student.getTotalLessons())
                        - (student.getUsedLessons() == null ? 0 : student.getUsedLessons())));
        hourLog.setRemark("1对1 完课消课 " + lesson.getLessonDate()
                + (lesson.getStartTime() == null ? "" : " " + lesson.getStartTime())
                + (owed > 0 ? " · 欠课时 1 节" : ""));
        hourLog.setOperatorId(UserContext.userId());
        hourLog.setCreatedAt(java.time.LocalDateTime.now());
        hourLogMapper.insert(hourLog);
        // 完课即视为到课，家长端课表与考勤都能看到结果
        Attendance record = attendanceMapper.selectOne(new LambdaQueryWrapper<Attendance>()
                .eq(Attendance::getLessonId, lesson.getId())
                .eq(Attendance::getStudentId, student.getId())
                .last("limit 1"));
        if (record == null) {
            record = new Attendance();
            record.setLessonId(lesson.getId());
            record.setStudentId(student.getId());
            record.setStatus("PRESENT");
            record.setCheckedAt(java.time.LocalDateTime.now());
            attendanceMapper.insert(record);
        } else {
            record.setStatus("PRESENT");
            record.setCheckedAt(java.time.LocalDateTime.now());
            attendanceMapper.updateById(record);
        }
        result.put("alreadyFinished", false);
        result.put("deducted", 1);
        result.put("owed", owed > 0);
        result.putAll(view(lesson, student, userMapper.selectById(lesson.getTeacherId()),
                lesson.getRoomId() == null ? null : classroomMapper.selectById(lesson.getRoomId()),
                lesson.getCampusId() == null ? null : campusMapper.selectById(lesson.getCampusId())));
        return Result.ok(result);
    }

    // ==================== 老师可用时间 ====================

    @GetMapping("/availability")
    public Result<Map<String, Object>> availability(@RequestParam(required = false) Long teacherId,
                                                    @RequestParam(required = false) String date,
                                                    @RequestParam(required = false) Long campusId) {
        Long teacher = teacherFilter(teacherId);
        if (teacher == null) {
            throw new BizException("请选择老师");
        }
        LocalDate day = parseDay(date, LocalDate.now());
        Long orgId = UserContext.orgId();
        SysUser teacherUser = userMapper.selectById(teacher);
        List<Map<String, Object>> occupied = new ArrayList<>();

        // 课次（含 1对1 与班级课次）占用的时段
        List<Lesson> lessons = lessonMapper.selectList(new LambdaQueryWrapper<Lesson>()
                .eq(Lesson::getOrgId, orgId)
                .eq(Lesson::getTeacherId, teacher)
                .eq(Lesson::getLessonDate, day)
                .ne(Lesson::getStatus, "CANCELED")
                .orderByAsc(Lesson::getStartTime));
        Map<Long, Student> lessonStudents = studentsOf(lessons);
        for (Lesson lesson : lessons) {
            Student student = lesson.getStudentId() == null ? null : lessonStudents.get(lesson.getStudentId());
            occupied.add(occupied("LESSON", lesson.getStartTime(), lesson.getEndTime(),
                    lesson.getClassId() == null ? oneOnOneLabel(student) : classLessonTitle(lesson),
                    lesson.getId(), lesson.getClassId() == null));
        }
        // 已排课 / 已完成的补课
        List<EduMakeupLesson> makeups = makeupMapper.selectList(new LambdaQueryWrapper<EduMakeupLesson>()
                .eq(EduMakeupLesson::getOrgId, orgId)
                .eq(EduMakeupLesson::getTeacherId, teacher)
                .eq(EduMakeupLesson::getMakeupDate, day)
                .in(EduMakeupLesson::getStatus, BUSY_MAKEUP_STATUS));
        for (EduMakeupLesson makeup : makeups) {
            occupied.add(occupied("MAKEUP", makeup.getStartTime(), makeup.getEndTime(),
                    notBlank(makeup.getTitle()) ? makeup.getTitle() : "补课单 " + makeup.getId(),
                    makeup.getId(), false));
        }
        // 试听（待试听 / 已到店 / 已转化）
        List<Trial> trials = trialMapper.selectList(new LambdaQueryWrapper<Trial>()
                .eq(Trial::getOrgId, orgId)
                .eq(Trial::getTeacherId, teacher)
                .eq(Trial::getTrialDate, day)
                .in(Trial::getStatus, BUSY_TRIAL_STATUS));
        for (Trial trial : trials) {
            occupied.add(occupied("TRIAL", trial.getStartTime(), trial.getEndTime(),
                    "试听 " + (trial.getChildName() == null ? "" : trial.getChildName()), trial.getId(), false));
        }
        occupied.sort(Comparator.comparing((Map<String, Object> item) -> String.valueOf(item.get("startTime"))));

        int busyNow = day.equals(LocalDate.now()) ? LocalTime.now().getHour() * 60 + LocalTime.now().getMinute() : -1;
        List<int[]> busyRanges = busyRanges(occupied);
        int windowStart = minutes(WINDOW_START, 9 * 60);
        int windowEnd = minutes(WINDOW_END, 21 * 60);
        List<Map<String, Object>> slots = new ArrayList<>();
        for (int start = windowStart; start + SLOT_MINUTES <= windowEnd; start += SLOT_MINUTES) {
            // 已经过去的时段不再作为可排空档
            if (busyNow >= 0 && start < busyNow) {
                continue;
            }
            final int slotStart = start;
            boolean busy = busyRanges.stream().anyMatch(range -> slotStart < range[1] && range[0] < slotStart + SLOT_MINUTES);
            if (busy) {
                continue;
            }
            Map<String, Object> slot = new LinkedHashMap<>();
            slot.put("startTime", hhmm(slotStart));
            slot.put("endTime", hhmm(slotStart + SLOT_MINUTES));
            slots.add(slot);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("teacherId", teacher);
        result.put("teacherName", teacherUser == null ? "" : teacherUser.getName());
        result.put("date", day.toString());
        result.put("campusId", campusId);
        result.put("windowStart", WINDOW_START);
        result.put("windowEnd", WINDOW_END);
        result.put("occupied", occupied);
        result.put("slots", slots);
        result.put("rooms", roomOptions(campusId));
        return Result.ok(result);
    }

    // ==================== 校验与视图 ====================

    /**
     * 学员同一时段只能有一节课：1对1 课次、所在班级的课次、已排补课都算占用
     */
    private void checkStudentConflict(Student student, LocalDate date, String start, String end, Long excludeLessonId) {
        List<Lesson> sameDay = lessonMapper.selectList(new LambdaQueryWrapper<Lesson>()
                .eq(Lesson::getOrgId, UserContext.orgId())
                .eq(Lesson::getLessonDate, date)
                .ne(Lesson::getStatus, "CANCELED")
                .and(w -> {
                    w.eq(Lesson::getStudentId, student.getId());
                    if (student.getClassId() != null) {
                        w.or().eq(Lesson::getClassId, student.getClassId());
                    }
                }));
        for (Lesson other : sameDay) {
            if (excludeLessonId != null && excludeLessonId.equals(other.getId())) {
                continue;
            }
            String otherStart = conflictService.normalizeTime(other.getStartTime(), "18:00");
            String otherEnd = conflictService.normalizeTime(other.getEndTime(), "19:00");
            if (start.compareTo(otherEnd) < 0 && otherStart.compareTo(end) < 0) {
                String label = other.getClassId() == null ? "1对1 课次" : "所在班级的课次";
                throw new BizException(409, "该学员 " + date + " " + otherStart + "-" + otherEnd
                        + " 已有" + label + "，同一时段不能重复排课");
            }
        }
        List<EduMakeupLesson> makeups = makeupMapper.selectList(new LambdaQueryWrapper<EduMakeupLesson>()
                .eq(EduMakeupLesson::getOrgId, UserContext.orgId())
                .eq(EduMakeupLesson::getStudentId, student.getId())
                .eq(EduMakeupLesson::getMakeupDate, date)
                .in(EduMakeupLesson::getStatus, BUSY_MAKEUP_STATUS));
        for (EduMakeupLesson makeup : makeups) {
            String otherStart = conflictService.normalizeTime(makeup.getStartTime(), "18:00");
            String otherEnd = conflictService.normalizeTime(makeup.getEndTime(), "19:00");
            if (start.compareTo(otherEnd) < 0 && otherStart.compareTo(end) < 0) {
                throw new BizException(409, "该学员 " + date + " " + otherStart + "-" + otherEnd
                        + " 已排了补课，同一时段不能重复排课");
            }
        }
    }

    private void checkConflicts(Student student, Long teacherId, Long roomId, LocalDate date,
                                String start, String end, Long excludeLessonId) {
        conflictService.checkTeacherConflict(teacherId, date, start, end, excludeLessonId);
        conflictService.checkRoomConflict(roomId, date, start, end, excludeLessonId);
        checkStudentConflict(student, date, start, end, excludeLessonId);
    }

    /**
     * 老师筛选：老师只能看自己，其他角色按传入值过滤（空表示全部）
     */
    private Long teacherFilter(Long teacherId) {
        if (scopeService.isTeacher()) {
            if (teacherId != null && !Objects.equals(teacherId, UserContext.userId())) {
                throw new BizException(403, "只能查看自己的 1对1 排课");
            }
            return UserContext.userId();
        }
        return teacherId;
    }

    /**
     * 写接口的老师：老师账号只能给自己排，其他角色必须指定
     */
    private Long resolveWriteTeacher(Long teacherId) {
        Long resolvedTeacherId = teacherId;
        if (scopeService.isTeacher()) {
            if (teacherId != null && !Objects.equals(teacherId, UserContext.userId())) {
                throw new BizException(403, "只能给自己排 1对1 课");
            }
            resolvedTeacherId = UserContext.userId();
        }
        if (resolvedTeacherId == null) {
            throw new BizException("请选择老师");
        }
        requireOrgTeacher(resolvedTeacherId);
        return resolvedTeacherId;
    }

    private void requireOrgTeacher(Long teacherId) {
        SysUser teacher = teacherId == null ? null : userMapper.selectById(teacherId);
        if (teacher == null || !Objects.equals(teacher.getOrgId(), UserContext.orgId())) {
            throw new BizException(404, "老师不存在");
        }
    }

    private Student requireStudent(Long studentId) {
        if (studentId == null) {
            throw new BizException("请选择学员");
        }
        Student student = studentMapper.selectById(studentId);
        if (student == null || !Objects.equals(student.getOrgId(), UserContext.orgId())) {
            throw new BizException(404, "学员不存在");
        }
        if (scopeService.isTeacher() && !scopeService.canAccessStudent(student)) {
            throw new BizException(403, "该学员不在你负责的班级");
        }
        return student;
    }

    private void requireLessonStudentAccess(Lesson lesson) {
        if (lesson.getStudentId() == null) {
            throw new BizException("1对1 课次缺少学员");
        }
        requireStudent(lesson.getStudentId());
    }

    private Lesson requireOneOnOne(Long id) {
        Lesson lesson = lessonMapper.selectById(id);
        if (lesson == null || !Objects.equals(lesson.getOrgId(), UserContext.orgId())
                || lesson.getClassId() != null || lesson.getStudentId() == null) {
            throw new BizException(404, "1对1 课次不存在");
        }
        // 老师只能维护自己带的 1对1 课次
        if (scopeService.isTeacher() && !Objects.equals(UserContext.userId(), lesson.getTeacherId())) {
            throw new BizException(403, "只能维护自己的 1对1 课次");
        }
        if (scopeService.isTeacher()) {
            requireLessonStudentAccess(lesson);
        }
        return lesson;
    }

    /**
     * 1对1 课次的校区：优先跟随教室，其次手动指定，最后落到当前校区，保证跨校区调度能对上教室
     */
    private Long resolveCampus(Long roomId, Long requested) {
        if (roomId != null) {
            Classroom room = classroomMapper.selectById(roomId);
            if (room == null || !Objects.equals(room.getOrgId(), UserContext.orgId())) {
                throw new BizException(404, "教室不存在");
            }
            if (room.getCampusId() != null) {
                return room.getCampusId();
            }
        }
        if (requested != null && requested > 0) {
            if (!campusService.belongs(UserContext.orgId(), requested)) {
                throw new BizException(404, "校区不存在");
            }
            return requested;
        }
        return campusService.currentCampusId();
    }

    /**
     * 可调度教室：所选校区的教室 + 没有归属校区的通用教室
     */
    private List<Map<String, Object>> roomOptions(Long campusId) {
        Long campus = campusId != null ? campusId : scopeService.campusFilter();
        return classroomMapper.selectList(new LambdaQueryWrapper<Classroom>()
                        .eq(Classroom::getOrgId, UserContext.orgId())
                        .orderByAsc(Classroom::getId)).stream()
                .filter(room -> !"DISABLED".equals(room.getStatus()))
                .filter(room -> campus == null || room.getCampusId() == null || Objects.equals(room.getCampusId(), campus))
                .map(room -> {
                    Map<String, Object> view = new LinkedHashMap<>();
                    view.put("id", room.getId());
                    view.put("name", room.getName());
                    view.put("campusId", room.getCampusId());
                    view.put("location", room.getLocation());
                    return view;
                }).toList();
    }

    private List<Map<String, Object>> views(List<Lesson> lessons) {
        if (lessons.isEmpty()) {
            return List.of();
        }
        Map<Long, Student> students = studentsOf(lessons);
        Map<Long, SysUser> teachers = usersOf(lessons.stream().map(Lesson::getTeacherId).filter(Objects::nonNull).distinct().toList());
        Map<Long, Classroom> rooms = roomsOf(lessons.stream().map(Lesson::getRoomId).filter(Objects::nonNull).distinct().toList());
        Map<Long, Campus> campuses = campusesOf(lessons.stream().map(Lesson::getCampusId).filter(Objects::nonNull).distinct().toList());
        return lessons.stream()
                .map(lesson -> view(lesson, students.get(lesson.getStudentId()),
                        lesson.getTeacherId() == null ? null : teachers.get(lesson.getTeacherId()),
                        lesson.getRoomId() == null ? null : rooms.get(lesson.getRoomId()),
                        lesson.getCampusId() == null ? null : campuses.get(lesson.getCampusId())))
                .toList();
    }

    private Map<Long, Student> studentsOf(List<Lesson> lessons) {
        List<Long> ids = lessons.stream().map(Lesson::getStudentId).filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        return studentMapper.selectBatchIds(ids).stream()
                .collect(Collectors.toMap(Student::getId, Function.identity(), (a, b) -> a));
    }

    private Map<Long, SysUser> usersOf(List<Long> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        return userMapper.selectBatchIds(ids).stream()
                .collect(Collectors.toMap(SysUser::getId, Function.identity(), (a, b) -> a));
    }

    private Map<Long, Classroom> roomsOf(List<Long> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        return classroomMapper.selectBatchIds(ids).stream()
                .collect(Collectors.toMap(Classroom::getId, Function.identity(), (a, b) -> a));
    }

    private Map<Long, Campus> campusesOf(List<Long> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        return campusMapper.selectBatchIds(ids).stream()
                .collect(Collectors.toMap(Campus::getId, Function.identity(), (a, b) -> a));
    }

    private Map<String, Object> view(Lesson lesson, Student student, SysUser teacher, Classroom room, Campus campus) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", lesson.getId());
        view.put("isOneOnOne", true);
        view.put("type", "ONE_ON_ONE");
        view.put("classId", null);
        view.put("className", oneOnOneLabel(student));
        view.put("studentId", lesson.getStudentId());
        view.put("studentName", student == null ? "" : student.getName());
        view.put("courseId", lesson.getCourseId());
        view.put("courseName", lesson.getCourseName());
        view.put("unitName", lesson.getUnitName());
        view.put("lessonDate", lesson.getLessonDate());
        view.put("startTime", lesson.getStartTime());
        view.put("endTime", lesson.getEndTime());
        view.put("status", lesson.getStatus());
        view.put("teacherId", lesson.getTeacherId());
        view.put("teacherName", teacher == null ? "" : teacher.getName());
        view.put("roomId", lesson.getRoomId());
        view.put("roomName", room == null ? "" : room.getName());
        view.put("campusId", lesson.getCampusId());
        view.put("campusName", campus == null ? "" : campus.getName());
        view.put("studentCount", 1);
        return view;
    }

    private String oneOnOneLabel(Student student) {
        return "1对1 · " + (student == null || student.getName() == null ? "学员" : student.getName());
    }

    private String classLessonTitle(Lesson lesson) {
        String name = lesson.getCourseName();
        return notBlank(name) ? name : "班级课次";
    }

    private Map<String, Object> occupied(String type, String startTime, String endTime, String title,
                                         Long sourceId, boolean oneOnOne) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("type", type);
        item.put("startTime", conflictService.normalizeTime(startTime, "18:00"));
        item.put("endTime", conflictService.normalizeTime(endTime, "19:00"));
        item.put("title", title);
        item.put("sourceId", sourceId);
        item.put("isOneOnOne", oneOnOne);
        return item;
    }

    private List<int[]> busyRanges(List<Map<String, Object>> occupied) {
        List<int[]> ranges = new ArrayList<>();
        for (Map<String, Object> item : occupied) {
            int start = minutes(String.valueOf(item.get("startTime")), -1);
            int end = minutes(String.valueOf(item.get("endTime")), -1);
            if (start < 0 || end <= start) {
                continue;
            }
            ranges.add(new int[]{start, end});
        }
        return ranges;
    }

    /** HH:mm 转当天分钟数 */
    private int minutes(String time, int fallback) {
        if (time == null || time.isBlank()) {
            return fallback;
        }
        String[] parts = conflictService.normalizeTime(time, "").split(":");
        try {
            int hour = Integer.parseInt(parts[0]);
            int minute = parts.length > 1 ? Integer.parseInt(parts[1]) : 0;
            return hour * 60 + minute;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private String hhmm(int minutes) {
        return String.format("%02d:%02d", minutes / 60, minutes % 60);
    }

    private String requireTime(String value, String label) {
        if (!notBlank(value)) {
            throw new BizException("请填写" + label);
        }
        return conflictService.normalizeTime(value, null);
    }

    private void ensureOrder(String start, String end) {
        if (start == null || end == null || start.compareTo(end) >= 0) {
            throw new BizException("结束时间需要晚于开始时间");
        }
    }

    /** 新建 / 改期都校验：不能把课排到已经过去的时间点 */
    private void ensureNotPast(LocalDate date, String start) {
        if (date == null || start == null) {
            return;
        }
        java.time.LocalTime time;
        try {
            time = java.time.LocalTime.parse(start);
        } catch (Exception e) {
            throw new BizException(400, "时间格式不正确，请使用 HH:mm");
        }
        if (java.time.LocalDateTime.of(date, time).isBefore(java.time.LocalDateTime.now())) {
            throw new BizException(400, "上课时间不能早于当前时间");
        }
    }

    /**
     * 接口层与页面时间轴保持同一可排窗口：07:00 这种不在时间轴内的课次不允许落库，避免出现「看不见的课」
     */
    private void ensureWindow(String start, String end) {
        int from = minuteOf(start);
        int to = minuteOf(end);
        int windowStart = minuteOf(WINDOW_START);
        int windowEnd = minuteOf(WINDOW_END);
        if (from < windowStart || to > windowEnd) {
            throw new BizException("1对1 排课时间需在 " + WINDOW_START + "-" + WINDOW_END + " 之间");
        }
        // 单节课时长兜底：1 分钟、8 小时这类异常值直接拒绝，不依赖前端下拉选项
        int duration = to - from;
        if (duration < 15 || duration > 240) {
            throw new BizException("单节课时长需在 15 ~ 240 分钟之间");
        }
    }

    private int minuteOf(String time) {
        try {
            String[] parts = String.valueOf(time).split(":");
            return Integer.parseInt(parts[0]) * 60 + Integer.parseInt(parts[1]);
        } catch (Exception e) {
            throw new BizException("时间格式不正确，请使用 HH:mm");
        }
    }

    /** 日期参数统一在这里解析：非法值返回 400，不能把 DateTimeParseException 抛成 500 */
    private LocalDate parseDay(String value, LocalDate fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            return LocalDate.parse(value.trim());
        } catch (java.time.format.DateTimeParseException e) {
            throw new BizException(400, "日期格式不正确，应为 yyyy-MM-dd");
        }
    }

    /** 课程名按数据库列宽限制，超长直接返回 400，不再让数据库抛 500 泄漏表结构 */
    private String courseName(String raw) {
        String value = notBlank(raw) ? raw.trim() : "1对1 定制课";
        if (value.length() > 64) {
            throw new BizException("课程名不能超过 64 个字符");
        }
        return value;
    }

    private String unitName(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        if (value.length() > 64) {
            throw new BizException("单元名不能超过 64 个字符");
        }
        return value;
    }

    /** 可用课时：汇总余额或未过期、未用完的有效课包 */
    private boolean hasAvailableHours(Student student) {
        int total = student.getTotalLessons() == null ? 0 : student.getTotalLessons();
        int used = student.getUsedLessons() == null ? 0 : student.getUsedLessons();
        if (total - used > 0) {
            return true;
        }
        return packageMapper.selectList(new LambdaQueryWrapper<HourPackage>()
                        .eq(HourPackage::getOrgId, UserContext.orgId())
                        .eq(HourPackage::getStudentId, student.getId())
                        .eq(HourPackage::getStatus, "ACTIVE"))
                .stream().anyMatch(pkg -> {
                    int pkgTotal = pkg.getTotalHours() == null ? 0 : pkg.getTotalHours();
                    int pkgUsed = pkg.getUsedHours() == null ? 0 : pkg.getUsedHours();
                    return pkgUsed < pkgTotal
                            && (pkg.getExpireDate() == null || !pkg.getExpireDate().isBefore(LocalDate.now()));
                });
    }

    /** 优先扣先到期的有效课包 */
    private HourPackage deductPackage(Student student) {
        List<HourPackage> packages = packageMapper.selectList(new LambdaQueryWrapper<HourPackage>()
                .eq(HourPackage::getOrgId, UserContext.orgId())
                .eq(HourPackage::getStudentId, student.getId())
                .eq(HourPackage::getStatus, "ACTIVE")
                .orderByAsc(HourPackage::getExpireDate)
                .orderByAsc(HourPackage::getId));
        for (HourPackage pkg : packages) {
            int total = pkg.getTotalHours() == null ? 0 : pkg.getTotalHours();
            int used = pkg.getUsedHours() == null ? 0 : pkg.getUsedHours();
            if (used >= total) {
                continue;
            }
            if (pkg.getExpireDate() != null && pkg.getExpireDate().isBefore(LocalDate.now())) {
                continue;
            }
            pkg.setUsedHours(used + 1);
            if (used + 1 >= total) {
                pkg.setStatus("EXHAUSTED");
            }
            packageMapper.updateById(pkg);
            return pkg;
        }
        return null;
    }

    private boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    /**
     * 排课是教务操作：招生顾问没有课表入口，直接按接口调用也要拦住
     */
    private void requireAcademicWrite() {
        // DENY 模式下动作矩阵放行即通过；LOG 模式保持原角色判断
        if (actionPermissionService.passThroughLegacy()) {
            return;
        }
        if (scopeService.isSales()) {
            throw actionPermissionService.legacyDenied("维护 1对1 排课");
        }
    }
}
