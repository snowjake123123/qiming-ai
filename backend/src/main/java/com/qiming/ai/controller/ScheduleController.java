package com.qiming.ai.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.Classroom;
import com.qiming.ai.entity.EduClass;
import com.qiming.ai.entity.Lesson;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.ClassroomMapper;
import com.qiming.ai.mapper.EduClassMapper;
import com.qiming.ai.mapper.LessonMapper;
import com.qiming.ai.mapper.SysUserMapper;
import com.qiming.ai.service.CampusService;
import com.qiming.ai.service.LessonConflictService;
import com.qiming.ai.service.LessonCourseService;
import com.qiming.ai.service.LessonReminderService;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 智能排课看板：周视图数据、按星期批量生成课次、拖拽调课。
 * 路径统一走 /api/schedule，避免和现有 /api/lessons 的增删改冲突。
 */
@RestController
@RequestMapping("/api/schedule")
@RequiredArgsConstructor
public class ScheduleController {

    private final LessonMapper lessonMapper;
    private final EduClassMapper classMapper;
    private final ClassroomMapper classroomMapper;
    private final SysUserMapper userMapper;
    private final ScopeService scopeService;
    private final CampusService campusService;
    private final LessonConflictService conflictService;
    private final LessonCourseService lessonCourseService;
    private final LessonReminderService reminderService;

    /**
     * 周视图数据：按天分组返回课次，老师只看自己带的班级，校长按校区
     */
    @GetMapping("/board")
    public Result<Map<String, Object>> board(@RequestParam(required = false) String start,
                                             @RequestParam(required = false) String end,
                                             @RequestParam(required = false) Long classId) {
        LocalDate from = parseDate(start, LocalDate.now().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)));
        LocalDate to = parseDate(end, from.plusDays(6));
        if (to.isBefore(from)) {
            LocalDate swap = from;
            from = to;
            to = swap;
        }
        if (ChronoUnit.DAYS.between(from, to) > 41) {
            to = from.plusDays(41);
        }

        LambdaQueryWrapper<Lesson> query = new LambdaQueryWrapper<Lesson>()
                .eq(Lesson::getOrgId, UserContext.orgId())
                // 智能排课看板按班级网格展示，1对1 课次走「1对1 排课」页面
                .isNotNull(Lesson::getClassId)
                .between(Lesson::getLessonDate, from, to);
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
                return Result.ok(boardResult(from, to, List.of()));
            }
            query.in(Lesson::getClassId, visible);
        }
        List<Lesson> lessons = lessonMapper.selectList(query
                .orderByAsc(Lesson::getLessonDate).orderByAsc(Lesson::getStartTime));
        return Result.ok(boardResult(from, to, lessons));
    }

    public record AutoPlanRequest(Long classId, Long courseId, Long teacherId, Long roomId,
                                  List<Integer> weekdays, String startTime, String endTime,
                                  LocalDate startDate, Integer weeks) {
    }

    /**
     * 智能排课：按选中的星期，从起始日期起连排 N 周；已排过、老师冲突、教室冲突的课次跳过并记录原因
     */
    @Transactional
    @PostMapping("/auto-plan")
    public Result<Map<String, Object>> autoPlan(@RequestBody AutoPlanRequest request) {
        requireScheduleWrite();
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
        if (request.startDate() == null) {
            throw new BizException("请选择起始日期");
        }
        List<Integer> weekdays = request.weekdays() == null ? List.of()
                : request.weekdays().stream().filter(d -> d != null && d >= 1 && d <= 7).distinct().toList();
        if (weekdays.isEmpty()) {
            throw new BizException("请选择上课的星期");
        }
        int weeks = request.weeks() == null ? 1 : Math.min(Math.max(1, request.weeks()), 26);

        // 课程名只认班级当前课程：客户端传的 courseId / courseName 不参与课程名快照
        LessonCourseService.CourseSnapshot course = lessonCourseService.of(clazz);
        Long teacherId = request.teacherId() != null ? request.teacherId() : clazz.getTeacherId();
        Long roomId = request.roomId() != null ? request.roomId() : clazz.getRoomId();
        String startTime = conflictService.normalizeTime(request.startTime(), "18:00");
        String endTime = conflictService.normalizeTime(request.endTime(), "19:00");
        if (startTime.compareTo(endTime) >= 0) {
            throw new BizException("结束时间需要晚于开始时间");
        }

        Long campusId = clazz.getCampusId() != null ? clazz.getCampusId() : campusService.currentCampusId();
        LocalDate start = request.startDate();
        LocalDate end = start.plusWeeks(weeks).minusDays(1);
        int created = 0;
        List<Map<String, Object>> conflicts = new ArrayList<>();
        for (LocalDate day = start; !day.isAfter(end); day = day.plusDays(1)) {
            if (!weekdays.contains(day.getDayOfWeek().getValue())) {
                continue;
            }
            long exists = lessonMapper.selectCount(new LambdaQueryWrapper<Lesson>()
                    .eq(Lesson::getOrgId, UserContext.orgId())
                    .eq(Lesson::getClassId, clazz.getId())
                    .eq(Lesson::getLessonDate, day)
                    .eq(Lesson::getStartTime, startTime));
            if (exists > 0) {
                conflicts.add(conflict(day, startTime, "该班级这个时间段已经有课"));
                continue;
            }
            try {
                conflictService.checkClassConflict(clazz.getId(), day, startTime, endTime, null);
                conflictService.checkTeacherConflict(teacherId, day, startTime, endTime, null);
                conflictService.checkRoomConflict(roomId, day, startTime, endTime, null);
            } catch (BizException conflict) {
                conflicts.add(conflict(day, startTime, conflict.getMessage()));
                continue;
            }
            Lesson lesson = new Lesson();
            lesson.setOrgId(UserContext.orgId());
            lesson.setCampusId(campusId);
            lesson.setClassId(clazz.getId());
            lesson.setCourseId(course.courseId());
            lesson.setCourseName(course.courseName());
            lesson.setUnitName(clazz.getUnitName());
            lesson.setLessonDate(day);
            lesson.setStartTime(startTime);
            lesson.setEndTime(endTime);
            lesson.setTeacherId(teacherId);
            lesson.setRoomId(roomId);
            lesson.setStatus("PLANNED");
            lessonMapper.insert(lesson);
            reminderService.syncLesson(lesson, false);
            created++;
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("created", created);
        result.put("skipped", conflicts.size());
        result.put("conflicts", conflicts);
        return Result.ok(result);
    }

    public record MoveRequest(LocalDate lessonDate, String startTime, String endTime, Long teacherId, Long roomId) {
    }

    /**
     * 拖拽调课：改日期 / 时间，可选换老师、换教室；已结课的课次不允许调
     */
    @PutMapping("/lessons/{id}/move")
    public Result<Map<String, Object>> move(@PathVariable Long id, @RequestBody MoveRequest request) {
        requireScheduleWrite();
        Lesson lesson = requireLesson(id);
        if ("FINISHED".equals(lesson.getStatus())) {
            throw new BizException("已结课不能调课");
        }
        LocalDate originDate = lesson.getLessonDate();
        String originStart = lesson.getStartTime();
        String originEnd = lesson.getEndTime();
        if (request.lessonDate() != null) {
            lesson.setLessonDate(request.lessonDate());
        }
        if (notBlank(request.startTime())) {
            lesson.setStartTime(conflictService.normalizeTime(request.startTime(), lesson.getStartTime()));
        }
        if (notBlank(request.endTime())) {
            lesson.setEndTime(conflictService.normalizeTime(request.endTime(), lesson.getEndTime()));
        }
        if (request.teacherId() != null) {
            lesson.setTeacherId(request.teacherId());
        }
        if (request.roomId() != null) {
            lesson.setRoomId(request.roomId());
        }
        // 拖拽只改时间，但写库前同样按班级当前课程归一课程名，避免把历史快照继续传下去
        LessonCourseService.CourseSnapshot course = lessonCourseService.ofClass(lesson.getClassId());
        if (!course.courseName().isEmpty()) {
            lesson.setCourseId(course.courseId());
            lesson.setCourseName(course.courseName());
        }
        if (lesson.getLessonDate() == null || lesson.getStartTime() == null || lesson.getEndTime() == null) {
            throw new BizException("请填写调课后的日期与时间");
        }
        if (lesson.getStartTime().compareTo(lesson.getEndTime()) >= 0) {
            throw new BizException("结束时间需要晚于开始时间");
        }
        // 只有改了上课时段才校验班级时段冲突，避免历史脏数据里的课次无法改教室、老师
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
        lessonMapper.updateById(lesson);
        // 拖拽调课后立刻回写该课次已有提醒的时间文案，家长端不会再看到旧时间
        reminderService.syncLesson(lesson, false);
        return Result.ok(view(lesson));
    }

    private Map<String, Object> boardResult(LocalDate from, LocalDate to, List<Lesson> lessons) {
        Map<Long, EduClass> classes = new HashMap<>();
        Map<Long, SysUser> teachers = new HashMap<>();
        Map<Long, Classroom> rooms = new HashMap<>();
        List<Long> classIds = lessons.stream().map(Lesson::getClassId).filter(Objects::nonNull).distinct().toList();
        List<Long> teacherIds = lessons.stream().map(Lesson::getTeacherId).filter(Objects::nonNull).distinct().toList();
        List<Long> roomIds = lessons.stream().map(Lesson::getRoomId).filter(Objects::nonNull).distinct().toList();
        if (!classIds.isEmpty()) {
            classMapper.selectBatchIds(classIds).forEach(item -> classes.put(item.getId(), item));
        }
        if (!teacherIds.isEmpty()) {
            userMapper.selectBatchIds(teacherIds).forEach(item -> teachers.put(item.getId(), item));
        }
        if (!roomIds.isEmpty()) {
            classroomMapper.selectBatchIds(roomIds).forEach(item -> rooms.put(item.getId(), item));
        }

        Map<LocalDate, List<Map<String, Object>>> byDate = new HashMap<>();
        for (Lesson lesson : lessons) {
            byDate.computeIfAbsent(lesson.getLessonDate(), key -> new ArrayList<>())
                    .add(view(lesson, classes, teachers, rooms));
        }

        List<Map<String, Object>> days = new ArrayList<>();
        for (LocalDate day = from; !day.isAfter(to); day = day.plusDays(1)) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("date", day);
            item.put("weekday", day.getDayOfWeek().getValue());
            item.put("lessons", byDate.getOrDefault(day, List.of()));
            days.add(item);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("start", from);
        result.put("end", to);
        result.put("days", days);
        return result;
    }

    private Map<String, Object> view(Lesson lesson) {
        return view(lesson, Map.of(), Map.of(), Map.of());
    }

    private Map<String, Object> view(Lesson lesson, Map<Long, EduClass> classes,
                                     Map<Long, SysUser> teachers, Map<Long, Classroom> rooms) {
        EduClass clazz = lesson.getClassId() == null ? null : classes.get(lesson.getClassId());
        if (clazz == null && lesson.getClassId() != null) {
            clazz = classMapper.selectById(lesson.getClassId());
        }
        SysUser teacher = lesson.getTeacherId() == null ? null : teachers.get(lesson.getTeacherId());
        if (teacher == null && lesson.getTeacherId() != null) {
            teacher = userMapper.selectById(lesson.getTeacherId());
        }
        Classroom room = lesson.getRoomId() == null ? null : rooms.get(lesson.getRoomId());
        if (room == null && lesson.getRoomId() != null) {
            room = classroomMapper.selectById(lesson.getRoomId());
        }
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", lesson.getId());
        view.put("classId", lesson.getClassId());
        view.put("className", clazz == null ? "" : clazz.getName());
        view.put("courseId", lesson.getCourseId());
        view.put("courseName", notBlank(lesson.getCourseName()) ? lesson.getCourseName()
                : (clazz == null ? "" : clazz.getCourseName()));
        view.put("teacherId", lesson.getTeacherId());
        view.put("teacherName", teacher == null ? "" : teacher.getName());
        view.put("roomId", lesson.getRoomId());
        view.put("roomName", room == null ? "" : room.getName());
        view.put("lessonDate", lesson.getLessonDate());
        view.put("startTime", lesson.getStartTime());
        view.put("endTime", lesson.getEndTime());
        view.put("status", lesson.getStatus());
        view.put("studentCount", clazz == null || clazz.getStudentCount() == null ? 0 : clazz.getStudentCount());
        return view;
    }

    private Map<String, Object> conflict(LocalDate date, String startTime, String reason) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("date", date);
        item.put("startTime", startTime);
        item.put("reason", reason);
        return item;
    }

    private Lesson requireLesson(Long id) {
        Lesson lesson = lessonMapper.selectById(id);
        if (lesson == null || !Objects.equals(lesson.getOrgId(), UserContext.orgId())) {
            throw new BizException("课程不存在");
        }
        List<Long> visible = scopeService.visibleClassIds();
        if (visible != null && !visible.contains(lesson.getClassId())) {
            throw new BizException(403, "该课程不在你负责的班级");
        }
        return lesson;
    }

    private void requireScheduleWrite() {
        if (!scopeService.isBoss() && !scopeService.isTeacher() && !scopeService.isPlatformAdmin()) {
            throw new BizException(403, "仅校长、老师或平台管理员可以排课与调课");
        }
    }

    private boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    private LocalDate parseDate(String value, LocalDate fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            return LocalDate.parse(value.trim());
        } catch (RuntimeException e) {
            throw new BizException("日期格式应为 yyyy-MM-dd");
        }
    }
}
