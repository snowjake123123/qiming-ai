package com.qiming.ai.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.Course;
import com.qiming.ai.entity.HourPackage;
import com.qiming.ai.entity.LessonHourLog;
import com.qiming.ai.entity.Student;
import com.qiming.ai.mapper.CourseMapper;
import com.qiming.ai.mapper.HourPackageMapper;
import com.qiming.ai.mapper.LessonHourLogMapper;
import com.qiming.ai.mapper.StudentMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 多课包：一个学员可以同时持有多个课包（按课程 / 有效期分别扣减）
 */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class HourPackageController {

    private final HourPackageMapper packageMapper;
    private final StudentMapper studentMapper;
    private final CourseMapper courseMapper;
    private final LessonHourLogMapper hourLogMapper;
    private final ScopeService scopeService;
    private final com.qiming.ai.service.EnrollmentService enrollmentService;

    @GetMapping("/hour-packages")
    public Result<List<Map<String, Object>>> list(@RequestParam(required = false) Long studentId) {
        LambdaQueryWrapper<HourPackage> query = new LambdaQueryWrapper<HourPackage>()
                .eq(HourPackage::getOrgId, UserContext.orgId())
                .orderByAsc(HourPackage::getExpireDate)
                .orderByAsc(HourPackage::getId);
        if (studentId != null) {
            query.eq(HourPackage::getStudentId, studentId);
        }
        List<Long> visible = scopeService.visibleStudentIds();
        if (visible != null) {
            if (visible.isEmpty()) {
                return Result.ok(List.of());
            }
            query.in(HourPackage::getStudentId, visible);
        }
        Map<Long, Student> students = studentMapper.selectList(new LambdaQueryWrapper<Student>()
                        .eq(Student::getOrgId, UserContext.orgId())).stream()
                .collect(Collectors.toMap(Student::getId, Function.identity()));
        Map<Long, Course> courses = courseMapper.selectList(new LambdaQueryWrapper<Course>()
                        .eq(Course::getOrgId, UserContext.orgId())).stream()
                .collect(Collectors.toMap(Course::getId, Function.identity()));
        return Result.ok(packageMapper.selectList(query).stream().map(pkg -> {
            Map<String, Object> view = new LinkedHashMap<>();
            int total = pkg.getTotalHours() == null ? 0 : pkg.getTotalHours();
            int used = pkg.getUsedHours() == null ? 0 : pkg.getUsedHours();
            Student student = students.get(pkg.getStudentId());
            Course course = pkg.getCourseId() == null ? null : courses.get(pkg.getCourseId());
            view.put("id", pkg.getId());
            view.put("studentId", pkg.getStudentId());
            view.put("studentName", student == null ? "学员" : student.getName());
            view.put("courseId", pkg.getCourseId());
            view.put("courseName", course == null ? "" : course.getName());
            view.put("name", pkg.getName());
            view.put("totalHours", total);
            view.put("usedHours", used);
            view.put("remaining", Math.max(0, total - used));
            view.put("expireDate", pkg.getExpireDate());
            view.put("status", pkg.getStatus());
            view.put("statusLabel", statusLabel(pkg));
            view.put("remark", pkg.getRemark());
            view.put("createdAt", pkg.getCreatedAt());
            return view;
        }).toList());
    }

    public record CreateRequest(Long studentId, Long courseId, String name, Integer totalHours,
                                String expireDate, String remark) {
    }

    @Transactional
    @PostMapping("/hour-packages")
    public Result<Map<String, Object>> create(@RequestBody CreateRequest request) {
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin()) {
            throw new BizException(403, "仅校长或平台管理员可新建课包");
        }
        if (request.studentId() == null) {
            throw new BizException("请选择学员");
        }
        int hours = request.totalHours() == null ? 0 : request.totalHours();
        if (hours <= 0) {
            throw new BizException("课包课时需大于 0");
        }
        Student student = studentMapper.selectById(request.studentId());
        if (student == null || !Objects.equals(student.getOrgId(), UserContext.orgId())) {
            throw new BizException("学员不存在");
        }
        Course course = null;
        if (request.courseId() != null) {
            course = courseMapper.selectById(request.courseId());
            if (course == null || !Objects.equals(course.getOrgId(), UserContext.orgId())) {
                throw new BizException("课程不存在");
            }
        }
        HourPackage pkg = new HourPackage();
        pkg.setOrgId(UserContext.orgId());
        pkg.setStudentId(student.getId());
        pkg.setCourseId(course == null ? null : course.getId());
        pkg.setName(request.name() == null || request.name().isBlank()
                ? (course == null ? "综合课包" : course.getName() + " 课包") : request.name().trim());
        pkg.setTotalHours(hours);
        pkg.setUsedHours(0);
        pkg.setExpireDate(parseDate(request.expireDate()));
        pkg.setStatus("ACTIVE");
        pkg.setRemark(request.remark());
        pkg.setCreatedAt(LocalDateTime.now());
        packageMapper.insert(pkg);

        student.setTotalLessons((student.getTotalLessons() == null ? 0 : student.getTotalLessons()) + hours);
        studentMapper.updateById(student);

        LessonHourLog log = new LessonHourLog();
        log.setOrgId(UserContext.orgId());
        log.setStudentId(student.getId());
        log.setPackageId(pkg.getId());
        log.setType("GRANT");
        log.setHours(hours);
        log.setBalanceAfter(Math.max(0, (student.getTotalLessons() == null ? 0 : student.getTotalLessons())
                - (student.getUsedLessons() == null ? 0 : student.getUsedLessons())));
        log.setRemark("新建课包：" + pkg.getName() + " " + hours + " 课时");
        log.setOperatorId(UserContext.userId());
        log.setCreatedAt(LocalDateTime.now());
        hourLogMapper.insert(log);
        // 新课包先抵扣历史欠课时，剩余可用 = 新课时 - 欠课时
        enrollmentService.offsetOwedLessons(student, hours, pkg);
        return Result.ok(Map.of("id", pkg.getId()));
    }

    @Transactional
    @PutMapping("/hour-packages/{id}/expire")
    public Result<Map<String, Object>> expire(@PathVariable Long id) {
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin()) {
            throw new BizException(403, "仅校长或平台管理员可操作课包");
        }
        HourPackage pkg = packageMapper.selectById(id);
        if (pkg == null || !Objects.equals(pkg.getOrgId(), UserContext.orgId())) {
            throw new BizException("课包不存在");
        }
        pkg.setStatus("EXPIRED");
        packageMapper.updateById(pkg);
        return Result.ok(Map.of("id", pkg.getId(), "status", pkg.getStatus()));
    }

    private String statusLabel(HourPackage pkg) {
        String status = pkg.getStatus() == null ? "ACTIVE" : pkg.getStatus();
        if ("EXHAUSTED".equals(status)) {
            return "已用完";
        }
        if ("EXPIRED".equals(status)) {
            return "已过期";
        }
        if (pkg.getExpireDate() != null && pkg.getExpireDate().isBefore(LocalDate.now())) {
            return "已过期";
        }
        return "进行中";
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
