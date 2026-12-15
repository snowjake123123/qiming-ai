package com.qiming.ai.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qiming.ai.ai.AiService;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.Course;
import com.qiming.ai.entity.EduClass;
import com.qiming.ai.entity.Material;
import com.qiming.ai.entity.Quiz;
import com.qiming.ai.mapper.CourseMapper;
import com.qiming.ai.mapper.EduClassMapper;
import com.qiming.ai.mapper.MaterialMapper;
import com.qiming.ai.mapper.QuizMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 课后交互测验：老师基于教材 AI 生成听写 / 句子 / 语音问答，发布后家长端可做
 */
@Slf4j
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class QuizController {

    private final QuizMapper quizMapper;
    private final CourseMapper courseMapper;
    private final MaterialMapper materialMapper;
    private final EduClassMapper classMapper;
    private final AiService aiService;
    private final ScopeService scopeService;
    private final ObjectMapper objectMapper;

    @GetMapping("/quizzes")
    public Result<List<Map<String, Object>>> list(@RequestParam(required = false) Long courseId,
                                                  @RequestParam(required = false) String status) {
        if (scopeService.isParent()) {
            throw new BizException(403, "家长账号请使用家长端接口");
        }
        LambdaQueryWrapper<Quiz> query = new LambdaQueryWrapper<Quiz>()
                .eq(Quiz::getOrgId, UserContext.orgId())
                .orderByDesc(Quiz::getId);
        if (courseId != null) {
            query.eq(Quiz::getCourseId, courseId);
        }
        if (status != null && !status.isBlank()) {
            query.eq(Quiz::getStatus, status);
        }
        List<Quiz> quizzes = quizMapper.selectList(query);
        return Result.ok(quizzes.stream().map(quiz -> view(quiz, false)).toList());
    }

    @GetMapping("/quizzes/{id}")
    public Result<Map<String, Object>> detail(@PathVariable Long id) {
        if (scopeService.isParent()) {
            throw new BizException(403, "家长账号请使用家长端接口");
        }
        return Result.ok(view(requireQuiz(id), true));
    }

    public record GenerateRequest(Long courseId, Long materialId, String unitName, String type) {
    }

    @PostMapping("/ai/quiz")
    public Result<Map<String, Object>> generate(@RequestBody GenerateRequest request) {
        Course course = requireManage(request.courseId());
        Material material = request.materialId() == null ? latestMaterial(course.getId())
                : requireMaterial(course.getId(), request.materialId());
        if (material == null || !"READY".equals(material.getStatus())) {
            throw new BizException("请先上传并识别该课程的教材，再生成测验");
        }
        Map<String, Object> generated = aiService.generateQuiz(course, material, request.type(), request.unitName());
        generated.put("courseId", course.getId());
        generated.put("courseName", course.getName());
        generated.put("materialId", material.getId());
        generated.put("materialName", material.getName());
        return Result.ok(generated);
    }

    public record SaveRequest(Long courseId, Long materialId, String unitName, String type,
                              String title, Object questions, String status) {
    }

    @PostMapping("/quizzes")
    public Result<Map<String, Object>> create(@RequestBody SaveRequest request) {
        Course course = requireManage(request.courseId());
        String title = trim(request.title());
        if (title.isEmpty()) {
            throw new BizException("请填写测验标题");
        }
        List<Map<String, Object>> questions = readQuestions(request.questions());
        if (questions.isEmpty()) {
            throw new BizException("测验题目为空，请先生成题目");
        }
        Quiz quiz = new Quiz();
        quiz.setOrgId(UserContext.orgId());
        quiz.setCourseId(course.getId());
        quiz.setMaterialId(request.materialId());
        quiz.setUnitName(trim(request.unitName()));
        quiz.setType(normalizeType(request.type()));
        quiz.setTitle(title);
        quiz.setQuestionsJson(writeJson(request.questions()));
        String status = normalizeStatus(request.status());
        if ("PUBLISHED".equals(status) && !canPublish()) {
            throw new BizException(403, "仅校长、平台管理员或该课程任课老师可发布测验");
        }
        quiz.setStatus(status);
        quiz.setPublishedAt("PUBLISHED".equals(status) ? LocalDateTime.now() : null);
        quiz.setCreatedBy(UserContext.userId());
        quiz.setCreatedAt(LocalDateTime.now());
        quizMapper.insert(quiz);
        return Result.ok(view(quiz, true));
    }

    @PutMapping("/quizzes/{id}")
    public Result<Map<String, Object>> update(@PathVariable Long id, @RequestBody SaveRequest request) {
        Quiz quiz = requireQuiz(id);
        requireManage(quiz.getCourseId());
        if (request.title() != null && !request.title().isBlank()) {
            quiz.setTitle(request.title().trim());
        }
        if (request.unitName() != null) {
            quiz.setUnitName(request.unitName().trim());
        }
        if (request.materialId() != null) {
            quiz.setMaterialId(request.materialId());
        }
        if (request.type() != null && !request.type().isBlank()) {
            quiz.setType(normalizeType(request.type()));
        }
        if (request.questions() != null) {
            List<Map<String, Object>> questions = readQuestions(request.questions());
            if (questions.isEmpty()) {
                throw new BizException("测验题目为空");
            }
            quiz.setQuestionsJson(writeJson(request.questions()));
        }
        String status = normalizeStatus(request.status());
        if (!"DRAFT".equals(status)) {
            if (!List.of("PUBLISHED", "OFFLINE").contains(status)) {
                throw new BizException("状态不合法");
            }
            if ("PUBLISHED".equals(status) && !canPublish()) {
                throw new BizException(403, "仅校长、平台管理员或该课程任课老师可发布测验");
            }
            quiz.setStatus(status);
            quiz.setPublishedAt("PUBLISHED".equals(status)
                    ? (quiz.getPublishedAt() == null ? LocalDateTime.now() : quiz.getPublishedAt())
                    : null);
        }
        quizMapper.updateById(quiz);
        return Result.ok(view(quiz, true));
    }

    @DeleteMapping("/quizzes/{id}")
    public Result<Map<String, Object>> delete(@PathVariable Long id) {
        Quiz quiz = requireQuiz(id);
        requireManage(quiz.getCourseId());
        quizMapper.deleteById(id);
        return Result.ok(Map.of("deleted", id));
    }

    private boolean canPublish() {
        return scopeService.isBoss() || scopeService.isPlatformAdmin() || scopeService.isTeacher();
    }

    private Course requireManage(Long courseId) {
        if (courseId == null) {
            throw new BizException("请选择课程");
        }
        if (scopeService.isParent()) {
            throw new BizException(403, "家长账号不可维护测验");
        }
        Course course = courseMapper.selectById(courseId);
        if (course == null || !Objects.equals(course.getOrgId(), UserContext.orgId())) {
            throw new BizException("课程不存在");
        }
        if (scopeService.isBoss() || scopeService.isPlatformAdmin()) {
            return course;
        }
        if (scopeService.isTeacher()) {
            long count = classMapper.selectCount(new LambdaQueryWrapper<EduClass>()
                    .eq(EduClass::getOrgId, UserContext.orgId())
                    .eq(EduClass::getTeacherId, UserContext.userId())
                    .eq(EduClass::getCourseId, courseId));
            if (count > 0) {
                return course;
            }
        }
        throw new BizException(403, "仅校长或该课程任课老师可维护测验");
    }

    private Quiz requireQuiz(Long id) {
        Quiz quiz = quizMapper.selectById(id);
        if (quiz == null || !Objects.equals(quiz.getOrgId(), UserContext.orgId())) {
            throw new BizException("测验不存在");
        }
        return quiz;
    }

    private Material requireMaterial(Long courseId, Long materialId) {
        Material material = materialMapper.selectById(materialId);
        if (material == null || !Objects.equals(material.getOrgId(), UserContext.orgId())
                || !Objects.equals(material.getCourseId(), courseId)) {
            throw new BizException("教材不存在或不属于该课程");
        }
        return material;
    }

    private Material latestMaterial(Long courseId) {
        return materialMapper.selectOne(new LambdaQueryWrapper<Material>()
                .eq(Material::getOrgId, UserContext.orgId())
                .eq(Material::getCourseId, courseId)
                .eq(Material::getStatus, "READY")
                .orderByDesc(Material::getId).last("limit 1"));
    }

    private Map<String, Object> view(Quiz quiz, boolean withQuestions) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", quiz.getId());
        view.put("courseId", quiz.getCourseId());
        view.put("materialId", quiz.getMaterialId());
        view.put("unitName", quiz.getUnitName());
        view.put("type", quiz.getType());
        view.put("typeLabel", typeLabel(quiz.getType()));
        view.put("title", quiz.getTitle());
        view.put("status", quiz.getStatus());
        view.put("publishedAt", quiz.getPublishedAt());
        view.put("createdAt", quiz.getCreatedAt());
        Course course = quiz.getCourseId() == null ? null : courseMapper.selectById(quiz.getCourseId());
        view.put("courseName", course == null ? "" : course.getName());
        List<Map<String, Object>> questions = readQuestionsJson(quiz.getQuestionsJson());
        if (withQuestions) {
            view.put("questions", questions);
        }
        view.put("questionCount", questions.size());
        return view;
    }

    private String typeLabel(String type) {
        return com.qiming.ai.common.SubjectProfile.quizTypeLabel(type);
    }

    private String normalizeType(String type) {
        String value = trim(type).toUpperCase();
        return List.of("DICTATION", "SENTENCE", "QA", "CHOICE", "JUDGE", "PRACTICE").contains(value)
                ? value : "DICTATION";
    }

    private String normalizeStatus(String status) {
        String value = trim(status).toUpperCase();
        if (value.isEmpty()) {
            return "DRAFT";
        }
        return List.of("DRAFT", "PUBLISHED", "OFFLINE").contains(value) ? value : "DRAFT";
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> readQuestionsJson(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            Object value = objectMapper.readValue(json, Object.class);
            if (value instanceof List<?> list) {
                return list.stream().filter(item -> item instanceof Map)
                        .map(item -> (Map<String, Object>) item).toList();
            }
        } catch (Exception e) {
            log.warn("quiz questions parse failed: {}", e.getMessage());
        }
        return List.of();
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> readQuestions(Object raw) {
        if (raw instanceof List<?> list) {
            return list.stream().filter(item -> item instanceof Map)
                    .map(item -> (Map<String, Object>) item).toList();
        }
        return List.of();
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new BizException(500, "测验保存失败");
        }
    }

    private String trim(String value) {
        return value == null ? "" : value.trim();
    }
}
