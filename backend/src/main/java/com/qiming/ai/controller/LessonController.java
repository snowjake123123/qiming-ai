package com.qiming.ai.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.RequireAction;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.service.ActionPermissionService;
import com.qiming.ai.entity.*;
import com.qiming.ai.mapper.*;
import com.qiming.ai.service.CampusService;
import com.qiming.ai.service.LessonConflictService;
import com.qiming.ai.service.LessonCourseService;
import com.qiming.ai.service.LessonReminderService;
import com.qiming.ai.service.TodoService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@Slf4j
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class LessonController {

    private final LessonMapper lessonMapper;
    private final EduClassMapper classMapper;
    private final StudentMapper studentMapper;
    private final AttendanceMapper attendanceMapper;
    private final SysUserMapper userMapper;
    private final LessonHourLogMapper hourLogMapper;
    private final ClassroomMapper classroomMapper;
    private final HourPackageMapper packageMapper;
    private final ScopeService scopeService;
    private final ActionPermissionService actionPermissionService;
    private final CampusService campusService;
    private final LessonConflictService conflictService;
    private final LessonCourseService lessonCourseService;
    private final LessonReminderService reminderService;
    private final TodoService todoService;
    private final com.qiming.ai.service.NotificationService notificationService;
    private final com.qiming.ai.service.AssessmentService assessmentService;
    private final com.qiming.ai.service.MakeupService makeupService;

    @GetMapping("/lessons")
    public Result<List<Map<String, Object>>> list(@RequestParam(required = false) String date,
                                                  @RequestParam(required = false) String from,
                                                  @RequestParam(required = false) String to,
                                                  @RequestParam(required = false) Long classId) {
        LambdaQueryWrapper<Lesson> query = new LambdaQueryWrapper<Lesson>()
                .eq(Lesson::getOrgId, UserContext.orgId());
        // 老师端课次列表要合并自己的 1对1 课次（没有班级），否则老师只能去「1对1 排课」里看；
        // 校长 / 顾问的班级列表仍只返回班级课次，避免 1对1 混进班级课表
        if (!scopeService.isTeacher()) {
            query.isNotNull(Lesson::getClassId);
        }
        if (from != null && !from.isBlank() && to != null && !to.isBlank()) {
            query.between(Lesson::getLessonDate, parseDay(from, LocalDate.now()), parseDay(to, LocalDate.now()));
        } else {
            LocalDate day = parseDay(date, LocalDate.now());
            query.eq(Lesson::getLessonDate, day);
        }
        if (classId != null) {
            query.eq(Lesson::getClassId, classId);
        }
        Long campus = scopeService.campusFilter();
        if (campus != null) {
            query.eq(Lesson::getCampusId, campus);
        }
        List<Long> visible = scopeService.visibleClassIds();
        if (visible != null) {
            if (visible.isEmpty()) {
                // 老师没有班级时仍要看自己的 1对1 课次
                query.isNull(Lesson::getClassId)
                        .eq(Lesson::getTeacherId, UserContext.userId())
                        .isNotNull(Lesson::getStudentId);
            } else {
                query.and(w -> w.in(Lesson::getClassId, visible)
                        .or(x -> x.isNull(Lesson::getClassId)
                                .eq(Lesson::getTeacherId, UserContext.userId())
                                .isNotNull(Lesson::getStudentId)));
            }
        }
        List<Lesson> lessons = lessonMapper.selectList(query
                .orderByAsc(Lesson::getLessonDate).orderByAsc(Lesson::getStartTime));
        List<Map<String, Object>> views = new ArrayList<>(lessons.stream().map(this::view).toList());
        // 补课也要出现在老师课表里：已排课 / 已完成的补课按课次口径合并返回
        LocalDate rangeFrom = from != null && !from.isBlank() ? parseDay(from, LocalDate.now())
                : parseDay(date, LocalDate.now());
        LocalDate rangeTo = to != null && !to.isBlank() ? parseDay(to, rangeFrom) : rangeFrom;
        views.addAll(makeupService.scheduleEntries(UserContext.orgId(), rangeFrom, rangeTo, null, null, classId));
        views.sort(SCHEDULE_ORDER);
        return Result.ok(views);
    }

    /** 课次与补课混合排序：先按日期再按开始时间，课表顺序与原来一致 */
    private static final Comparator<Map<String, Object>> SCHEDULE_ORDER = Comparator
            .comparing((Map<String, Object> item) -> String.valueOf(item.get("lessonDate")))
            .thenComparing(item -> item.get("startTime") == null ? "" : String.valueOf(item.get("startTime")));

    public record SaveRequest(Long classId, Long courseId, LocalDate lessonDate, String startTime, String endTime,
                              String courseName, String unitName, Long teacherId, Long roomId,
                              List<Integer> weekdays, Integer weeks) {
    }

    @Transactional
    @PostMapping("/lessons")
    public Result<Map<String, Object>> create(@RequestBody SaveRequest request) {
        requireAcademicWrite();
        if (request.classId() == null) {
            throw new BizException("请选择班级");
        }
        EduClass clazz = classMapper.selectById(request.classId());
        if (clazz == null || !Objects.equals(clazz.getOrgId(), UserContext.orgId())) {
            throw new BizException("班级不存在");
        }
        if (scopeService.isTeacher() && !Objects.equals(clazz.getTeacherId(), UserContext.userId())) {
            throw new BizException(403, "只能给自己带的班级排课");
        }
        // 课程名只认班级当前课程（courseName 为空时按班级 courseId 查课程字典），
        // 客户端传来的 courseName 一律忽略，unitName 保留客户端值
        LessonCourseService.CourseSnapshot course = lessonCourseService.of(clazz);
        String unitName = notBlank(request.unitName()) ? request.unitName() : clazz.getUnitName();
        String startTime = notBlank(request.startTime()) ? request.startTime() : "18:00";
        String endTime = notBlank(request.endTime()) ? request.endTime() : "19:00";
        Long teacherId = request.teacherId() != null ? request.teacherId() : clazz.getTeacherId();
        Long roomId = request.roomId() != null ? request.roomId() : clazz.getRoomId();
        LocalDate start = request.lessonDate() == null ? LocalDate.now() : request.lessonDate();

        List<Integer> weekdays = request.weekdays() == null ? List.of()
                : request.weekdays().stream().filter(d -> d != null && d >= 1 && d <= 7)
                .distinct().toList();
        int weeks = request.weeks() == null ? 1 : Math.min(Math.max(1, request.weeks()), 26);

        if (weekdays.isEmpty()) {
            conflictService.checkClassConflict(clazz.getId(), start, startTime, endTime, null);
            conflictService.checkTeacherConflict(teacherId, start, startTime, endTime, null);
            conflictService.checkRoomConflict(roomId, start, startTime, endTime, null);
            conflictService.checkClassStudentConflict(clazz.getId(), start, startTime, endTime, null);
            Lesson lesson = newLesson(clazz.getId(), lessonCampus(clazz), course.courseId(), course.courseName(), unitName, start,
                    startTime, endTime, teacherId, roomId);
            lessonMapper.insert(lesson);
            reminderService.syncLesson(lesson, false);
            return Result.ok(Map.of("created", 1, "lessons", List.of(view(lesson))));
        }

        LocalDate end = start.plusWeeks(weeks).minusDays(1);
        List<Map<String, Object>> created = new ArrayList<>();
        for (LocalDate day = start; !day.isAfter(end); day = day.plusDays(1)) {
            if (!weekdays.contains(day.getDayOfWeek().getValue())) {
                continue;
            }
            long exists = lessonMapper.selectCount(new LambdaQueryWrapper<Lesson>()
                    .eq(Lesson::getOrgId, UserContext.orgId())
                    .eq(Lesson::getClassId, clazz.getId())
                    .eq(Lesson::getLessonDate, day)
                    .eq(Lesson::getStartTime, startTime)
                    // 已取消的不算占用：同班同日同起点允许重新排课
                    .ne(Lesson::getStatus, "CANCELED"));
            if (exists > 0) {
                continue;
            }
            try {
                conflictService.checkClassConflict(clazz.getId(), day, startTime, endTime, null);
                conflictService.checkTeacherConflict(teacherId, day, startTime, endTime, null);
                conflictService.checkRoomConflict(roomId, day, startTime, endTime, null);
                conflictService.checkClassStudentConflict(clazz.getId(), day, startTime, endTime, null);
            } catch (BizException conflict) {
                throw new BizException(conflict.getMessage() + "（批量排课在 " + day + " 冲突，请先调整时间、老师或教室）");
            }
            Lesson lesson = newLesson(clazz.getId(), lessonCampus(clazz), course.courseId(), course.courseName(), unitName, day,
                    startTime, endTime, teacherId, roomId);
            lessonMapper.insert(lesson);
            reminderService.syncLesson(lesson, false);
            created.add(view(lesson));
        }
        if (created.isEmpty()) {
            throw new BizException("这个时间段已经排过课了，请换个时间或日期");
        }
        return Result.ok(Map.of("created", created.size(), "lessons", created));
    }

    private Lesson newLesson(Long classId, Long campusId, Long courseId, String courseName, String unitName,
                             LocalDate date, String startTime, String endTime, Long teacherId, Long roomId) {
        Lesson lesson = new Lesson();
        lesson.setOrgId(UserContext.orgId());
        lesson.setCampusId(campusId);
        lesson.setClassId(classId);
        lesson.setCourseId(courseId);
        lesson.setCourseName(courseName);
        lesson.setUnitName(unitName);
        lesson.setLessonDate(date);
        lesson.setStartTime(startTime);
        lesson.setEndTime(endTime);
        lesson.setTeacherId(teacherId);
        lesson.setRoomId(roomId);
        lesson.setStatus("PLANNED");
        return lesson;
    }

    public record UpdateRequest(LocalDate lessonDate, String startTime, String endTime,
                                String unitName, Long teacherId, Long courseId, Long roomId) {
    }

    /**
     * 调整排课：改时间、换老师、换单元，已结束的课程不允许改
     */
    @Transactional
    @PutMapping("/lessons/{id}")
    public Result<Map<String, Object>> update(@PathVariable Long id, @RequestBody UpdateRequest request) {
        requireAcademicWrite();
        Lesson lesson = requireLesson(id);
        if ("FINISHED".equals(lesson.getStatus())) {
            throw new BizException("已结束的课程不能调整");
        }
        LocalDate originDate = lesson.getLessonDate();
        String originStart = lesson.getStartTime();
        String originEnd = lesson.getEndTime();
        if (request.lessonDate() != null) {
            lesson.setLessonDate(request.lessonDate());
        }
        if (notBlank(request.startTime())) {
            lesson.setStartTime(request.startTime());
        }
        if (notBlank(request.endTime())) {
            lesson.setEndTime(request.endTime());
        }
        if (request.unitName() != null) {
            lesson.setUnitName(request.unitName());
        }
        if (request.teacherId() != null) {
            lesson.setTeacherId(request.teacherId());
        }
        // 课程名始终跟随班级当前课程（单节课不允许把课程改成班级以外的课程），
        // 否则同一班级的课次会再次出现多个课程名
        LessonCourseService.CourseSnapshot course = lessonCourseService.ofClass(lesson.getClassId());
        if (!course.courseName().isEmpty()) {
            lesson.setCourseId(course.courseId());
            lesson.setCourseName(course.courseName());
        }
        if (request.roomId() != null) {
            lesson.setRoomId(request.roomId());
        }
        // 只有改了上课时段才校验班级时段冲突：历史脏数据（同班同时段两节课）里的课次仍然可以改单元、老师
        boolean slotChanged = !Objects.equals(originDate, lesson.getLessonDate())
                || !Objects.equals(originStart, lesson.getStartTime())
                || !Objects.equals(originEnd, lesson.getEndTime());
        if (slotChanged) {
            conflictService.checkClassConflict(lesson.getClassId(), lesson.getLessonDate(),
                    lesson.getStartTime(), lesson.getEndTime(), lesson.getId());
        }
        conflictService.checkTeacherConflict(lesson.getTeacherId(), lesson.getLessonDate(),
                lesson.getStartTime(), lesson.getEndTime(), lesson.getId());
        conflictService.checkRoomConflict(lesson.getRoomId(), lesson.getLessonDate(),
                lesson.getStartTime(), lesson.getEndTime(), lesson.getId());
        if (slotChanged) {
            conflictService.checkClassStudentConflict(lesson.getClassId(), lesson.getLessonDate(),
                    lesson.getStartTime(), lesson.getEndTime(), lesson.getId());
        }
        lessonMapper.updateById(lesson);
        // 调课 / 换老师 / 换教室 / 换单元后立刻回写该课次已有提醒的时间文案
        reminderService.syncLesson(lesson, false);
        return Result.ok(view(lesson));
    }

    @RequireAction("lesson.cancel")
    @DeleteMapping("/lessons/{id}")
    public Result<Map<String, Object>> delete(@PathVariable Long id) {
        requireAcademicWrite();
        Lesson lesson = requireLesson(id);
        if ("FINISHED".equals(lesson.getStatus())) {
            throw new BizException("已结束的课程不能删除");
        }
        attendanceMapper.delete(new LambdaQueryWrapper<Attendance>().eq(Attendance::getLessonId, id));
        lessonMapper.deleteById(id);
        // 课次删了，挂在它上面的提醒一并失效，避免家长端还收到不存在的课
        reminderService.invalidate(id);
        return Result.ok(Map.of("deleted", id));
    }

    private LocalDate parseDay(String text, LocalDate fallback) {
        if (text == null || text.isBlank()) {
            return fallback;
        }
        try {
            return LocalDate.parse(text.trim());
        } catch (Exception e) {
            // 日期非法不能静默按今天处理，否则用户以为筛选成功、看到的却是另一天的课表
            throw new BizException(400, "日期格式不正确，应为 yyyy-MM-dd");
        }
    }

    private boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    /**
     * 排课、点名、结课是教务操作：招生顾问没有课表与考勤入口，直接按 id 调用也要拦住
     */
    private void requireAcademicWrite() {
        if (actionPermissionService.passThroughLegacy()) {
            return;
        }
        if (scopeService.isSales()) {
            throw actionPermissionService.legacyDenied("维护课表与考勤");
        }
    }

    /**
     * 课次校区跟随班级：班级没分配校区时落到当前校区，保证切换校区后课表 / 上课提醒能对上
     */
    private Long lessonCampus(EduClass clazz) {
        return clazz.getCampusId() != null ? clazz.getCampusId() : campusService.currentCampusId();
    }

    @GetMapping("/lessons/{id}")
    public Result<Map<String, Object>> detail(@PathVariable Long id) {
        Lesson lesson = requireLesson(id);
        EduClass clazz = lesson.getClassId() == null ? null : classMapper.selectById(lesson.getClassId());
        // 1对1 课次只有一名学员：点名抽屉直接按 student_id 出名单，和班级课次共用同一份结构
        List<Student> students = lesson.getClassId() == null && lesson.getStudentId() != null
                ? studentMapper.selectBatchIds(List.of(lesson.getStudentId()))
                : studentMapper.selectList(new LambdaQueryWrapper<Student>()
                .eq(Student::getClassId, lesson.getClassId()).orderByAsc(Student::getId));
        Map<Long, Attendance> attendance = attendanceMapper.selectList(new LambdaQueryWrapper<Attendance>()
                        .eq(Attendance::getLessonId, id)).stream()
                .collect(Collectors.toMap(Attendance::getStudentId, Function.identity()));

        List<Map<String, Object>> studentViews = students.stream().map(s -> {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("id", s.getId());
            view.put("name", s.getName());
            view.put("avatarColor", s.getAvatarColor());
            view.put("rankLevel", s.getRankLevel());
            Attendance record = attendance.get(s.getId());
            view.put("attendance", record == null ? null : record.getStatus());
            view.put("lateMinutes", record == null ? null : record.getLateMinutes());
            // 拍照点名与到校/签退：老师点名抽屉回显照片、时间与是否已异常标记
            view.put("photoKey", record == null ? null : record.getPhotoKey());
            view.put("checkInTime", record == null ? null : record.getCheckInTime());
            view.put("checkOutTime", record == null ? null : record.getCheckOutTime());
            return view;
        }).toList();

        Map<String, Object> result = view(lesson);
        // 1对1 课次的 className 已在 view 里按「1对1 · 学员名」生成，这里不能再用班级名覆盖
        if (lesson.getClassId() != null) {
            result.put("className", clazz == null ? "" : clazz.getName());
        }
        result.put("unitName", lesson.getUnitName());
        result.put("students", studentViews);
        return Result.ok(result);
    }

    public record AttendanceRequest(List<Item> items) {
        /**
         * photoKey 复用文件上传接口返回的 url；checkInTime / checkOutTime 可传 HH:mm 或完整时间
         */
        public record Item(Long studentId, String status, Integer lateMinutes,
                           String photoKey, String checkInTime, String checkOutTime) {
        }
    }

    @PostMapping("/lessons/{id}/attendance")
    public Result<Map<String, Object>> attendance(@PathVariable Long id, @RequestBody AttendanceRequest request) {
        requireAcademicWrite();
        Lesson lesson = requireLesson(id);
        // 已结课课次再点名 = 改考勤/补点名，按高风险动作单独校验
        if ("FINISHED".equals(lesson.getStatus())) {
            actionPermissionService.check(UserContext.orgId(), UserContext.userId(), UserContext.get().role(),
                    "lesson.rollcallOverride", null, "LESSON", id, "已结课课次补点名", null);
        }
        if (request.items() == null || request.items().isEmpty()) {
            throw new BizException("请提交点名结果");
        }
        Long orgId = UserContext.orgId();
        int notified = 0;
        for (AttendanceRequest.Item item : request.items()) {
            String status = item.status() == null ? "PRESENT" : item.status().trim().toUpperCase();
            if (!List.of("PRESENT", "LATE", "ABSENT", "LEAVE").contains(status)) {
                throw new BizException("考勤状态不合法：" + item.status());
            }
            Integer lateMinutes = "LATE".equals(status)
                    ? (item.lateMinutes() == null ? 10 : Math.max(1, item.lateMinutes())) : null;
            Attendance existing = attendanceMapper.selectOne(new LambdaQueryWrapper<Attendance>()
                    .eq(Attendance::getLessonId, id).eq(Attendance::getStudentId, item.studentId())
                    .last("limit 1"));
            if (existing == null) {
                existing = new Attendance();
                existing.setLessonId(id);
                existing.setStudentId(item.studentId());
                existing.setStatus(status);
                existing.setLateMinutes(lateMinutes);
                existing.setCheckedAt(LocalDateTime.now());
            } else {
                existing.setStatus(status);
                existing.setLateMinutes(lateMinutes);
                existing.setCheckedAt(LocalDateTime.now());
            }
            // 拍照点名：不传照片保持原样，传空串表示清空
            if (item.photoKey() != null) {
                String photo = item.photoKey().trim();
                existing.setPhotoKey(photo.isEmpty() ? null : clipText(photo, 300));
            }
            // 到校 / 签退：只有从「没有时间」变成「有时间」才通知家长，重复保存不重复打扰
            LocalDateTime checkIn = resolveCheckTime(lesson, item.checkInTime());
            boolean checkInNotified = false;
            if (checkIn != null) {
                checkInNotified = existing.getCheckInTime() == null;
                existing.setCheckInTime(checkIn);
            }
            LocalDateTime checkOut = resolveCheckTime(lesson, item.checkOutTime());
            boolean checkOutNotified = false;
            if (checkOut != null) {
                checkOutNotified = existing.getCheckOutTime() == null;
                existing.setCheckOutTime(checkOut);
            }
            if (existing.getId() == null) {
                attendanceMapper.insert(existing);
            } else {
                attendanceMapper.updateById(existing);
            }
            if (checkInNotified) {
                notifyAttendanceCheck(orgId, existing.getStudentId(), "到校", checkIn);
                notified++;
            }
            if (checkOutNotified) {
                notifyAttendanceCheck(orgId, existing.getStudentId(), "签退", checkOut);
                notified++;
            }
        }
        return Result.ok(Map.of("saved", request.items().size(), "notified", notified));
    }

    public record AttendanceCheckRequest(Long studentId, String action, String time) {
    }

    /**
     * 到校 / 签退两个动作：按学员逐条记录时间，并给家长发一条消息（孩子姓名 + 时间）
     */
    @PostMapping("/lessons/{id}/attendance/check")
    public Result<Map<String, Object>> attendanceCheck(@PathVariable Long id,
                                                       @RequestBody AttendanceCheckRequest request) {
        requireAcademicWrite();
        Lesson lesson = requireLesson(id);
        if (request.studentId() == null) {
            throw new BizException("请选择学员");
        }
        String action = request.action() == null ? "CHECK_IN" : request.action().trim().toUpperCase();
        if (!List.of("CHECK_IN", "CHECK_OUT").contains(action)) {
            throw new BizException("考勤动作不合法：" + request.action());
        }
        Attendance record = attendanceMapper.selectOne(new LambdaQueryWrapper<Attendance>()
                .eq(Attendance::getLessonId, id).eq(Attendance::getStudentId, request.studentId())
                .last("limit 1"));
        if (record == null) {
            record = new Attendance();
            record.setLessonId(id);
            record.setStudentId(request.studentId());
            record.setStatus("PRESENT");
            record.setCheckedAt(LocalDateTime.now());
        }
        LocalDateTime when = resolveCheckTime(lesson, request.time());
        if (when == null) {
            when = LocalDateTime.now();
        }
        String label = "CHECK_IN".equals(action) ? "到校" : "签退";
        if ("CHECK_IN".equals(action)) {
            record.setCheckInTime(when);
        } else {
            record.setCheckOutTime(when);
        }
        if (record.getCheckedAt() == null) {
            record.setCheckedAt(LocalDateTime.now());
        }
        if (record.getId() == null) {
            attendanceMapper.insert(record);
        } else {
            attendanceMapper.updateById(record);
        }
        boolean notified = notifyAttendanceCheck(UserContext.orgId(), record.getStudentId(), label, when);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("studentId", record.getStudentId());
        result.put("status", record.getStatus());
        result.put("checkInTime", record.getCheckInTime());
        result.put("checkOutTime", record.getCheckOutTime());
        result.put("notified", notified);
        return Result.ok(result);
    }

    /**
     * 到校 / 签退给家长发通知；学员不存在或没绑定家长时静默跳过，不影响点名
     */
    private boolean notifyAttendanceCheck(Long orgId, Long studentId, String label, LocalDateTime when) {
        Student student = studentId == null ? null : studentMapper.selectById(studentId);
        if (student == null || !Objects.equals(student.getOrgId(), orgId)) {
            return false;
        }
        String time = when.format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
        try {
            notificationService.notifyStudent(orgId, studentId, "ATTENDANCE", "孩子已" + label,
                    "您的孩子 " + student.getName() + " 已于 " + time + " " + label + "，"
                            + ("到校".equals(label) ? "请放心。" : "请注意接送安全。"),
                    "LESSON", null);
            return true;
        } catch (Exception e) {
            log.warn("attendance {} notify failed student={}, reason={}", label, studentId, e.getMessage());
            return false;
        }
    }

    /**
     * 到校 / 签退时间解析：支持 HH:mm（按课次日期补全）与完整时间，空值返回 null
     */
    private LocalDateTime resolveCheckTime(Lesson lesson, String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String text = raw.trim().replace(' ', 'T');
        try {
            if (text.length() == 5) {
                LocalDate date = lesson == null || lesson.getLessonDate() == null
                        ? LocalDate.now() : lesson.getLessonDate();
                return LocalDateTime.of(date, java.time.LocalTime.parse(text));
            }
            return LocalDateTime.parse(text);
        } catch (Exception e) {
            throw new BizException("到校/签退时间格式不正确：" + raw);
        }
    }

    private String clipText(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }

    /**
     * 结束课程：到课 / 迟到 / 旷课各扣 1 课时，请假不扣；有课包时优先扣课包，重复结束不会重复扣
     */
    @Transactional
    @PutMapping("/lessons/{id}/finish")
    public Result<Map<String, Object>> finish(@PathVariable Long id,
                                              @RequestParam(defaultValue = "false") boolean force) {
        requireAcademicWrite();
        Lesson lesson = requireLesson(id);
        // force=true 属于强制结课，按高风险动作单独校验（普通结课不受影响）
        if (force) {
            actionPermissionService.check(UserContext.orgId(), UserContext.userId(), UserContext.get().role(),
                    "lesson.finishOverride", null, "LESSON", id, "强制结课", null);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        if ("FINISHED".equals(lesson.getStatus())) {
            result.put("deducted", 0);
            result.put("alreadyFinished", true);
            // 已结课但缺测评（例如上次出题失败、历史数据没走过结课）：重复结课顺手补一次，不会重复出题
            result.put("assessmentCreated", 0);
            // 1对1 课次没有班级，课后测评按班级下发，这里只结课消课不出测评
            result.put("assessmentPending", lesson.getClassId() != null);
            if (lesson.getClassId() != null) {
                scheduleAssessment(lesson, result);
            }
            return Result.ok(result);
        }
        List<Attendance> records = attendanceMapper.selectList(new LambdaQueryWrapper<Attendance>()
                .eq(Attendance::getLessonId, id)
                .in(Attendance::getStatus, List.of("PRESENT", "LATE", "ABSENT")));
        if (!force) {
            List<String> insufficient = new ArrayList<>();
            for (Attendance record : records) {
                Student student = studentMapper.selectById(record.getStudentId());
                if (student == null || !Objects.equals(student.getOrgId(), UserContext.orgId())) {
                    continue;
                }
                if (!hasAvailableHours(student, lesson)) {
                    insufficient.add(student.getName());
                }
            }
            if (!insufficient.isEmpty()) {
                throw new BizException(409, "课时不足：" + String.join("、", insufficient)
                        + " 已无可用课时，请先联系家长续费；如确认继续扣课，请点击「仍然结束课程」");
            }
        }
        lesson.setStatus("FINISHED");
        lessonMapper.updateById(lesson);
        // 结课后关闭「未点名 / 已点名待结课」提醒，避免红标与待办残留
        todoService.closePendingByRef(lesson.getOrgId(), com.qiming.ai.job.LessonStatusJob.TODO_TYPE,
                "LESSON", lesson.getId(), UserContext.userId());
        todoService.closePendingByRef(lesson.getOrgId(), com.qiming.ai.job.LessonStatusJob.TODO_FINISH_TYPE,
                "LESSON", lesson.getId(), UserContext.userId());

        int deducted = 0;
        int lateCount = 0;
        int overdraftCount = 0;
        int owedCount = 0;
        for (Attendance record : records) {
            Student student = studentMapper.selectById(record.getStudentId());
            if (student == null || !Objects.equals(student.getOrgId(), UserContext.orgId())) {
                continue;
            }
            int used = student.getUsedLessons() == null ? 0 : student.getUsedLessons();
            int total = student.getTotalLessons() == null ? 0 : student.getTotalLessons();
            // 可用课时（汇总余额 + 有效课包）不足时先扣到 0，差额记进欠课时台账，账面不出现负数
            boolean insufficient = !hasAvailableHours(student, lesson);
            int owed = 0;
            if (insufficient) {
                student.setUsedLessons(Math.min(total, used + 1));
                owed = 1;
                student.setOwedLessons((student.getOwedLessons() == null ? 0 : student.getOwedLessons()) + owed);
                owedCount += owed;
            } else {
                student.setUsedLessons(used + 1);
            }
            student.setLastStudyDate(lesson.getLessonDate());
            studentMapper.updateById(student);

            HourPackage pkg = insufficient ? null : deductPackage(student, lesson);
            // 课包和汇总课时都没有余额时，转成续费待办 + 家长消息，避免账面课时悄悄变成负数没人管
            if (pkg == null && total - (used + 1) < 0) {
                overdraftCount++;
                todoService.createIfAbsent(UserContext.orgId(), lesson.getCampusId(), "LESSON_OVERDRAFT",
                        "课时不足：" + student.getName(),
                        "本次上课扣课时后余额不足，请尽快联系家长续费；课程 " + lesson.getLessonDate()
                                + (lesson.getStartTime() == null ? "" : " " + lesson.getStartTime()),
                        "STUDENT", student.getId(), lesson.getTeacherId(), LocalDateTime.now().plusDays(1));
                notificationService.notifyStudent(UserContext.orgId(), student.getId(), "LESSON",
                        "课时不足提醒",
                        "孩子 " + student.getName() + " 本次上课后可用课时已不足，请尽快联系老师续费，以免影响后续上课。",
                        "STUDENT", student.getId());
            }
            LessonHourLog log = new LessonHourLog();
            log.setOrgId(UserContext.orgId());
            log.setStudentId(student.getId());
            log.setLessonId(lesson.getId());
            log.setPackageId(pkg == null ? null : pkg.getId());
            log.setType("DEDUCT");
            log.setHours(-1);
            log.setBalanceAfter(Math.max(0, (student.getTotalLessons() == null ? 0 : student.getTotalLessons())
                    - (used + 1)));
            String suffix = "LATE".equals(record.getStatus()) ? "（迟到）"
                    : "ABSENT".equals(record.getStatus()) ? "（旷课）" : "";
            String remarkText = "上课消课 " + lesson.getLessonDate() + " "
                    + (lesson.getStartTime() == null ? "" : lesson.getStartTime()) + suffix;
            if (owed > 0) {
                remarkText += " · 欠课时 " + owed + " 节（可用课时不足，先扣到 0）";
            }
            log.setRemark(remarkText);
            log.setOperatorId(UserContext.userId());
            log.setCreatedAt(LocalDateTime.now());
            hourLogMapper.insert(log);
            if ("LATE".equals(record.getStatus())) {
                lateCount++;
            }
            deducted++;
        }
        result.put("deducted", deducted);
        result.put("late", lateCount);
        result.put("overdraft", overdraftCount);
        result.put("owed", owedCount);
        result.put("alreadyFinished", false);
        // 结课后自动生成课后动态测评并下发给家长，形成「上课—测评—反馈—续费」闭环；
        // 1对1 课次没有班级与课程归属，不生成课后测评，只按考勤消 1 课时
        result.put("assessmentCreated", 0);
        result.put("assessmentPending", lesson.getClassId() != null);
        if (lesson.getClassId() != null) {
            scheduleAssessment(lesson, result);
        }
        return Result.ok(result);
    }

    /**
     * 课后测评在事务提交之后再生成：AI 出题慢或失败都不影响结课与扣课时落库；
     * 生成失败由 AssessmentService 写日志 + 生成「测评生成失败」待办，并通过 warnings 回传前端。
     */
    private void scheduleAssessment(Lesson lesson, Map<String, Object> result) {
        Runnable generate = () -> {
            try {
                com.qiming.ai.service.AssessmentService.GenerationResult generated =
                        assessmentService.generateForLesson(lesson);
                result.put("assessmentCreated", generated.created());
                result.put("assessmentPending", false);
                if (generated.warning() != null) {
                    result.put("warnings", List.of(generated.warning()));
                }
            } catch (Exception e) {
                log.error("结课后生成测评异常：课次 {}", lesson.getId(), e);
                result.put("assessmentPending", false);
                result.put("warnings", List.of("测评生成失败：课次" + lesson.getId()));
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    generate.run();
                }
            });
        } else {
            generate.run();
        }
    }

    /**
     * 是否还有可用课时：可用课包（未过期、同学科、未用完）或汇总课时余额
     */
    private boolean hasAvailableHours(Student student, Lesson lesson) {
        int total = student.getTotalLessons() == null ? 0 : student.getTotalLessons();
        int used = student.getUsedLessons() == null ? 0 : student.getUsedLessons();
        if (total - used > 0) {
            return true;
        }
        List<HourPackage> packages = packageMapper.selectList(new LambdaQueryWrapper<HourPackage>()
                .eq(HourPackage::getOrgId, UserContext.orgId())
                .eq(HourPackage::getStudentId, student.getId())
                .eq(HourPackage::getStatus, "ACTIVE"));
        for (HourPackage pkg : packages) {
            int pkgTotal = pkg.getTotalHours() == null ? 0 : pkg.getTotalHours();
            int pkgUsed = pkg.getUsedHours() == null ? 0 : pkg.getUsedHours();
            if (pkgUsed >= pkgTotal) {
                continue;
            }
            if (pkg.getExpireDate() != null && pkg.getExpireDate().isBefore(LocalDate.now())) {
                continue;
            }
            if (lesson.getCourseId() != null && pkg.getCourseId() != null
                    && !Objects.equals(pkg.getCourseId(), lesson.getCourseId())) {
                continue;
            }
            return true;
        }
        return false;
    }

    /**
     * 优先扣「同学科课程 + 未过期 + 先到期」的课包；没有课包时只扣学员汇总课时
     */
    private HourPackage deductPackage(Student student, Lesson lesson) {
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
            if (lesson.getCourseId() != null && pkg.getCourseId() != null
                    && !Objects.equals(pkg.getCourseId(), lesson.getCourseId())) {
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

    private Map<String, Object> view(Lesson lesson) {
        EduClass clazz = lesson.getClassId() == null ? null : classMapper.selectById(lesson.getClassId());
        // 1对1 课次没有班级：显示学员名，并带上 isOneOnOne 供课表与列表打标
        boolean oneOnOne = lesson.getClassId() == null && lesson.getStudentId() != null;
        Student oneOnOneStudent = oneOnOne ? studentMapper.selectById(lesson.getStudentId()) : null;
        SysUser teacher = lesson.getTeacherId() == null ? null : userMapper.selectById(lesson.getTeacherId());
        List<Attendance> records = attendanceMapper.selectList(new LambdaQueryWrapper<Attendance>()
                .eq(Attendance::getLessonId, lesson.getId()));
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", lesson.getId());
        view.put("classId", lesson.getClassId());
        view.put("className", oneOnOne
                ? "1对1 · " + (oneOnOneStudent == null ? "学员" : oneOnOneStudent.getName())
                : (clazz == null ? "" : clazz.getName()));
        view.put("isOneOnOne", oneOnOne);
        view.put("studentId", lesson.getStudentId());
        view.put("studentName", oneOnOneStudent == null ? "" : oneOnOneStudent.getName());
        view.put("courseId", lesson.getCourseId());
        view.put("courseName", lesson.getCourseName());
        view.put("unitName", lesson.getUnitName());
        view.put("lessonDate", lesson.getLessonDate());
        view.put("startTime", lesson.getStartTime());
        view.put("endTime", lesson.getEndTime());
        view.put("status", lesson.getStatus());
        view.put("teacherName", teacher == null ? "" : teacher.getName());
        Classroom room = lesson.getRoomId() == null ? null : classroomMapper.selectById(lesson.getRoomId());
        view.put("roomId", lesson.getRoomId());
        view.put("roomName", room == null ? "" : room.getName());
        view.put("present", records.stream().filter(a -> "PRESENT".equals(a.getStatus())).count());
        view.put("late", records.stream().filter(a -> "LATE".equals(a.getStatus())).count());
        view.put("absent", records.stream().filter(a -> "ABSENT".equals(a.getStatus())).count());
        view.put("leave", records.stream().filter(a -> "LEAVE".equals(a.getStatus())).count());
        view.put("studentCount", oneOnOne ? 1 : (clazz == null ? 0 : clazz.getStudentCount()));
        return view;
    }

    private Lesson requireLesson(Long id) {
        Lesson lesson = lessonMapper.selectById(id);
        if (lesson == null || !Objects.equals(lesson.getOrgId(), UserContext.orgId())) {
            throw new BizException("课程不存在");
        }
        // 1对1 课次没有班级：按带课老师判定可见范围，点名与结课照常可用
        if (lesson.getClassId() == null) {
            if (scopeService.isTeacher()) {
                if (!Objects.equals(lesson.getTeacherId(), UserContext.userId())) {
                    throw new BizException(403, "该课程不是你带的 1对1 课次");
                }
                Student student = lesson.getStudentId() == null ? null
                        : studentMapper.selectById(lesson.getStudentId());
                if (!scopeService.canAccessStudent(student)) {
                    throw new BizException(403, "该学员不在你负责的班级");
                }
            }
            return lesson;
        }
        List<Long> visible = scopeService.visibleClassIds();
        if (visible != null && !visible.contains(lesson.getClassId())) {
            throw new BizException(403, "该课程不在你负责的班级");
        }
        return lesson;
    }
}
