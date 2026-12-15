package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qiming.ai.ai.AiService;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.SubjectProfile;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.Course;
import com.qiming.ai.entity.EduAssessmentTask;
import com.qiming.ai.entity.EduClass;
import com.qiming.ai.entity.EduOrder;
import com.qiming.ai.entity.GrowthMetric;
import com.qiming.ai.entity.Lead;
import com.qiming.ai.entity.Lesson;
import com.qiming.ai.entity.Material;
import com.qiming.ai.entity.Quiz;
import com.qiming.ai.entity.Renewal;
import com.qiming.ai.entity.Student;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.CourseMapper;
import com.qiming.ai.mapper.EduAssessmentTaskMapper;
import com.qiming.ai.mapper.EduClassMapper;
import com.qiming.ai.mapper.EduOrderMapper;
import com.qiming.ai.mapper.GrowthMetricMapper;
import com.qiming.ai.mapper.LeadMapper;
import com.qiming.ai.mapper.LessonMapper;
import com.qiming.ai.mapper.MaterialMapper;
import com.qiming.ai.mapper.QuizMapper;
import com.qiming.ai.mapper.RenewalMapper;
import com.qiming.ai.mapper.StudentMapper;
import com.qiming.ai.mapper.SysUserMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 课后动态测评：结课自动出题、家长完成后回写、结果用于学情与续费支撑
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AssessmentService {

    private final EduAssessmentTaskMapper taskMapper;
    private final LessonMapper lessonMapper;
    private final EduClassMapper classMapper;
    private final StudentMapper studentMapper;
    private final CourseMapper courseMapper;
    private final MaterialMapper materialMapper;
    private final QuizMapper quizMapper;
    private final GrowthMetricMapper growthMetricMapper;
    private final RenewalMapper renewalMapper;
    private final LeadMapper leadMapper;
    private final EduOrderMapper orderMapper;
    private final SysUserMapper userMapper;
    private final AiService aiService;
    private final NotificationService notificationService;
    private final TodoService todoService;
    private final FeatureService featureService;
    private final ScopeService scopeService;
    private final ObjectMapper objectMapper;

    // ---------------- 结课自动下发 ----------------

    /** 单课次测评生成结果：created 为下发任务数，warning 非空表示这次没能生成 */
    public record GenerationResult(int created, String warning) {
    }

    /**
     * 结课后按班级生成一份课后测评，并给每个在读学员下发任务。
     * 保留原签名给已有调用方使用，失败原因走 {@link #generateForLesson(Lesson)} 获取。
     */
    public int createForLesson(Lesson lesson) {
        return generateForLesson(lesson).created();
    }

    /**
     * 生成课次测评：同一课次已有任务直接跳过（幂等）；生成不了时不再静默返回 0，
     * 而是写 error 日志并生成「测评生成失败」待办，把原因回传给调用方提示教务。
     */
    public GenerationResult generateForLesson(Lesson lesson) {
        if (lesson == null || lesson.getOrgId() == null) {
            return new GenerationResult(0, null);
        }
        Long orgId = lesson.getOrgId();
        EduClass clazz = lesson.getClassId() == null ? null : classMapper.selectById(lesson.getClassId());
        String className = clazz == null ? ("#" + lesson.getClassId()) : clazz.getName();
        try {
            if (!featureService.flags(orgId).getOrDefault("post_assessment", true)) {
                log.info("课后测评未生成：机构 {} 未开通课后测评，课次 {}", orgId, lesson.getId());
                return new GenerationResult(0, null);
            }
            Long exists = taskMapper.selectCount(new LambdaQueryWrapper<EduAssessmentTask>()
                    .eq(EduAssessmentTask::getOrgId, orgId)
                    .eq(EduAssessmentTask::getLessonId, lesson.getId()));
            if (exists != null && exists > 0) {
                return new GenerationResult(0, null);
            }
            Long courseId = lesson.getCourseId() != null ? lesson.getCourseId()
                    : (clazz == null ? null : clazz.getCourseId());
            if (courseId == null) {
                return fail(lesson, className, "班级没有绑定课程");
            }
            Course course = courseMapper.selectById(courseId);
            if (course == null) {
                return fail(lesson, className, "课程不存在（课程编号 " + courseId + "）");
            }
            List<Student> students = studentMapper.selectList(new LambdaQueryWrapper<Student>()
                    .eq(Student::getOrgId, orgId)
                    .eq(Student::getClassId, lesson.getClassId())
                    .eq(Student::getStatus, "ACTIVE"));
            if (students.isEmpty()) {
                return fail(lesson, className, "班级没有在读学员");
            }
            Material material = latestMaterial(orgId, courseId);
            LocalDate due = (lesson.getLessonDate() == null ? LocalDate.now() : lesson.getLessonDate()).plusDays(2);
            // 补跑历史课次时「课次日 + 2 天」已经过去，直接写过去日期会让任务立刻过期，
            // 家长端「待完成」看不到，这里顺延到两天后
            if (due.isBefore(LocalDate.now())) {
                due = LocalDate.now().plusDays(2);
            }
            int created = createTasks(orgId, lesson.getClassId(), lesson.getId(), course, material, students,
                    "DICTATION", lesson.getUnitName(), "LESSON", due,
                    lesson.getTeacherId() == null ? UserContext.userId() : lesson.getTeacherId());
            return new GenerationResult(created, null);
        } catch (Exception e) {
            log.error("课次 {} 班级 {} 课后测评生成失败", lesson.getId(), lesson.getClassId(), e);
            return fail(lesson, className, e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        }
    }

    /**
     * 生成失败：记录日志 + 生成一条「测评生成失败」待办（按课次判重），并把文案回传给前端
     */
    private GenerationResult fail(Lesson lesson, String className, String reason) {
        String title = "测评生成失败：班级" + className + " 课次" + lesson.getId();
        String content = "课次 " + lesson.getLessonDate()
                + (lesson.getStartTime() == null ? "" : " " + lesson.getStartTime())
                + (lesson.getUnitName() == null ? "" : " " + lesson.getUnitName())
                + " 结课后未能生成课后测评：" + reason + "。请检查班级课程 / 在读学员后重新结束课程触发一次。";
        try {
            todoService.createIfAbsent(lesson.getOrgId(), lesson.getCampusId(), "ASSESSMENT_FAILED",
                    title, content, "LESSON", lesson.getId(), lesson.getTeacherId(),
                    LocalDateTime.now().plusDays(1));
        } catch (Exception e) {
            log.warn("测评失败待办生成失败：课次 {} {}", lesson.getId(), e.getMessage());
        }
        return new GenerationResult(0, title + "（" + reason + "）");
    }

    /**
     * 补跑：给已结束但没有测评任务的课次补生成一次，重复执行不会重复出题
     */
    public Map<String, Object> backfillFinishedLessons(Integer limit) {
        Long orgId = UserContext.orgId();
        featureService.require(orgId, "post_assessment");
        int size = limit == null || limit <= 0 ? 50 : Math.min(limit, 200);
        List<Lesson> lessons = lessonMapper.selectList(new LambdaQueryWrapper<Lesson>()
                .eq(Lesson::getOrgId, orgId)
                .eq(Lesson::getStatus, "FINISHED")
                // 1对1 课次没有班级与课程归属，不参与班级课后测评，避免生成失败待办
                .isNotNull(Lesson::getClassId)
                .orderByDesc(Lesson::getLessonDate)
                .orderByDesc(Lesson::getId)
                .last("limit " + size));
        List<Long> visible = scopeService.visibleClassIds();
        int generated = 0;
        int tasks = 0;
        int skipped = 0;
        int failed = 0;
        List<String> warnings = new ArrayList<>();
        List<Map<String, Object>> items = new ArrayList<>();
        for (Lesson lesson : lessons) {
            if (visible != null && !visible.contains(lesson.getClassId())) {
                continue;
            }
            Long exists = taskMapper.selectCount(new LambdaQueryWrapper<EduAssessmentTask>()
                    .eq(EduAssessmentTask::getOrgId, orgId)
                    .eq(EduAssessmentTask::getLessonId, lesson.getId()));
            if (exists != null && exists > 0) {
                skipped++;
                continue;
            }
            GenerationResult result = generateForLesson(lesson);
            if (result.created() > 0) {
                generated++;
                tasks += result.created();
            } else if (result.warning() != null) {
                failed++;
                warnings.add(result.warning());
            } else {
                skipped++;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("lessonId", lesson.getId());
            item.put("classId", lesson.getClassId());
            item.put("className", className(lesson.getClassId()));
            item.put("lessonDate", lesson.getLessonDate());
            item.put("unitName", lesson.getUnitName());
            item.put("created", result.created());
            item.put("warning", result.warning());
            items.add(item);
        }
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("lessonTotal", lessons.size());
        summary.put("generatedLessons", generated);
        summary.put("generatedTasks", tasks);
        summary.put("skipped", skipped);
        summary.put("failed", failed);
        summary.put("warnings", warnings);
        summary.put("items", items);
        log.info("课后测评补跑：候选 {} 课次，生成 {} 课次 / {} 条任务，跳过 {}，失败 {}",
                lessons.size(), generated, tasks, skipped, failed);
        return summary;
    }

    /**
     * 兜底扫描：已结束但还没有测评任务的课次（定时任务用，不依赖登录态）。
     * 只捞最近 lookbackHours 小时内结束的课次，按课次倒序返回最多 limit 节；
     * 判重口径与 {@link #generateForLesson(Lesson)} 一致：课次已经有测评任务就视为已下发。
     */
    public List<Lesson> finishedLessonsMissingAssessment(int lookbackHours, int limit) {
        int hours = lookbackHours <= 0 ? 24 : lookbackHours;
        int size = limit <= 0 ? 20 : Math.min(limit, 100);
        // 课次上只有上课日期没有具体时刻，「最近 N 小时」按自然日回退覆盖
        LocalDate since = LocalDate.now().minusDays(Math.max(1, (hours + 23) / 24));
        List<Lesson> lessons = lessonMapper.selectList(new LambdaQueryWrapper<Lesson>()
                .eq(Lesson::getStatus, "FINISHED")
                // 1对1 课次不走班级课后测评
                .isNotNull(Lesson::getClassId)
                .ge(Lesson::getLessonDate, since)
                .orderByDesc(Lesson::getLessonDate)
                .orderByDesc(Lesson::getId)
                .last("limit 500"));
        if (lessons.isEmpty()) {
            return List.of();
        }
        List<Long> lessonIds = lessons.stream().map(Lesson::getId).toList();
        Set<Long> generated = taskMapper.selectList(new LambdaQueryWrapper<EduAssessmentTask>()
                        .select(EduAssessmentTask::getLessonId)
                        .in(EduAssessmentTask::getLessonId, lessonIds))
                .stream().map(EduAssessmentTask::getLessonId).filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Map<Long, Boolean> featureCache = new LinkedHashMap<>();
        List<Lesson> missing = new ArrayList<>();
        for (Lesson lesson : lessons) {
            if (missing.size() >= size) {
                break;
            }
            if (lesson.getOrgId() == null || generated.contains(lesson.getId())) {
                continue;
            }
            // 没开通课后测评的机构不再参与扫描，避免每 10 分钟刷一条「未生成」日志
            boolean enabled = featureCache.computeIfAbsent(lesson.getOrgId(),
                    orgId -> featureService.flags(orgId).getOrDefault("post_assessment", true));
            if (enabled) {
                missing.add(lesson);
            }
        }
        return missing;
    }

    public record ManualRequest(Long classId, List<Long> studentIds, String type, String title) {
    }

    public Map<String, Object> generateManual(ManualRequest request) {
        if (request == null || request.classId() == null) {
            throw new BizException("请选择班级");
        }
        Long orgId = UserContext.orgId();
        featureService.require(orgId, "post_assessment");
        EduClass clazz = classMapper.selectById(request.classId());
        if (clazz == null || !Objects.equals(clazz.getOrgId(), orgId)) {
            throw new BizException("班级不存在");
        }
        List<Student> students = studentMapper.selectList(new LambdaQueryWrapper<Student>()
                .eq(Student::getOrgId, orgId)
                .eq(Student::getClassId, clazz.getId())
                .eq(Student::getStatus, "ACTIVE"));
        if (request.studentIds() != null && !request.studentIds().isEmpty()) {
            students = students.stream().filter(s -> request.studentIds().contains(s.getId())).toList();
        }
        if (students.isEmpty()) {
            throw new BizException("该班级没有可布置测评的在读学员");
        }
        Course course = clazz.getCourseId() == null ? null : courseMapper.selectById(clazz.getCourseId());
        if (course == null) {
            throw new BizException("班级还没有绑定课程，请先在班级设置课程");
        }
        Material material = latestMaterial(orgId, course.getId());
        int created = createTasks(orgId, clazz.getId(), null, course, material, students,
                request.type() == null || request.type().isBlank() ? "DICTATION" : request.type(),
                request.title(), "MANUAL", LocalDate.now().plusDays(2), UserContext.userId());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("created", created);
        result.put("className", clazz.getName());
        return result;
    }

    private int createTasks(Long orgId, Long classId, Long lessonId, Course course, Material material,
                            List<Student> students, String type, String title, String source,
                            LocalDate dueDate, Long createdBy) {
        // 截止日期兜底：补跑历史课次或模板带出过去日期时，任务不能一生成就显示「已逾期」
        if (dueDate == null || dueDate.isBefore(LocalDate.now().plusDays(1))) {
            dueDate = LocalDate.now().plusDays(2);
        }
        Map<String, Object> generated = aiService.generateQuiz(course, material, type, title);
        Quiz quiz = new Quiz();
        quiz.setOrgId(orgId);
        quiz.setCourseId(course.getId());
        quiz.setMaterialId(material == null ? null : material.getId());
        quiz.setUnitName(generated.get("unitName") == null ? null : String.valueOf(generated.get("unitName")));
        quiz.setType(generated.get("type") == null ? "DICTATION" : String.valueOf(generated.get("type")));
        quiz.setTitle(generated.get("title") == null ? course.getName() + " 课后测评"
                : String.valueOf(generated.get("title")));
        quiz.setQuestionsJson(writeJson(generated.get("questions")));
        quiz.setStatus("PUBLISHED");
        quiz.setPublishedAt(LocalDateTime.now());
        quiz.setCreatedBy(createdBy);
        quiz.setCreatedAt(LocalDateTime.now());
        quizMapper.insert(quiz);

        for (Student student : students) {
            EduAssessmentTask task = new EduAssessmentTask();
            task.setOrgId(orgId);
            task.setStudentId(student.getId());
            task.setClassId(classId);
            task.setLessonId(lessonId);
            task.setQuizId(quiz.getId());
            task.setTitle(quiz.getTitle());
            task.setType(quiz.getType());
            task.setSource(source);
            task.setStatus("PENDING");
            task.setDueDate(dueDate);
            task.setCreatedBy(createdBy);
            task.setCreatedAt(LocalDateTime.now());
            taskMapper.insert(task);

            notificationService.notifyStudent(orgId, student.getId(), "ASSESSMENT",
                    "课后测评已生成：" + quiz.getTitle(),
                    "孩子本节课的课后测评已生成，共 " + questionCount(quiz) + " 道题，请在 "
                            + dueDate + " 前陪同孩子完成，完成后老师会看到结果并给出建议。",
                    "ASSESSMENT", quiz.getId());
        }
        return students.size();
    }

    /**
     * 家长提交测验后回写测评任务结果
     */
    public void markDone(Long orgId, Long studentId, Long quizId, Integer score, Long checkinId) {
        if (orgId == null || studentId == null || quizId == null) {
            return;
        }
        List<EduAssessmentTask> tasks = taskMapper.selectList(new LambdaQueryWrapper<EduAssessmentTask>()
                .eq(EduAssessmentTask::getOrgId, orgId)
                .eq(EduAssessmentTask::getStudentId, studentId)
                .eq(EduAssessmentTask::getQuizId, quizId)
                .in(EduAssessmentTask::getStatus, "PENDING", "EXPIRED"));
        for (EduAssessmentTask task : tasks) {
            task.setStatus("DONE");
            task.setScore(score);
            task.setCheckinId(checkinId);
            task.setDoneAt(LocalDateTime.now());
            taskMapper.updateById(task);
        }
    }

    // ---------------- 教师端看板 ----------------

    /**
     * 过期未完成的测评流转为 EXPIRED，避免一直挂在待完成里；
     * 家长补交时 markDone 仍可把它改成 DONE。
     */
    public int expireOverdue(Long orgId) {
        if (orgId == null) {
            return 0;
        }
        try {
            return taskMapper.update(null, new LambdaUpdateWrapper<EduAssessmentTask>()
                    .eq(EduAssessmentTask::getOrgId, orgId)
                    .eq(EduAssessmentTask::getStatus, "PENDING")
                    .isNotNull(EduAssessmentTask::getDueDate)
                    .lt(EduAssessmentTask::getDueDate, LocalDate.now())
                    .set(EduAssessmentTask::getStatus, "EXPIRED"));
        } catch (Exception e) {
            log.warn("expire overdue assessment failed: {}", e.getMessage());
            return 0;
        }
    }

    public List<Map<String, Object>> list(String status, Long classId, Long studentId) {
        Long orgId = UserContext.orgId();
        expireOverdue(orgId);
        LambdaQueryWrapper<EduAssessmentTask> query = new LambdaQueryWrapper<EduAssessmentTask>()
                .eq(EduAssessmentTask::getOrgId, orgId)
                .orderByDesc(EduAssessmentTask::getId);
        if (classId != null) {
            query.eq(EduAssessmentTask::getClassId, classId);
        }
        if (studentId != null) {
            query.eq(EduAssessmentTask::getStudentId, studentId);
        }
        if (status != null && !status.isBlank() && !"ALL".equalsIgnoreCase(status)) {
            query.eq(EduAssessmentTask::getStatus, status.toUpperCase());
        }
        List<Long> visible = scopeService.visibleStudentIds();
        if (visible != null) {
            if (visible.isEmpty()) {
                return List.of();
            }
            query.in(EduAssessmentTask::getStudentId, visible);
        }
        List<EduAssessmentTask> tasks = taskMapper.selectList(query.last("limit 300"));
        Map<Long, Student> students = studentMapper.selectList(new LambdaQueryWrapper<Student>()
                        .eq(Student::getOrgId, orgId)).stream()
                .collect(Collectors.toMap(Student::getId, Function.identity(), (a, b) -> a));
        Map<Long, EduClass> classes = classMapper.selectList(new LambdaQueryWrapper<EduClass>()
                        .eq(EduClass::getOrgId, orgId)).stream()
                .collect(Collectors.toMap(EduClass::getId, Function.identity(), (a, b) -> a));
        Map<Long, Quiz> quizzes = quizMap(tasks);
        return tasks.stream().map(task -> taskView(task, students, classes, quizzes)).toList();
    }

    public Map<String, Object> stats() {
        Long orgId = UserContext.orgId();
        expireOverdue(orgId);
        // 数据权限与列表口径一致：老师只看自己带的学员，校长 / 平台管理员不限
        List<Long> visibleStudents = scopeService.visibleStudentIds();
        boolean emptyScope = visibleStudents != null && visibleStudents.isEmpty();
        List<EduAssessmentTask> tasks = emptyScope ? List.of()
                : taskMapper.selectList(scopeQuery(orgId, visibleStudents)
                        .orderByDesc(EduAssessmentTask::getId)
                        .last("limit 500"));
        // 完成率口径：已完成 / 已下发；下发数走全量计数，不受明细 500 条上限影响
        long issued = emptyScope ? 0 : countTasks(scopeQuery(orgId, visibleStudents), null);
        long doneTasks = issued == 0 ? 0 : countTasks(scopeQuery(orgId, visibleStudents), "DONE");
        LocalDate today = LocalDate.now();
        int pending = 0;
        int overdue = 0;
        int expired = 0;
        int atRisk = 0;
        int scoreSum = 0;
        int scoreCount = 0;
        Map<Long, int[]> byClass = new LinkedHashMap<>();
        for (EduAssessmentTask task : tasks) {
            boolean isPending = "PENDING".equals(task.getStatus());
            boolean isExpired = "EXPIRED".equals(task.getStatus());
            if (isPending) {
                pending++;
            } else if (isExpired) {
                expired++;
                atRisk++;
            } else if ("DONE".equals(task.getStatus())) {
                if (task.getScore() != null) {
                    scoreSum += task.getScore();
                    scoreCount++;
                    if (task.getScore() < 60) {
                        atRisk++;
                    }
                }
            }
            if ((isPending || isExpired) && task.getDueDate() != null && task.getDueDate().isBefore(today)) {
                overdue++;
                if (isPending) {
                    atRisk++;
                }
            }
            int[] bucket = byClass.computeIfAbsent(task.getClassId(), key -> new int[3]);
            if (isPending) {
                bucket[0]++;
            } else if (isExpired) {
                bucket[2]++;
            } else {
                bucket[1]++;
            }
        }
        List<Map<String, Object>> classStats = byClass.entrySet().stream().map(entry -> {
            Map<String, Object> item = new LinkedHashMap<>();
            EduClass eduClass = entry.getKey() == null ? null : classMapper.selectById(entry.getKey());
            item.put("classId", entry.getKey());
            item.put("className", eduClass == null ? "未分班" : eduClass.getName());
            item.put("pending", entry.getValue()[0]);
            item.put("done", entry.getValue()[1]);
            item.put("expired", entry.getValue()[2]);
            int classIssued = entry.getValue()[0] + entry.getValue()[1] + entry.getValue()[2];
            item.put("issued", classIssued);
            item.put("completionRate", classIssued == 0 ? 0
                    : Math.round(entry.getValue()[1] * 100f / classIssued));
            return item;
        }).toList();

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", (int) issued);
        result.put("issued", (int) issued);
        result.put("done", (int) doneTasks);
        result.put("pending", pending);
        result.put("overdue", overdue);
        result.put("expired", expired);
        result.put("atRisk", atRisk);
        result.put("averageScore", scoreCount == 0 ? 0 : Math.round(scoreSum * 1f / scoreCount));
        result.put("completionRate", issued == 0 ? 0 : Math.round(doneTasks * 100f / issued));
        result.put("byClass", classStats);
        return result;
    }

    /**
     * 测评统计的公共查询条件：企业 + 数据权限（visibleStudentIds 为 null 表示不限）
     */
    private LambdaQueryWrapper<EduAssessmentTask> scopeQuery(Long orgId, List<Long> visibleStudentIds) {
        LambdaQueryWrapper<EduAssessmentTask> query = new LambdaQueryWrapper<EduAssessmentTask>()
                .eq(EduAssessmentTask::getOrgId, orgId);
        if (visibleStudentIds != null) {
            query.in(EduAssessmentTask::getStudentId, visibleStudentIds);
        }
        return query;
    }

    /**
     * 按条件统计任务数，status 为 null 时不限状态（即已下发总数）
     */
    private long countTasks(LambdaQueryWrapper<EduAssessmentTask> query, String status) {
        if (status != null) {
            query.eq(EduAssessmentTask::getStatus, status);
        }
        Long count = taskMapper.selectCount(query);
        return count == null ? 0 : count;
    }

    /**
     * 提醒家长完成测评：单个任务或全部待完成
     */
    public Map<String, Object> remind(Long id) {
        Long orgId = UserContext.orgId();
        LambdaQueryWrapper<EduAssessmentTask> query = new LambdaQueryWrapper<EduAssessmentTask>()
                .eq(EduAssessmentTask::getOrgId, orgId)
                .eq(EduAssessmentTask::getStatus, "PENDING");
        if (id != null) {
            query.eq(EduAssessmentTask::getId, id);
        }
        List<EduAssessmentTask> tasks = taskMapper.selectList(query.last("limit 200"));
        int sent = 0;
        for (EduAssessmentTask task : tasks) {
            notificationService.notifyStudent(orgId, task.getStudentId(), "ASSESSMENT_REMIND",
                    "课后测评待完成：" + task.getTitle(),
                    "老师提醒：课后测评还没完成，请在 " + (task.getDueDate() == null ? "" : task.getDueDate())
                            + " 前陪同孩子完成，完成后可以看到 AI 点评与老师建议。",
                    "ASSESSMENT", task.getQuizId());
            sent++;
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("sent", sent);
        return result;
    }

    // ---------------- 续费支撑 ----------------

    public Map<String, Object> renewalSupport(Long studentId) {
        if (studentId == null) {
            throw new BizException("请选择学员");
        }
        Student student = studentMapper.selectById(studentId);
        if (student == null || !Objects.equals(student.getOrgId(), UserContext.orgId())) {
            throw new BizException("学员不存在");
        }
        if (!scopeService.canAccessStudent(student)) {
            throw new BizException(403, "只能查看自己负责的学员");
        }
        List<EduAssessmentTask> doneTasks = taskMapper.selectList(new LambdaQueryWrapper<EduAssessmentTask>()
                .eq(EduAssessmentTask::getOrgId, student.getOrgId())
                .eq(EduAssessmentTask::getStudentId, studentId)
                .eq(EduAssessmentTask::getStatus, "DONE")
                .orderByDesc(EduAssessmentTask::getDoneAt)
                .last("limit 8"));
        int sum = 0;
        int count = 0;
        List<Map<String, Object>> trend = new ArrayList<>();
        for (EduAssessmentTask task : doneTasks) {
            if (task.getScore() == null) {
                continue;
            }
            sum += task.getScore();
            count++;
            Map<String, Object> point = new LinkedHashMap<>();
            point.put("title", task.getTitle());
            point.put("score", task.getScore());
            point.put("date", task.getDoneAt() == null ? null : task.getDoneAt().toLocalDate());
            trend.add(point);
        }
        int average = count == 0 ? 0 : Math.round(sum * 1f / count);
        int latest = trend.isEmpty() ? average : (int) trend.get(0).get("score");
        int previous = trend.size() > 1 ? (int) trend.get(1).get("score") : latest;
        int remaining = Math.max(0, nz(student.getTotalLessons()) - nz(student.getUsedLessons()));
        long daysLeft = student.getEnrollEndDate() == null ? 999
                : ChronoUnit.DAYS.between(LocalDate.now(), student.getEnrollEndDate());
        List<Map<String, Object>> weak = weakDimensions(studentId);

        // 与每日续费任务（DailyMaintenanceJob.generateRenewals）同一口径：
        // 课时还没录入（0 节）或报名单还没收款的学员不建 / 不刷续费任务，
        // 否则会按「剩 0 节课时」刷出假风险，把真实的低课时学员淹掉；这里只回说明话术
        Long unpaidEnroll = orderMapper.selectCount(new LambdaQueryWrapper<EduOrder>()
                .eq(EduOrder::getOrgId, student.getOrgId())
                .eq(EduOrder::getStudentId, studentId)
                .eq(EduOrder::getType, "ENROLL")
                .eq(EduOrder::getStatus, "UNPAID"));
        String skipReason = nz(student.getTotalLessons()) <= 0
                ? "学员课时还没录入（当前 0 节），先补录课时才能判断续费风险，本次不生成续费任务"
                : (unpaidEnroll != null && unpaidEnroll > 0
                ? "该学员还有未收款的报名单，课时与金额待确认，本次不生成续费任务"
                : null);
        if (skipReason != null) {
            Map<String, Object> report = new LinkedHashMap<>();
            report.put("studentId", studentId);
            report.put("studentName", student.getName());
            report.put("className", student.getClassId() == null ? "" : className(student.getClassId()));
            report.put("remainingLessons", remaining);
            report.put("daysLeft", Math.max(0, Math.min(daysLeft, 999)));
            report.put("averageScore", average);
            report.put("latestScore", latest);
            report.put("trend", trend);
            report.put("weakDimensions", weak);
            report.put("riskLevel", "LOW");
            report.put("reason", skipReason);
            report.put("suggestion", "先到「收费单」确认这笔报名单收款、并补录学员课时，收款后再回到这里生成续费任务");
            report.put("renewalId", null);
            report.put("ownerId", null);
            return report;
        }

        String risk;
        if (remaining <= 3 || daysLeft <= 7 || average < 60 || latest < previous - 10) {
            risk = "HIGH";
        } else if (remaining <= 8 || daysLeft <= 30 || average < 75) {
            risk = "MID";
        } else {
            risk = "LOW";
        }
        String reason = "剩余 " + remaining + " 节，到期 " + Math.max(0, daysLeft) + " 天；课后测评平均 "
                + average + " 分" + (weak.isEmpty() ? "" : "，薄弱项：" + weak.get(0).get("dimension"));
        String suggestion = "HIGH".equals(risk)
                ? "测评显示需要加强 " + (weak.isEmpty() ? "基础巩固" : weak.get(0).get("dimension"))
                        + "，建议本周联系家长，用「阶段提升 + 续费方案」沟通，先约定一次 10 分钟复盘"
                : "MID".equals(risk)
                ? "保持每周一次测评反馈，提前和家长沟通下一阶段目标，锁定续报意向"
                : "学习状态稳定，按月同步测评结果，续费前两周再发起沟通";

        Renewal renewal = renewalMapper.selectOne(new LambdaQueryWrapper<Renewal>()
                .eq(Renewal::getOrgId, student.getOrgId())
                .eq(Renewal::getStudentId, studentId)
                .ne(Renewal::getStatus, "DONE")
                .orderByDesc(Renewal::getId)
                .last("limit 1"));
        if (renewal == null) {
            renewal = new Renewal();
            renewal.setOrgId(student.getOrgId());
            renewal.setStudentId(studentId);
            renewal.setStatus("TODO");
            renewal.setDoneLessons(0);
            renewal.setCreatedAt(LocalDateTime.now());
        }
        renewal.setRiskLevel(risk);
        renewal.setRemainingLessons(remaining);
        renewal.setDaysLeft((int) Math.max(0, Math.min(daysLeft, 999)));
        renewal.setReason(reason);
        renewal.setSuggestion(suggestion);
        renewal.setDueDate(LocalDate.now().plusDays("HIGH".equals(risk) ? 1 : 3));
        if (renewal.getId() == null) {
            renewalMapper.insert(renewal);
        } else {
            renewalMapper.updateById(renewal);
        }

        Long assignee = student.getOwnerId();
        if (assignee == null) {
            Lead lead = leadMapper.selectOne(new LambdaQueryWrapper<Lead>()
                    .eq(Lead::getOrgId, student.getOrgId())
                    .eq(Lead::getStudentId, studentId)
                    .isNotNull(Lead::getOwnerId)
                    .orderByDesc(Lead::getId)
                    .last("limit 1"));
            assignee = lead == null ? null : lead.getOwnerId();
        }
        if (assignee == null) {
            SysUser boss = userMapper.selectOne(new LambdaQueryWrapper<SysUser>()
                    .eq(SysUser::getOrgId, student.getOrgId())
                    .eq(SysUser::getRole, "BOSS")
                    .eq(SysUser::getStatus, "ACTIVE")
                    .orderByAsc(SysUser::getId)
                    .last("limit 1"));
            assignee = boss == null ? null : boss.getId();
        }
        todoService.createIfAbsent(student.getOrgId(), student.getCampusId(), "RENEWAL_SUPPORT",
                "续费支撑：" + student.getName(),
                "测评平均 " + average + " 分" + (weak.isEmpty() ? "" : "，薄弱项：" + weak.get(0).get("dimension"))
                        + "。" + suggestion,
                "STUDENT", studentId, assignee, LocalDateTime.now().plusDays(1));

        Map<String, Object> report = new LinkedHashMap<>();
        report.put("studentId", studentId);
        report.put("studentName", student.getName());
        report.put("className", student.getClassId() == null ? "" : className(student.getClassId()));
        report.put("remainingLessons", remaining);
        report.put("daysLeft", Math.max(0, Math.min(daysLeft, 999)));
        report.put("averageScore", average);
        report.put("latestScore", latest);
        report.put("trend", trend);
        report.put("weakDimensions", weak);
        report.put("riskLevel", risk);
        report.put("reason", reason);
        report.put("suggestion", suggestion);
        report.put("renewalId", renewal.getId());
        report.put("ownerId", assignee);
        return report;
    }

    private List<Map<String, Object>> weakDimensions(Long studentId) {
        List<GrowthMetric> metrics = growthMetricMapper.selectList(new LambdaQueryWrapper<GrowthMetric>()
                .eq(GrowthMetric::getStudentId, studentId)
                .orderByDesc(GrowthMetric::getRecordedAt)
                .orderByDesc(GrowthMetric::getId));
        Map<String, GrowthMetric> latest = new LinkedHashMap<>();
        for (GrowthMetric metric : metrics) {
            latest.putIfAbsent(metric.getDimension(), metric);
        }
        return latest.values().stream()
                .sorted(Comparator.comparingInt(metric -> metric.getScore() == null ? 0 : metric.getScore()))
                .limit(2)
                .map(metric -> {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("dimension", metric.getDimension());
                    item.put("score", metric.getScore());
                    return item;
                }).toList();
    }

    // ---------------- 家长端 ----------------

    public List<Map<String, Object>> parentAssessments() {
        Student student = boundStudent();
        expireOverdue(UserContext.orgId());
        List<EduAssessmentTask> tasks = taskMapper.selectList(new LambdaQueryWrapper<EduAssessmentTask>()
                .eq(EduAssessmentTask::getOrgId, UserContext.orgId())
                .eq(EduAssessmentTask::getStudentId, student.getId())
                .orderByDesc(EduAssessmentTask::getId)
                .last("limit 30"));
        Map<Long, Student> students = Map.of(student.getId(), student);
        Map<Long, EduClass> classes = student.getClassId() == null ? Map.of()
                : classMapper.selectList(new LambdaQueryWrapper<EduClass>()
                        .eq(EduClass::getId, student.getClassId())).stream()
                .collect(Collectors.toMap(EduClass::getId, Function.identity()));
        Map<Long, Quiz> quizzes = quizMap(tasks);
        return tasks.stream().map(task -> taskView(task, students, classes, quizzes)).toList();
    }

    public Map<String, Object> parentReport() {
        Student student = boundStudent();
        Map<String, Object> report = new LinkedHashMap<>();
        List<EduAssessmentTask> done = taskMapper.selectList(new LambdaQueryWrapper<EduAssessmentTask>()
                .eq(EduAssessmentTask::getOrgId, UserContext.orgId())
                .eq(EduAssessmentTask::getStudentId, student.getId())
                .eq(EduAssessmentTask::getStatus, "DONE")
                .orderByDesc(EduAssessmentTask::getDoneAt)
                .last("limit 6"));
        int sum = 0;
        int count = 0;
        List<Map<String, Object>> trend = new ArrayList<>();
        for (EduAssessmentTask task : done) {
            if (task.getScore() == null) {
                continue;
            }
            sum += task.getScore();
            count++;
            Map<String, Object> point = new LinkedHashMap<>();
            point.put("date", task.getDoneAt() == null ? null : task.getDoneAt().toLocalDate());
            point.put("score", task.getScore());
            trend.add(point);
        }
        int remaining = Math.max(0, nz(student.getTotalLessons()) - nz(student.getUsedLessons()));
        long daysLeft = student.getEnrollEndDate() == null ? 999
                : ChronoUnit.DAYS.between(LocalDate.now(), student.getEnrollEndDate());
        List<Map<String, Object>> weak = weakDimensions(student.getId());
        int average = count == 0 ? 0 : Math.round(sum * 1f / count);
        report.put("studentName", student.getName());
        report.put("remainingLessons", remaining);
        report.put("daysLeft", Math.max(0, Math.min(daysLeft, 999)));
        report.put("averageScore", average);
        report.put("trend", trend);
        report.put("weakDimensions", weak);
        report.put("summary", count == 0
                ? "还没有完成课后测评，完成一次后就能看到孩子的阶段学习趋势。"
                : "最近 " + count + " 次课后测评平均 " + average + " 分"
                + (weak.isEmpty() ? "，整体状态稳定。" : "，建议重点陪孩子练一练「" + weak.get(0).get("dimension") + "」。"));
        report.put("renewalHint", remaining <= 3 || daysLeft <= 7
                ? "剩余课时 " + remaining + " 节、到期 " + Math.max(0, daysLeft)
                + " 天，建议尽快和老师确认下一阶段安排，避免影响后续上课。"
                : "剩余课时 " + remaining + " 节、到期 " + Math.max(0, daysLeft)
                + " 天，可以提前和老师沟通下一阶段学习目标。");
        return report;
    }

    private Student boundStudent() {
        SysUser user = userMapper.selectById(UserContext.userId());
        if (user == null || user.getStudentId() == null) {
            throw new BizException(403, "家长账号未绑定学员，请联系校区");
        }
        Student student = studentMapper.selectById(user.getStudentId());
        if (student == null || !Objects.equals(student.getOrgId(), UserContext.orgId())) {
            throw new BizException("孩子档案不存在");
        }
        return student;
    }

    // ---------------- 工具 ----------------

    private Map<String, Object> taskView(EduAssessmentTask task, Map<Long, Student> students,
                                         Map<Long, EduClass> classes, Map<Long, Quiz> quizzes) {
        Student student = students.get(task.getStudentId());
        EduClass clazz = task.getClassId() == null ? null : classes.get(task.getClassId());
        Quiz quiz = task.getQuizId() == null ? null : quizzes.get(task.getQuizId());
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", task.getId());
        view.put("studentId", task.getStudentId());
        view.put("studentName", student == null ? "" : student.getName());
        view.put("classId", task.getClassId());
        view.put("className", clazz == null ? "" : clazz.getName());
        view.put("lessonId", task.getLessonId());
        view.put("quizId", task.getQuizId());
        view.put("title", task.getTitle());
        view.put("type", task.getType());
        view.put("typeLabel", SubjectProfile.quizTypeLabel(task.getType()));
        view.put("source", task.getSource());
        view.put("status", task.getStatus());
        view.put("dueDate", task.getDueDate());
        view.put("score", task.getScore());
        view.put("doneAt", task.getDoneAt());
        view.put("questionCount", quiz == null ? 0 : questionCount(quiz));
        boolean overdue = ("PENDING".equals(task.getStatus()) || "EXPIRED".equals(task.getStatus()))
                && task.getDueDate() != null && task.getDueDate().isBefore(LocalDate.now());
        view.put("overdue", overdue);
        return view;
    }

    private Map<Long, Quiz> quizMap(List<EduAssessmentTask> tasks) {
        List<Long> ids = tasks.stream().map(EduAssessmentTask::getQuizId)
                .filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        return quizMapper.selectList(new LambdaQueryWrapper<Quiz>().in(Quiz::getId, ids)).stream()
                .collect(Collectors.toMap(Quiz::getId, quiz -> quiz, (a, b) -> a));
    }

    private int questionCount(Quiz quiz) {
        if (quiz == null || quiz.getQuestionsJson() == null || quiz.getQuestionsJson().isBlank()) {
            return 0;
        }
        try {
            List<?> list = objectMapper.readValue(quiz.getQuestionsJson(), List.class);
            return list.size();
        } catch (Exception e) {
            return 0;
        }
    }

    private Material latestMaterial(Long orgId, Long courseId) {
        return materialMapper.selectOne(new LambdaQueryWrapper<Material>()
                .eq(Material::getOrgId, orgId)
                .eq(Material::getCourseId, courseId)
                .eq(Material::getStatus, "READY")
                .orderByDesc(Material::getId)
                .last("limit 1"));
    }

    private String className(Long classId) {
        EduClass clazz = classMapper.selectById(classId);
        return clazz == null ? "" : clazz.getName();
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            return "[]";
        }
    }

    private int nz(Integer value) {
        return value == null ? 0 : value;
    }
}
