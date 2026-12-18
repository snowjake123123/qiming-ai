package com.qiming.ai.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.Course;
import com.qiming.ai.entity.EduClass;
import com.qiming.ai.entity.Lesson;
import com.qiming.ai.entity.Student;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.CourseMapper;
import com.qiming.ai.mapper.EduClassMapper;
import com.qiming.ai.mapper.LessonMapper;
import com.qiming.ai.mapper.StudentMapper;
import com.qiming.ai.mapper.SysUserMapper;
import com.qiming.ai.service.CampusService;
import com.qiming.ai.service.LessonCourseService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class ClassController {

    private final EduClassMapper classMapper;
    private final CourseMapper courseMapper;
    private final SysUserMapper userMapper;
    private final StudentMapper studentMapper;
    private final LessonMapper lessonMapper;
    private final ScopeService scopeService;
    private final CampusService campusService;
    private final LessonCourseService lessonCourseService;

    @GetMapping("/classes")
    public Result<List<Map<String, Object>>> list() {
        LambdaQueryWrapper<EduClass> query = new LambdaQueryWrapper<EduClass>()
                .eq(EduClass::getOrgId, UserContext.orgId());
        Long campus = scopeService.campusFilter();
        if (campus != null) {
            query.eq(EduClass::getCampusId, campus);
        }
        List<Long> visible = scopeService.visibleClassIds();
        if (visible != null) {
            if (visible.isEmpty()) {
                return Result.ok(List.of());
            }
            query.in(EduClass::getId, visible);
        }
        List<EduClass> classes = classMapper.selectList(query.orderByAsc(EduClass::getId));
        Map<Long, SysUser> teachers = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getOrgId, UserContext.orgId())).stream()
                .collect(Collectors.toMap(SysUser::getId, Function.identity()));
        // 班级人数只统计在读学员：退班 / 休学学员不再占名额
        Map<Long, Long> studentCounts = studentMapper.selectList(new LambdaQueryWrapper<Student>()
                        .eq(Student::getOrgId, UserContext.orgId())
                        .eq(Student::getStatus, "ACTIVE")
                        .isNotNull(Student::getClassId))
                .stream().collect(Collectors.groupingBy(Student::getClassId, Collectors.counting()));
        Map<Long, Lesson> nextLessons = new LinkedHashMap<>();
        List<Lesson> upcoming = lessonMapper.selectList(new LambdaQueryWrapper<Lesson>()
                .eq(Lesson::getOrgId, UserContext.orgId())
                .ge(Lesson::getLessonDate, LocalDate.now())
                .orderByAsc(Lesson::getLessonDate).orderByAsc(Lesson::getStartTime));
        for (Lesson lesson : upcoming) {
            nextLessons.putIfAbsent(lesson.getClassId(), lesson);
        }
        return Result.ok(classes.stream().map(c -> {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("id", c.getId());
            view.put("name", c.getName());
            view.put("courseId", c.getCourseId());
            view.put("courseName", c.getCourseName());
            view.put("unitName", c.getUnitName());
            view.put("scheduleText", c.getScheduleText());
            view.put("roomId", c.getRoomId());
            view.put("studentCount", studentCounts.getOrDefault(c.getId(), 0L));
            int capacity = c.getCapacity() == null || c.getCapacity() <= 0 ? 12 : c.getCapacity();
            long count = studentCounts.getOrDefault(c.getId(), 0L);
            view.put("capacity", capacity);
            view.put("fillRate", Math.min(100, Math.round(count * 100.0 / capacity)));
            view.put("teacherId", c.getTeacherId());
            SysUser teacher = teachers.get(c.getTeacherId());
            view.put("teacherName", teacher == null ? "" : teacher.getName());
            Lesson next = nextLessons.get(c.getId());
            view.put("nextLessonDate", next == null ? null : next.getLessonDate());
            view.put("nextLessonTime", next == null ? null : next.getStartTime());
            view.put("nextLessonStatus", next == null ? null : next.getStatus());
            return view;
        }).toList());
    }

    /**
     * 本企业成员，供班级选择班主任 / 排课选择老师
     */
    @GetMapping("/members")
    public Result<List<Map<String, Object>>> members() {
        // 校区名称一并返回：前端选归属顾问时要能区分同名成员
        Map<Long, String> campusNames = campusService.list(UserContext.orgId()).stream()
                .collect(Collectors.toMap(campus -> campus.getId(),
                        campus -> campus.getName() == null ? "" : campus.getName(), (a, b) -> a));
        return Result.ok(userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getOrgId, UserContext.orgId())
                        .ne(SysUser::getRole, "PARENT")
                        .orderByAsc(SysUser::getId))
                .stream().map(u -> {
                    Map<String, Object> view = new LinkedHashMap<>();
                    view.put("id", u.getId());
                    view.put("name", u.getName());
                    view.put("role", u.getRole());
                    view.put("title", u.getTitle());
                    view.put("status", u.getStatus());
                    view.put("campusId", u.getCampusId());
                    view.put("campusName", u.getCampusId() == null ? "" : campusNames.getOrDefault(u.getCampusId(), ""));
                    return view;
                }).toList());
    }

    public record SaveRequest(String name, Long teacherId, Long courseId, String courseName,
                              String unitName, String scheduleText, Long roomId, Integer capacity) {
    }

    @PostMapping("/classes")
    public Result<Map<String, Object>> create(@RequestBody SaveRequest request) {
        if (request.name() == null || request.name().isBlank()) {
            throw new BizException("请填写班级名称");
        }
        requireManager();
        EduClass clazz = new EduClass();
        clazz.setOrgId(UserContext.orgId());
        clazz.setCampusId(campusService.currentCampusId());
        clazz.setName(request.name().trim());
        clazz.setTeacherId(checkTeacher(request.teacherId()));
        applyCourse(clazz, request.courseId(), request.courseName());
        clazz.setUnitName(request.unitName());
        clazz.setScheduleText(request.scheduleText());
        clazz.setRoomId(request.roomId());
        clazz.setCapacity(request.capacity() == null || request.capacity() <= 0 ? 12 : request.capacity());
        clazz.setStudentCount(0);
        classMapper.insert(clazz);
        return Result.ok(Map.of("id", clazz.getId()));
    }

    @PutMapping("/classes/{id}")
    public Result<Map<String, Object>> update(@PathVariable Long id, @RequestBody SaveRequest request) {
        requireManager();
        EduClass clazz = classMapper.selectById(id);
        if (clazz == null || !Objects.equals(clazz.getOrgId(), UserContext.orgId())) {
            throw new BizException("班级不存在");
        }
        String originCourseName = clazz.getCourseName();
        Long originCourseId = clazz.getCourseId();
        if (request.name() != null && !request.name().isBlank()) clazz.setName(request.name().trim());
        if (request.teacherId() != null) clazz.setTeacherId(checkTeacher(request.teacherId()));
        if (request.courseId() != null) {
            applyCourse(clazz, request.courseId(), request.courseName());
        } else if (request.courseName() != null) {
            clazz.setCourseName(request.courseName());
        }
        if (request.unitName() != null) clazz.setUnitName(request.unitName());
        if (request.scheduleText() != null) clazz.setScheduleText(request.scheduleText());
        if (request.roomId() != null) clazz.setRoomId(request.roomId());
        if (request.capacity() != null && request.capacity() > 0) clazz.setCapacity(request.capacity());
        classMapper.updateById(clazz);
        // 班级换课程 / 换教材后，该班未上课次的课程名快照同步刷新，历史已上课次保留原值
        if (!Objects.equals(originCourseId, clazz.getCourseId())
                || !Objects.equals(originCourseName, clazz.getCourseName())) {
            lessonCourseService.syncUnscheduled(clazz.getId());
        }
        return Result.ok(Map.of("id", clazz.getId()));
    }

    private void applyCourse(EduClass clazz, Long courseId, String fallbackName) {
        if (courseId != null) {
            Course course = courseMapper.selectById(courseId);
            if (course == null || !Objects.equals(course.getOrgId(), UserContext.orgId())) {
                throw new BizException("课程不存在，请先在课程管理里维护");
            }
            clazz.setCourseId(course.getId());
            clazz.setCourseName(course.getName());
            return;
        }
        clazz.setCourseName(fallbackName);
    }

    private Long checkTeacher(Long teacherId) {
        if (teacherId == null) {
            return null;
        }
        SysUser teacher = userMapper.selectById(teacherId);
        if (teacher == null || !Objects.equals(teacher.getOrgId(), UserContext.orgId())) {
            throw new BizException("老师不存在");
        }
        return teacherId;
    }

    private void requireManager() {
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin()) {
            throw new BizException(403, "仅校长或平台管理员可维护班级");
        }
    }

    @DeleteMapping("/classes/{id}")
    public Result<Map<String, Object>> delete(@PathVariable Long id) {
        requireManager();
        EduClass clazz = classMapper.selectById(id);
        if (clazz == null || !Objects.equals(clazz.getOrgId(), UserContext.orgId())) {
            throw new BizException("班级不存在");
        }
        // 班级里还有学员（含休学 / 流失但没转移的）就不能删，否则会留下指向不存在班级的孤儿学员
        long count = studentMapper.selectCount(new LambdaQueryWrapper<Student>()
                .eq(Student::getClassId, id)
                .eq(Student::getOrgId, UserContext.orgId()));
        if (count > 0) {
            throw new BizException(400, "该班级还有 " + count + " 名学员，请先转移学员");
        }
        // 已有历史课次的班级不能物理删除：课次、点名、课消、课时流水都靠班级 id 回查，
        // 直接删会留下孤儿数据和「原班级已不存在」这类失效待办
        long lessons = lessonMapper.selectCount(new LambdaQueryWrapper<Lesson>()
                .eq(Lesson::getOrgId, UserContext.orgId())
                .eq(Lesson::getClassId, id));
        if (lessons > 0) {
            throw new BizException(400, "该班级已有 " + lessons + " 节课次历史，不能直接删除。"
                    + "请保留班级用于历史查询，或新建班级承接后续课程。");
        }
        classMapper.deleteById(id);
        return Result.ok(Map.of("deleted", true));
    }

    @GetMapping("/health")
    public Result<String> health() {
        return Result.ok("up");
    }

    /**
     * 运行版本标识：排查「前端已发版、后端没热更新」时先看这里
     */
    @GetMapping("/version")
    public Result<Map<String, Object>> version() {
        Map<String, Object> view = new LinkedHashMap<>();
        String manifest = getClass().getPackage() == null
                ? null : getClass().getPackage().getImplementationVersion();
        view.put("version", manifest == null || manifest.isBlank() ? "1.0.0" : manifest);
        view.put("startedAt", STARTED_AT);
        view.put("java", System.getProperty("java.version"));
        return Result.ok(view);
    }

    /**
     * 受控 5xx 样本：仅平台管理员可调用，用来验证「未捕获异常 → 500 + 脱敏错误编号」这条链路，
     * 避免只能等真实故障才能确认 5xx 映射是否生效
     */
    @GetMapping("/diagnostics/error")
    public Result<String> diagnosticsError() {
        if (!scopeService.isPlatformAdmin() && !scopeService.isBoss()) {
            throw new BizException(403, "仅校长或平台管理员可用于 5xx 映射巡检");
        }
        throw new IllegalStateException("controlled 5xx sample for error mapping");
    }

    private static final java.time.LocalDateTime STARTED_AT = java.time.LocalDateTime.now();
}
