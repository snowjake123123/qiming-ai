package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qiming.ai.ai.AiService;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.EduClass;
import com.qiming.ai.entity.Homework;
import com.qiming.ai.entity.Lesson;
import com.qiming.ai.entity.Student;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.EduClassMapper;
import com.qiming.ai.mapper.HomeworkMapper;
import com.qiming.ai.mapper.LessonMapper;
import com.qiming.ai.mapper.StudentMapper;
import com.qiming.ai.mapper.SysUserMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 课后作业：家长拍照提交 → 大模型批改 → 老师复核
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class HomeworkService {

    /** AI 判定照片学科与作业所属学科不一致时的统一提示 */
    private static final String SUBJECT_MISMATCH_PREFIX = "学科不匹配，请老师人工复核：";

    /** AI 评语里出现其它学科内容时的统一提示（只提示复核，不直接判 0 分） */
    private static final String CONTENT_MISMATCH_PREFIX = "内容可能不匹配，请老师复核：";

    /** AI 判定照片不是本学科作业时的统一提示 */
    private static final String OFF_SUBJECT_COMMENT = "疑似非本学科作业，需老师复核";

    /**
     * 学科关键词表：用于「作业评语串科」的启发式检查，不做语义理解，
     * 只收明确的教学内容词，避免把「书写」「认真」这类通用评语误判。
     */
    private static final Map<String, List<String>> SUBJECT_KEYWORDS = Map.of(
            "英语", List.of("英语", "单词", "句型", "拼读", "自然拼读", "音标", "听力", "口语", "字母"),
            "数学", List.of("数学", "解方程", "方程", "几何", "三角形", "应用题", "竖式", "小数"),
            "语文", List.of("语文", "拼音", "古诗", "汉字", "作文", "造句", "成语"),
            "物理", List.of("物理", "电路", "受力", "浮力"),
            "化学", List.of("化学", "化学式", "元素周期"));

    private final HomeworkMapper homeworkMapper;
    private final StudentMapper studentMapper;
    private final EduClassMapper classMapper;
    private final LessonMapper lessonMapper;
    private final SysUserMapper userMapper;
    private final ScopeService scopeService;
    private final CampusService campusService;
    private final AiService aiService;
    private final ObjectMapper objectMapper;
    private final NotificationService notificationService;
    private final PointsService pointsService;
    private final WrongbookService wrongbookService;

    public record SubmitRequest(Long studentId, Long lessonId, Long classId, String subject,
                                String title, String requirement, List<String> images, String note) {
    }

    public record ReviewRequest(Integer score, String comment) {
    }

    /**
     * 家长拍照提交：先落库再调用大模型批改，AI 失败也不影响提交
     */
    public Map<String, Object> submit(SubmitRequest request) {
        Student student = currentStudent(request.studentId());
        List<String> images = request.images() == null ? List.of() : request.images().stream()
                .filter(url -> url != null && !url.isBlank())
                .filter(url -> url.startsWith("/api/files/"))
                .distinct().limit(9).toList();
        if (images.isEmpty()) {
            throw new BizException("请先拍照或选择作业图片");
        }

        Lesson lesson = request.lessonId() == null ? null : lessonMapper.selectById(request.lessonId());
        if (lesson != null && !Objects.equals(lesson.getOrgId(), UserContext.orgId())) {
            throw new BizException("课程不存在");
        }
        Long classId = request.classId() != null ? request.classId()
                : (lesson != null ? lesson.getClassId() : student.getClassId());
        EduClass clazz = classId == null ? null : classMapper.selectById(classId);
        if (clazz != null && !Objects.equals(clazz.getOrgId(), UserContext.orgId())) {
            clazz = null;
        }

        Homework homework = new Homework();
        homework.setOrgId(UserContext.orgId());
        homework.setCampusId(student.getCampusId() != null ? student.getCampusId() : campusService.currentCampusId());
        homework.setClassId(classId);
        homework.setLessonId(lesson == null ? null : lesson.getId());
        homework.setStudentId(student.getId());
        homework.setTeacherId(lesson != null && lesson.getTeacherId() != null
                ? lesson.getTeacherId() : (clazz == null ? null : clazz.getTeacherId()));
        homework.setSubject(blank(request.subject()) ? (clazz == null || blank(clazz.getCourseName())
                ? "主科" : clazz.getCourseName()) : request.subject().trim());
        homework.setTitle(blank(request.title()) ? "课后作业" : clip(request.title().trim(), 150));
        homework.setRequirement(clip(request.requirement(), 480));
        homework.setImagesJson(writeJson(images));
        homework.setNote(clip(request.note(), 480));
        homework.setStatus("SUBMITTED");
        homework.setCreatedBy(UserContext.userId());
        homework.setCreatedAt(LocalDateTime.now());
        homeworkMapper.insert(homework);

        grade(homework, student);
        // 作业提交成功加积分：按作业记录 id 幂等，同一份作业重复处理不会重复加分
        try {
            pointsService.earnForHomework(homework.getOrgId(), homework.getStudentId(), homework.getId());
        } catch (Exception e) {
            log.warn("homework points failed: {}", e.getMessage());
        }
        return view(homework);
    }

    /**
     * 调用大模型批改：把照片交给多模态模型，返回评分、亮点、问题与建议
     */
    private void grade(Homework homework, Student student) {
        boolean needReview = false;
        EduClass clazz = homework.getClassId() == null ? null : classMapper.selectById(homework.getClassId());
        try {
            Map<String, Object> result = aiService.homeworkReview(homework, student, imagesOf(homework));
            needReview = Boolean.FALSE.equals(result.get("subjectMatched"));
            if (needReview) {
                applyOffSubject(homework, textOf(result.get("subjectNote")));
            } else {
                homework.setAiScore(clampScore(intOf(result.get("score"))));
                homework.setAiLevel(clip(textOf(result.get("level")), 30));
                String comment = textOf(result.get("comment"));
                if (crossSubjectWord(comment, subjectText(homework, clazz)) != null) {
                    // 评语里出现其它学科的教学内容词：只加提示并保持待复核，不因关键词命中直接判 0 分
                    comment = CONTENT_MISMATCH_PREFIX + comment;
                }
                homework.setAiComment(comment);
                Map<String, Object> detail = new LinkedHashMap<>();
                detail.put("strengths", stringList(result.get("strengths")));
                detail.put("issues", stringList(result.get("issues")));
                detail.put("suggestions", stringList(result.get("suggestions")));
                homework.setAiDetailJson(writeJson(detail));
                homework.setCommentStatus("PENDING");
                homework.setStatus("AI_DONE");
            }
            homework.setAiSource(textOf(result.get("source")));
            homework.setAiAt(LocalDateTime.now());
        } catch (Exception e) {
            log.warn("homework ai review failed: {}", e.getMessage());
            homework.setAiComment("AI 批改暂时不可用，老师会尽快人工批改。");
            homework.setAiSource("TEMPLATE");
            homework.setAiAt(LocalDateTime.now());
            homework.setStatus("SUBMITTED");
        }
        homeworkMapper.updateById(homework);
        if (needReview) {
            // updateById 会忽略 null 字段，重新批改时需显式清空旧的 AI 分，避免误分进入学情统计
            homeworkMapper.update(null, new LambdaUpdateWrapper<Homework>()
                    .eq(Homework::getId, homework.getId())
                    .set(Homework::getAiScore, null));
        } else if ("MODEL".equals(homework.getAiSource())) {
            // 批改完成（真模型给出的问题点）才沉淀错题：模板兜底文案不是孩子的真实错题
            recordWrongQuestions(homework);
        }
    }

    /**
     * 作业错题沉淀：AI 批改指出的问题点即为需要订正的题目，同一份作业只沉淀一次
     */
    private void recordWrongQuestions(Homework homework) {
        try {
            Map<String, Object> detail = readDetail(homework.getAiDetailJson());
            List<String> issues = stringList(detail.get("issues"));
            List<String> suggestions = stringList(detail.get("suggestions"));
            wrongbookService.recordHomework(homework.getOrgId(), homework.getStudentId(), homework.getId(),
                    homework.getSubject(), issues, suggestions);
        } catch (Exception e) {
            log.warn("homework wrongbook record failed: {}", e.getMessage());
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> readDetail(String json) {
        Object parsed = readJson(json);
        return parsed instanceof Map ? (Map<String, Object>) parsed : Map.of();
    }

    /**
     * 疑似非本学科作业：不给分、不写学情，挂起等老师人工复核
     */
    private void applyOffSubject(Homework homework, String note) {
        homework.setAiScore(null);
        homework.setAiLevel("待人工复核");
        homework.setAiComment(SUBJECT_MISMATCH_PREFIX + (blank(note) ? "AI 判定照片内容与作业学科不一致。" : note));
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("strengths", List.of());
        detail.put("issues", List.of(OFF_SUBJECT_COMMENT));
        detail.put("suggestions", List.of("请老师确认作业学科后人工评分"));
        homework.setAiDetailJson(writeJson(detail));
        homework.setCommentStatus("NEED_REVIEW");
        homework.setStatus("AI_DONE");
    }

    /**
     * 作业所属学科文本：作业科目 + 所属课程名，用于判断这份作业属于哪个学科
     */
    private String subjectText(Homework homework, EduClass clazz) {
        StringBuilder builder = new StringBuilder();
        if (!blank(homework.getSubject())) {
            builder.append(homework.getSubject()).append(' ');
        }
        if (clazz != null && !blank(clazz.getCourseName())) {
            builder.append(clazz.getCourseName());
        }
        return builder.toString().trim();
    }

    /**
     * 返回评语里出现的其它学科词；无法判断作业学科或没有命中时返回 null
     */
    private String crossSubjectWord(String comment, String subjectText) {
        if (blank(comment) || blank(subjectText)) {
            return null;
        }
        List<String> own = new ArrayList<>();
        SUBJECT_KEYWORDS.forEach((subject, words) -> {
            if (subjectText.contains(subject) || words.stream().anyMatch(subjectText::contains)) {
                own.add(subject);
            }
        });
        if (own.isEmpty()) {
            return null;
        }
        for (Map.Entry<String, List<String>> entry : SUBJECT_KEYWORDS.entrySet()) {
            if (own.contains(entry.getKey())) {
                continue;
            }
            for (String word : entry.getValue()) {
                if (comment.contains(word)) {
                    return word;
                }
            }
        }
        return null;
    }

    /** AI 分数统一截断到 0-100 */
    private Integer clampScore(Integer score) {
        return score == null ? null : Math.max(0, Math.min(100, score));
    }

    public Map<String, Object> aiReviewAgain(Long id) {
        Homework homework = require(id);
        requireStaffAccess(homework);
        Student student = studentMapper.selectById(homework.getStudentId());
        if (student == null) {
            throw new BizException("学员不存在");
        }
        grade(homework, student);
        return view(homework);
    }

    public List<Map<String, Object>> list(String status, Long classId) {
        if (scopeService.isSales()) {
            throw new BizException(403, "招生顾问暂不查看作业批改");
        }
        LambdaQueryWrapper<Homework> query = new LambdaQueryWrapper<Homework>()
                .eq(Homework::getOrgId, UserContext.orgId())
                .eq(classId != null, Homework::getClassId, classId);
        if (!blank(status) && !"ALL".equalsIgnoreCase(status)) {
            query.eq(Homework::getStatus, status.toUpperCase());
        }
        List<Long> visible = scopeService.visibleStudentIds();
        if (visible != null) {
            if (visible.isEmpty()) {
                return List.of();
            }
            query.in(Homework::getStudentId, visible);
        }
        List<Homework> list = homeworkMapper.selectList(query
                .orderByDesc(Homework::getId).last("limit 200"));
        return views(list);
    }

    public Map<String, Object> detail(Long id) {
        Homework homework = require(id);
        if (scopeService.isParent()) {
            Long bound = boundStudentId();
            if (!Objects.equals(bound, homework.getStudentId())) {
                throw new BizException(403, "只能查看自己孩子的作业");
            }
        } else {
            requireStaffAccess(homework);
        }
        return view(homework);
    }

    public Map<String, Object> review(Long id, ReviewRequest request) {
        Homework homework = require(id);
        requireStaffAccess(homework);
        if (request.score() != null) {
            if (request.score() < 0 || request.score() > 100) {
                throw new BizException("评分需在 0-100 之间");
            }
            homework.setScore(request.score());
        }
        if (request.comment() != null) {
            homework.setTeacherComment(clip(request.comment(), 1000));
        }
        homework.setStatus("REVIEWED");
        homework.setCommentStatus("CONFIRMED");
        homework.setReviewerId(UserContext.userId());
        homework.setReviewedAt(LocalDateTime.now());
        homeworkMapper.updateById(homework);
        notificationService.notifyStudent(homework.getOrgId(), homework.getStudentId(), "HOMEWORK",
                "作业批改完成", "老师已批改作业，得分 " + (homework.getScore() == null ? "--" : homework.getScore())
                        + " 分" + (homework.getTeacherComment() == null || homework.getTeacherComment().isBlank()
                        ? "" : "，评语：" + homework.getTeacherComment()), "HOMEWORK", homework.getId());
        return view(homework);
    }

    // ---------------- 内部工具 ----------------

    private Student currentStudent(Long requested) {
        if (scopeService.isParent()) {
            Long bound = boundStudentId();
            Student student = studentMapper.selectById(bound);
            if (student == null || !Objects.equals(student.getOrgId(), UserContext.orgId())) {
                throw new BizException(403, "家长账号未绑定学员，请联系校区");
            }
            return student;
        }
        if (requested == null) {
            throw new BizException("请选择学员");
        }
        Student student = studentMapper.selectById(requested);
        if (student == null || !Objects.equals(student.getOrgId(), UserContext.orgId())) {
            throw new BizException("学员不存在");
        }
        if (!scopeService.canAccessStudent(student)) {
            throw new BizException(403, "该学员不在你负责的班级");
        }
        return student;
    }

    private Long boundStudentId() {
        List<Long> bound = scopeService.visibleStudentIds();
        if (bound == null || bound.isEmpty()) {
            throw new BizException(403, "家长账号未绑定学员，请联系校区");
        }
        return bound.get(0);
    }

    private void requireStaffAccess(Homework homework) {
        if (scopeService.isParent()) {
            Long bound = boundStudentId();
            if (!Objects.equals(bound, homework.getStudentId())) {
                throw new BizException(403, "只能查看自己孩子的作业");
            }
            return;
        }
        Student student = studentMapper.selectById(homework.getStudentId());
        if (student == null || !scopeService.canAccessStudent(student)) {
            throw new BizException(403, "该作业不在你负责的班级");
        }
    }

    private Homework require(Long id) {
        Homework homework = homeworkMapper.selectById(id);
        if (homework == null || !Objects.equals(homework.getOrgId(), UserContext.orgId())) {
            throw new BizException("作业不存在");
        }
        return homework;
    }

    private List<Map<String, Object>> views(List<Homework> list) {
        if (list.isEmpty()) {
            return List.of();
        }
        Map<Long, Student> students = studentMapper.selectList(new LambdaQueryWrapper<Student>()
                        .eq(Student::getOrgId, UserContext.orgId())).stream()
                .collect(Collectors.toMap(Student::getId, Function.identity(), (a, b) -> a));
        Map<Long, EduClass> classes = classMapper.selectList(new LambdaQueryWrapper<EduClass>()
                        .eq(EduClass::getOrgId, UserContext.orgId())).stream()
                .collect(Collectors.toMap(EduClass::getId, Function.identity(), (a, b) -> a));
        Map<Long, SysUser> users = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getOrgId, UserContext.orgId())).stream()
                .collect(Collectors.toMap(SysUser::getId, Function.identity(), (a, b) -> a));
        return list.stream().map(homework -> view(homework,
                students.get(homework.getStudentId()),
                homework.getClassId() == null ? null : classes.get(homework.getClassId()),
                homework.getTeacherId() == null ? null : users.get(homework.getTeacherId()))).toList();
    }

    private Map<String, Object> view(Homework homework) {
        Student student = studentMapper.selectById(homework.getStudentId());
        EduClass clazz = homework.getClassId() == null ? null : classMapper.selectById(homework.getClassId());
        SysUser teacher = homework.getTeacherId() == null ? null : userMapper.selectById(homework.getTeacherId());
        return view(homework, student, clazz, teacher);
    }

    private Map<String, Object> view(Homework homework, Student student, EduClass clazz, SysUser teacher) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", homework.getId());
        view.put("studentId", homework.getStudentId());
        view.put("studentName", student == null ? "学员" : student.getName());
        view.put("avatarColor", student == null ? "#17524A" : student.getAvatarColor());
        view.put("classId", homework.getClassId());
        view.put("className", clazz == null ? "" : clazz.getName());
        view.put("lessonId", homework.getLessonId());
        view.put("teacherId", homework.getTeacherId());
        view.put("teacherName", teacher == null ? "" : teacher.getName());
        view.put("subject", homework.getSubject());
        view.put("title", homework.getTitle());
        view.put("requirement", homework.getRequirement());
        view.put("note", homework.getNote());
        view.put("images", imagesOf(homework));
        view.put("status", homework.getStatus());
        view.put("aiScore", homework.getAiScore());
        view.put("aiLevel", homework.getAiLevel());
        view.put("aiComment", homework.getAiComment());
        view.put("aiDetail", readJson(homework.getAiDetailJson()));
        view.put("aiSource", homework.getAiSource());
        view.put("aiAt", homework.getAiAt());
        view.put("commentStatus", homework.getCommentStatus());
        view.put("score", homework.getScore());
        view.put("teacherComment", homework.getTeacherComment());
        view.put("reviewedAt", homework.getReviewedAt());
        view.put("createdAt", homework.getCreatedAt());
        return view;
    }

    @SuppressWarnings("unchecked")
    private List<String> imagesOf(Homework homework) {
        if (blank(homework.getImagesJson())) {
            return List.of();
        }
        try {
            List<String> list = objectMapper.readValue(homework.getImagesJson(), List.class);
            return list == null ? List.of() : list.stream().filter(Objects::nonNull)
                    .map(String::valueOf).toList();
        } catch (Exception e) {
            return List.of();
        }
    }

    private Object readJson(String json) {
        if (blank(json)) {
            return new LinkedHashMap<String, Object>();
        }
        try {
            return objectMapper.readValue(json, Object.class);
        } catch (Exception e) {
            return new LinkedHashMap<String, Object>();
        }
    }

    private List<String> stringList(Object value) {
        if (value instanceof List<?> list) {
            List<String> result = new ArrayList<>();
            for (Object item : list) {
                if (item != null && !String.valueOf(item).isBlank()) {
                    result.add(String.valueOf(item).trim());
                }
            }
            return result;
        }
        return List.of();
    }

    private Integer intOf(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(value).trim());
        } catch (Exception e) {
            return null;
        }
    }

    private String textOf(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new BizException(500, "作业保存失败");
        }
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static String clip(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }
}
