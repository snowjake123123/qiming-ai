package com.qiming.ai.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.EduClass;
import com.qiming.ai.entity.EduSurvey;
import com.qiming.ai.entity.Lesson;
import com.qiming.ai.entity.Org;
import com.qiming.ai.entity.Student;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.EduClassMapper;
import com.qiming.ai.mapper.EduSurveyMapper;
import com.qiming.ai.mapper.LessonMapper;
import com.qiming.ai.mapper.OrgMapper;
import com.qiming.ai.mapper.StudentMapper;
import com.qiming.ai.mapper.SysUserMapper;
import com.qiming.ai.service.CampusService;
import com.qiming.ai.service.NotificationService;
import com.qiming.ai.service.TodoService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 满意度调查：老师一键生成问卷链接发给家长，家长免登录打星留言，员工端看均分与留言
 */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class SurveyController {

    private final EduSurveyMapper surveyMapper;
    private final StudentMapper studentMapper;
    private final SysUserMapper userMapper;
    private final OrgMapper orgMapper;
    private final EduClassMapper classMapper;
    private final LessonMapper lessonMapper;
    private final ScopeService scopeService;
    private final CampusService campusService;
    private final TodoService todoService;
    private final NotificationService notificationService;

    @GetMapping("/surveys")
    public Result<Map<String, Object>> list(@RequestParam(required = false) String status) {
        if (scopeService.isParent()) {
            throw new BizException(403, "家长请通过老师发的链接填写满意度");
        }
        LambdaQueryWrapper<EduSurvey> query = new LambdaQueryWrapper<EduSurvey>()
                .eq(EduSurvey::getOrgId, UserContext.orgId())
                .eq(status != null && !status.isBlank() && !"ALL".equals(status), EduSurvey::getStatus, status)
                .orderByDesc(EduSurvey::getId)
                .last("limit 200");
        Long campus = scopeService.campusFilter();
        if (campus != null) {
            query.eq(EduSurvey::getCampusId, campus);
        }
        List<EduSurvey> surveys = surveyMapper.selectList(query);
        List<Long> visible = scopeService.visibleStudentIds();
        if (visible != null) {
            surveys = surveys.stream()
                    .filter(s -> s.getStudentId() != null && visible.contains(s.getStudentId()))
                    .toList();
        }
        Map<Long, Student> students = studentMapper.selectList(new LambdaQueryWrapper<Student>()
                        .eq(Student::getOrgId, UserContext.orgId())).stream()
                .collect(Collectors.toMap(Student::getId, Function.identity()));
        Map<Long, String> users = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getOrgId, UserContext.orgId())).stream()
                .collect(Collectors.toMap(SysUser::getId, SysUser::getName));
        List<Map<String, Object>> items = surveys.stream().map(s -> {
            Student student = s.getStudentId() == null ? null : students.get(s.getStudentId());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", s.getId());
            row.put("token", s.getToken());
            row.put("title", s.getTitle());
            row.put("studentId", s.getStudentId());
            row.put("studentName", student == null ? "学员" : student.getName());
            row.put("teacherId", s.getTeacherId());
            // 优先用生成时的姓名快照；历史记录没有快照时按 teacherId 查姓名，
            // 查不到统一显示「未指定」，绝不回退到当前操作人
            row.put("teacherName", teacherNameOf(s, users));
            row.put("score", s.getScore());
            row.put("comment", s.getComment());
            row.put("status", s.getStatus());
            row.put("submittedAt", s.getSubmittedAt());
            row.put("followUpAt", s.getFollowUpAt());
            row.put("followUpBy", s.getFollowUpBy());
            row.put("followUpByName", s.getFollowUpBy() == null ? "" : users.getOrDefault(s.getFollowUpBy(), ""));
            row.put("followUpResult", s.getFollowUpResult());
            row.put("createdAt", s.getCreatedAt());
            return row;
        }).toList();
        List<EduSurvey> submitted = surveys.stream().filter(s -> "SUBMITTED".equals(s.getStatus())).toList();
        double avg = submitted.stream().filter(s -> s.getScore() != null)
                .mapToInt(EduSurvey::getScore).average().orElse(0);
        Map<String, Long> distribution = new LinkedHashMap<>();
        for (int star = 5; star >= 1; star--) {
            final int target = star;
            distribution.put(String.valueOf(star),
                    submitted.stream().filter(s -> s.getScore() != null && s.getScore() == target).count());
        }
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("total", items.size());
        summary.put("submitted", submitted.size());
        summary.put("pending", items.size() - submitted.size());
        summary.put("avgScore", Math.round(avg * 10) / 10.0);
        summary.put("distribution", distribution);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("summary", summary);
        result.put("items", items);
        return Result.ok(result);
    }

    public record CreateRequest(Long studentId, Long teacherId, String title) {
    }

    @PostMapping("/surveys")
    public Result<Map<String, Object>> create(@RequestBody CreateRequest request) {
        if (scopeService.isParent() || scopeService.isSales()) {
            throw new BizException(403, "仅校长、老师或平台管理员可发起满意度调查");
        }
        if (request.studentId() == null) {
            throw new BizException("请选择要回访的学员");
        }
        Student student = studentMapper.selectById(request.studentId());
        if (student == null || !Objects.equals(student.getOrgId(), UserContext.orgId())) {
            throw new BizException("学员不存在");
        }
        if (!scopeService.canAccessStudent(student)) {
            throw new BizException(403, "该学员不在你负责的班级");
        }
        Long teacherId = resolveTeacherId(request.teacherId(), student);
        SysUser teacher = teacherId == null ? null : userMapper.selectById(teacherId);
        String teacherName = teacher == null || teacher.getName() == null || teacher.getName().isBlank()
                ? "未指定" : teacher.getName();
        EduSurvey survey = new EduSurvey();
        survey.setOrgId(UserContext.orgId());
        survey.setCampusId(student.getCampusId() == null ? campusService.currentCampusId() : student.getCampusId());
        survey.setStudentId(student.getId());
        survey.setTeacherId(teacher == null ? null : teacherId);
        // 生成时快照任课老师姓名：后续老师换班 / 账号变更不影响这份问卷的归属展示
        survey.setTeacherName(teacherName);
        survey.setTitle(request.title() == null || request.title().isBlank()
                ? student.getName() + " 的课程满意度回访" : request.title().trim());
        survey.setToken(UUID.randomUUID().toString().replace("-", ""));
        survey.setStatus("PENDING");
        survey.setCreatedBy(UserContext.userId());
        survey.setCreatedAt(LocalDateTime.now());
        surveyMapper.insert(survey);
        notificationService.notifyStudent(survey.getOrgId(), survey.getStudentId(), "SURVEY",
                "课程满意度调查", "老师发来一份满意度调查，花 30 秒给本次课程打个分吧", "SURVEY", survey.getId());
        return Result.ok(Map.of("id", survey.getId(), "token", survey.getToken()));
    }

    @DeleteMapping("/surveys/{id}")
    public Result<Map<String, Object>> remove(@PathVariable Long id) {
        EduSurvey survey = requireSurvey(id);
        boolean manager = scopeService.isBoss() || scopeService.isPlatformAdmin();
        if (!manager && !Objects.equals(survey.getCreatedBy(), UserContext.userId())) {
            throw new BizException(403, "只能删除自己发起的调查");
        }
        surveyMapper.deleteById(id);
        return Result.ok(Map.of("id", id));
    }

    @GetMapping("/public/survey/{token}")
    public Result<Map<String, Object>> publicInfo(@PathVariable String token) {
        EduSurvey survey = requireByToken(token);
        Org org = orgMapper.selectById(survey.getOrgId());
        Student student = survey.getStudentId() == null ? null : studentMapper.selectById(survey.getStudentId());
        SysUser teacher = survey.getTeacherId() == null ? null : userMapper.selectById(survey.getTeacherId());
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("orgName", org == null ? "启明AI 合作机构" : org.getName());
        view.put("title", survey.getTitle());
        view.put("studentName", student == null ? "学员" : student.getName());
        view.put("teacherName", teacherNameOf(survey, Map.of()));
        view.put("status", survey.getStatus());
        view.put("score", survey.getScore());
        view.put("comment", survey.getComment());
        view.put("submitted", "SUBMITTED".equals(survey.getStatus()));
        return Result.ok(view);
    }

    public record SubmitRequest(Integer score, String comment) {
    }

    @PostMapping("/public/survey/{token}")
    public Result<Map<String, Object>> submit(@PathVariable String token, @RequestBody SubmitRequest request) {
        EduSurvey survey = requireByToken(token);
        if ("SUBMITTED".equals(survey.getStatus())) {
            throw new BizException("这份问卷已经提交过了，感谢你的反馈");
        }
        if (request.score() == null || request.score() < 1 || request.score() > 5) {
            throw new BizException("请先给本次课程打个分（1-5 星）");
        }
        survey.setScore(request.score());
        survey.setComment(request.comment() == null ? null : request.comment().trim());
        survey.setStatus("SUBMITTED");
        survey.setSubmittedAt(LocalDateTime.now());
        surveyMapper.updateById(survey);

        notificationService.notifyStudent(survey.getOrgId(), survey.getStudentId(), "SURVEY",
                "满意度调查已提交", "家长评分 " + survey.getScore() + " 星"
                        + (survey.getComment() == null || survey.getComment().isBlank()
                        ? "" : "；留言：" + survey.getComment()), "SURVEY", survey.getId());
        if (survey.getScore() <= 3) {
            Student student = survey.getStudentId() == null ? null : studentMapper.selectById(survey.getStudentId());
            todoService.create(survey.getOrgId(), survey.getCampusId(), "SURVEY_FOLLOWUP",
                    "低分回访：" + (student == null ? "学员" : student.getName()),
                    "家长满意度 " + survey.getScore() + " 星，请尽快回访了解原因"
                            + (survey.getComment() == null || survey.getComment().isBlank()
                            ? "" : "；留言：" + survey.getComment()),
                    "SURVEY", survey.getId(), survey.getCreatedBy(), LocalDateTime.now().plusDays(1));
        }
        return Result.ok(Map.of("score", survey.getScore(), "status", survey.getStatus()));
    }

    /**
     * 问卷任课老师解析顺序：显式指定且有效的老师 → 学员所在班级的任课老师 →
     * 学员最近一节已排课次的任课老师；都取不到返回 null，由展示层显示「未指定」。
     * 明确禁止回退到当前操作人，避免平台管理员被记成任课老师。
     */
    private Long resolveTeacherId(Long requestedTeacherId, Student student) {
        if (requestedTeacherId != null) {
            SysUser requested = userMapper.selectById(requestedTeacherId);
            if (requested != null && Objects.equals(requested.getOrgId(), UserContext.orgId())) {
                return requestedTeacherId;
            }
        }
        if (student.getClassId() != null) {
            EduClass clazz = classMapper.selectById(student.getClassId());
            if (clazz != null && clazz.getTeacherId() != null) {
                return clazz.getTeacherId();
            }
        }
        LambdaQueryWrapper<Lesson> lessonQuery = new LambdaQueryWrapper<Lesson>()
                .eq(Lesson::getOrgId, UserContext.orgId())
                .isNotNull(Lesson::getTeacherId)
                .orderByDesc(Lesson::getLessonDate)
                .orderByDesc(Lesson::getStartTime)
                .last("limit 1");
        if (student.getClassId() != null) {
            lessonQuery.and(w -> w.eq(Lesson::getClassId, student.getClassId())
                    .or().eq(Lesson::getStudentId, student.getId()));
        } else {
            lessonQuery.eq(Lesson::getStudentId, student.getId());
        }
        Lesson lesson = lessonMapper.selectOne(lessonQuery);
        return lesson == null ? null : lesson.getTeacherId();
    }

    /**
     * 问卷老师展示名：优先快照，其次按 id 查；取不到统一「未指定」。
     */
    private String teacherNameOf(EduSurvey survey, Map<Long, String> users) {
        if (survey.getTeacherName() != null && !survey.getTeacherName().isBlank()) {
            return survey.getTeacherName();
        }
        if (survey.getTeacherId() == null) {
            return "未指定";
        }
        String name = users.get(survey.getTeacherId());
        if (name == null || name.isBlank()) {
            SysUser user = userMapper.selectById(survey.getTeacherId());
            name = user == null ? null : user.getName();
        }
        return name == null || name.isBlank() ? "未指定" : name;
    }

    private EduSurvey requireSurvey(Long id) {
        EduSurvey survey = surveyMapper.selectById(id);
        if (survey == null || !Objects.equals(survey.getOrgId(), UserContext.orgId())) {
            throw new BizException("满意度调查不存在");
        }
        return survey;
    }

    private EduSurvey requireByToken(String token) {
        EduSurvey survey = surveyMapper.selectOne(new LambdaQueryWrapper<EduSurvey>()
                .eq(EduSurvey::getToken, token).last("limit 1"));
        if (survey == null) {
            throw new BizException(404, "链接已失效，请联系老师重新发送");
        }
        return survey;
    }
}
