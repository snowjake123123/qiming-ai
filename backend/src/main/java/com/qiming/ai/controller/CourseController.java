package com.qiming.ai.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.Course;
import com.qiming.ai.entity.EduClass;
import com.qiming.ai.mapper.CourseMapper;
import com.qiming.ai.mapper.EduClassMapper;
import com.qiming.ai.service.LessonCourseService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * 校区课程库：校长维护，老师可读，用于班级绑定与 AI 备课
 */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class CourseController {

    private final CourseMapper courseMapper;
    private final EduClassMapper classMapper;
    private final ScopeService scopeService;
    private final LessonCourseService lessonCourseService;

    @GetMapping("/courses")
    public Result<List<Map<String, Object>>> list(@RequestParam(required = false) String keyword,
                                                 @RequestParam(required = false) String status) {
        if (scopeService.isParent()) {
            throw new BizException(403, "家长账号不可访问课程库");
        }
        LambdaQueryWrapper<Course> query = new LambdaQueryWrapper<Course>()
                .eq(Course::getOrgId, UserContext.orgId())
                .orderByAsc(Course::getId);
        if (keyword != null && !keyword.isBlank()) {
            query.like(Course::getName, keyword.trim());
        }
        // 下拉场景传 status=ACTIVE，只给启用课程；课程管理页不传，保留停用课程以便重新启用
        String wanted = status == null ? "" : status.trim().toUpperCase();
        if (!wanted.isEmpty() && !"ALL".equals(wanted)) {
            query.eq(Course::getStatus, wanted);
        }
        List<Course> courses = courseMapper.selectList(query);
        if (courses.isEmpty() && (keyword == null || keyword.isBlank())) {
            long total = courseMapper.selectCount(new LambdaQueryWrapper<Course>()
                    .eq(Course::getOrgId, UserContext.orgId()));
            if (total == 0) {
                seedDefaults();
                courses = courseMapper.selectList(new LambdaQueryWrapper<Course>()
                        .eq(Course::getOrgId, UserContext.orgId()).orderByAsc(Course::getId));
            }
        }
        Map<Long, Long> usage = classMapper.selectList(new LambdaQueryWrapper<EduClass>()
                        .eq(EduClass::getOrgId, UserContext.orgId()).isNotNull(EduClass::getCourseId)).stream()
                .collect(Collectors.groupingBy(EduClass::getCourseId, Collectors.counting()));
        return Result.ok(courses.stream().map(c -> view(c, usage.getOrDefault(c.getId(), 0L))).toList());
    }

    public record SaveRequest(String name, String category, String subject, String level, String ageRange,
                              Integer totalLessons, java.math.BigDecimal unitPrice,
                              String description, String status) {
    }

    @PostMapping("/courses")
    public Result<Map<String, Object>> create(@RequestBody SaveRequest request) {
        requireManager();
        String name = trim(request.name());
        if (name.isEmpty()) {
            throw new BizException("请填写课程名称");
        }
        ensureNameFree(name, null);
        Course course = new Course();
        course.setOrgId(UserContext.orgId());
        course.setName(name);
        apply(course, request);
        course.setStatus("ACTIVE");
        course.setCreatedAt(LocalDateTime.now());
        course.setUpdatedAt(LocalDateTime.now());
        courseMapper.insert(course);
        return Result.ok(view(course, 0));
    }

    @PutMapping("/courses/{id}")
    public Result<Map<String, Object>> update(@PathVariable Long id, @RequestBody SaveRequest request) {
        requireManager();
        Course course = requireCourse(id);
        String name = trim(request.name());
        boolean renamed = false;
        if (!name.isEmpty() && !name.equals(course.getName())) {
            ensureNameFree(name, id);
            course.setName(name);
            renamed = true;
        }
        apply(course, request);
        course.setUpdatedAt(LocalDateTime.now());
        courseMapper.updateById(course);
        // 课程改名后，引用它的班级与未上课次一起刷新课程名，避免课表仍显示旧课程名
        if (renamed) {
            lessonCourseService.syncCourseRename(course.getId(), course.getName());
        }
        return Result.ok(view(course, classCount(id)));
    }

    @DeleteMapping("/courses/{id}")
    public Result<Map<String, Object>> delete(@PathVariable Long id) {
        requireManager();
        Course course = requireCourse(id);
        long count = classCount(id);
        if (count > 0) {
            throw new BizException("该课程已被 " + count + " 个班级使用，请先调整班级课程");
        }
        courseMapper.deleteById(id);
        return Result.ok(Map.of("deleted", id));
    }

    private void apply(Course course, SaveRequest request) {
        course.setCategory(trim(request.category()));
        course.setSubject(normalizeSubject(request.subject()));
        course.setLevel(trim(request.level()));
        course.setAgeRange(trim(request.ageRange()));
        course.setTotalLessons(request.totalLessons() == null ? 0 : Math.max(0, request.totalLessons()));
        if (request.unitPrice() != null) {
            // 课时单价用于开单自动带出应收，负数直接按 0 处理
            course.setUnitPrice(request.unitPrice().max(java.math.BigDecimal.ZERO));
        }
        course.setDescription(trim(request.description()));
        if (request.status() != null && !request.status().isBlank()) {
            course.setStatus(request.status());
        }
    }

    private Map<String, Object> view(Course c, long classCount) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", c.getId());
        view.put("name", c.getName());
        view.put("category", c.getCategory());
        view.put("subject", c.getSubject());
        view.put("level", c.getLevel());
        view.put("ageRange", c.getAgeRange());
        view.put("totalLessons", c.getTotalLessons());
        view.put("unitPrice", c.getUnitPrice());
        view.put("description", c.getDescription());
        view.put("status", c.getStatus());
        view.put("classCount", classCount);
        view.put("createdAt", c.getCreatedAt());
        return view;
    }

    private long classCount(Long courseId) {
        return classMapper.selectCount(new LambdaQueryWrapper<EduClass>()
                .eq(EduClass::getOrgId, UserContext.orgId())
                .eq(EduClass::getCourseId, courseId));
    }

    private Course requireCourse(Long id) {
        Course course = courseMapper.selectById(id);
        if (course == null || !Objects.equals(course.getOrgId(), UserContext.orgId())) {
            throw new BizException("课程不存在");
        }
        return course;
    }

    private void ensureNameFree(String name, Long excludeId) {
        Course exists = courseMapper.selectOne(new LambdaQueryWrapper<Course>()
                .eq(Course::getOrgId, UserContext.orgId())
                .eq(Course::getName, name)
                .last("limit 1"));
        if (exists != null && !Objects.equals(exists.getId(), excludeId)) {
            throw new BizException("已存在同名课程：" + name);
        }
    }

    private void requireManager() {
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin()) {
            throw new BizException(403, "仅校长或平台管理员可维护课程");
        }
    }

    private String trim(String value) {
        return value == null ? "" : value.trim();
    }

    /**
     * 空学科表示跟随机构品类；非法值也按跟随处理
     */
    private String normalizeSubject(String subject) {
        if (subject == null || subject.isBlank()) {
            return null;
        }
        String value = subject.trim().toUpperCase();
        return com.qiming.ai.common.SubjectProfile.exists(value) ? value : null;
    }

    /**
     * 新校区首次进入课程库时给一套可直接用的课程，避免空库
     */
    private void seedDefaults() {
        createDefault("幼儿英语启蒙", "幼儿启蒙", "L1", "3-6 岁", 48,
                "儿歌、绘本与 TPR 为主，建立兴趣和基础听说");
        createDefault("自然拼读", "拼读", "L2", "5-8 岁", 40,
                "26 个字母音与常见字母组合，做到见词能读");
        createDefault("少儿口语进阶", "口语", "L3", "7-10 岁", 48,
                "情景对话与主题表达，提升开口自信与流利度");
        createDefault("语法与写作", "语法写作", "L4", "9-12 岁", 40,
                "核心语法与段落写作，衔接校内课程");
    }

    private void createDefault(String name, String category, String level, String ageRange,
                               int totalLessons, String description) {
        Course course = new Course();
        course.setOrgId(UserContext.orgId());
        course.setName(name);
        course.setCategory(category);
        course.setSubject("ENGLISH");
        course.setLevel(level);
        course.setAgeRange(ageRange);
        course.setTotalLessons(totalLessons);
        course.setDescription(description);
        course.setStatus("ACTIVE");
        course.setCreatedAt(LocalDateTime.now());
        course.setUpdatedAt(LocalDateTime.now());
        courseMapper.insert(course);
    }
}
