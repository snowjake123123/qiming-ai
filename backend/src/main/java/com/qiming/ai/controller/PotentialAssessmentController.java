package com.qiming.ai.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qiming.ai.ai.AiService;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.Assessment;
import com.qiming.ai.entity.Student;
import com.qiming.ai.mapper.AssessmentMapper;
import com.qiming.ai.mapper.StudentMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * 新生潜能测评：六维打分生成测评报告（含 AI 解读与家长建议），落 edu_assessment。
 * 与课后动态测评（/api/assessments 的课次任务看板）是两套数据，接口单独放在 /api/potential-assessments。
 */
@Slf4j
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class PotentialAssessmentController {

    private static final List<String> DIM_KEYS = List.of(
            "listening", "speaking", "reading", "phonics", "confidence", "habit");

    private final AssessmentMapper assessmentMapper;
    private final StudentMapper studentMapper;
    private final AiService aiService;
    private final ScopeService scopeService;
    private final ObjectMapper objectMapper;

    public record CreateRequest(Long studentId, Map<String, Integer> scores) {
    }

    public record ReviewRequest(Long studentId, Map<String, Integer> scores) {
    }

    @GetMapping("/potential-assessments")
    public Result<List<Map<String, Object>>> list(@RequestParam(required = false) Long studentId) {
        requireStaff();
        List<Assessment> rows;
        if (studentId != null) {
            requireStudent(studentId);
            rows = assessmentMapper.selectList(new LambdaQueryWrapper<Assessment>()
                    .eq(Assessment::getOrgId, UserContext.orgId())
                    .eq(Assessment::getStudentId, studentId)
                    .orderByDesc(Assessment::getAssessDate).orderByDesc(Assessment::getId));
        } else {
            List<Long> visible = scopeService.visibleStudentIds();
            if (visible != null && visible.isEmpty()) {
                return Result.ok(List.of());
            }
            LambdaQueryWrapper<Assessment> query = new LambdaQueryWrapper<Assessment>()
                    .eq(Assessment::getOrgId, UserContext.orgId());
            if (visible != null) {
                query.in(Assessment::getStudentId, visible);
            }
            rows = assessmentMapper.selectList(query
                    .orderByDesc(Assessment::getAssessDate).orderByDesc(Assessment::getId).last("limit 100"));
        }
        if (rows.isEmpty()) {
            return Result.ok(List.of());
        }
        List<Long> ids = rows.stream().map(Assessment::getStudentId).filter(Objects::nonNull).distinct().toList();
        Map<Long, Student> students = studentMapper.selectBatchIds(ids).stream()
                .collect(Collectors.toMap(Student::getId, s -> s, (a, b) -> a));
        return Result.ok(rows.stream().map(row -> view(row, students.get(row.getStudentId()))).toList());
    }

    @GetMapping("/potential-assessments/{id}")
    public Result<Map<String, Object>> detail(@PathVariable Long id) {
        requireStaff();
        Assessment assessment = assessmentMapper.selectById(id);
        if (assessment == null || !Objects.equals(assessment.getOrgId(), UserContext.orgId())) {
            throw new BizException("测评记录不存在");
        }
        Student student = requireStudent(assessment.getStudentId());
        return Result.ok(view(assessment, student));
    }

    @PostMapping("/potential-assessments")
    public Result<Map<String, Object>> create(@RequestBody(required = false) CreateRequest request) {
        requireStaff();
        if (request == null) {
            throw new BizException("请填写测评内容");
        }
        Student student = requireStudent(request.studentId());
        Map<String, Integer> scores = normalizeScores(request.scores());
        Map<String, Object> review = buildReview(student, scores);
        int total = (int) Math.round(scores.values().stream().mapToInt(Integer::intValue).average().orElse(0));
        Assessment assessment = new Assessment();
        assessment.setOrgId(UserContext.orgId());
        assessment.setStudentId(student.getId());
        assessment.setAssessDate(LocalDate.now());
        assessment.setScores(writeJson(scores));
        assessment.setTotal(total);
        assessment.setLevel(String.valueOf(review.getOrDefault("level", levelOf(total))));
        assessment.setAiReview(String.valueOf(review.getOrDefault("review", "")));
        assessment.setSuggestions(writeJson(review.getOrDefault("suggestions", List.of())));
        assessment.setStatus("DONE");
        assessment.setCreatedAt(LocalDateTime.now());
        assessmentMapper.insert(assessment);
        return Result.ok(view(assessment, student));
    }

    @PostMapping("/ai/assessment-review")
    public Result<Map<String, Object>> aiReview(@RequestBody(required = false) ReviewRequest request) {
        requireStaff();
        if (request == null) {
            throw new BizException("请填写测评内容");
        }
        Student student = requireStudent(request.studentId());
        Map<String, Integer> scores = normalizeScores(request.scores());
        return Result.ok(buildReview(student, scores));
    }

    private void requireStaff() {
        if (scopeService.isParent()) {
            throw new BizException(403, "家长账号不可访问潜能测评");
        }
        if (scopeService.isSales()) {
            throw new BizException(403, "招生顾问不可访问潜能测评");
        }
    }

    private Student requireStudent(Long id) {
        if (id == null) {
            throw new BizException("请选择学员");
        }
        Student student = studentMapper.selectById(id);
        if (student == null || !Objects.equals(student.getOrgId(), UserContext.orgId())) {
            throw new BizException("学员不存在");
        }
        if (!scopeService.canAccessStudent(student)) {
            throw new BizException(403, "该学员不在你负责的班级");
        }
        return student;
    }

    private Map<String, Integer> normalizeScores(Map<String, Integer> raw) {
        if (raw == null || raw.isEmpty()) {
            throw new BizException("请填写六维得分");
        }
        Map<String, Integer> scores = new LinkedHashMap<>();
        for (String key : DIM_KEYS) {
            Integer value = raw.get(key);
            if (value != null) {
                scores.put(key, clamp(value));
            }
        }
        for (Map.Entry<String, Integer> entry : raw.entrySet()) {
            if (!scores.containsKey(entry.getKey()) && entry.getValue() != null && scores.size() < 12) {
                scores.put(entry.getKey(), clamp(entry.getValue()));
            }
        }
        if (scores.isEmpty()) {
            throw new BizException("请填写六维得分");
        }
        return scores;
    }

    private int clamp(Integer value) {
        return Math.max(0, Math.min(100, value == null ? 0 : value));
    }

    /**
     * AI 解读兜底：模型未配置、积分不足或调用失败时仍按得分生成可用报告，不阻断老师出测评
     */
    private Map<String, Object> buildReview(Student student, Map<String, Integer> scores) {
        try {
            Map<String, Object> review = aiService.assessmentReview(student.getId(), scores);
            if (review != null && review.get("review") != null && review.get("suggestions") != null) {
                int total = (int) Math.round(scores.values().stream().mapToInt(Integer::intValue).average().orElse(0));
                review.putIfAbsent("level", levelOf(total));
                review.putIfAbsent("total", total);
                return review;
            }
        } catch (Exception e) {
            log.warn("potential assessment ai review fallback student={} reason={}", student.getId(), e.getMessage());
        }
        int total = (int) Math.round(scores.values().stream().mapToInt(Integer::intValue).average().orElse(0));
        Map<String, Integer> sorted = new TreeMap<>(scores);
        String bestKey = sorted.entrySet().stream().max(Map.Entry.comparingByValue())
                .map(Map.Entry::getKey).orElse("speaking");
        String worstKey = sorted.entrySet().stream().min(Map.Entry.comparingByValue())
                .map(Map.Entry::getKey).orElse("reading");
        String best = dimName(bestKey);
        String worst = dimName(worstKey);
        String level = levelOf(total);
        Map<String, Object> fallback = new LinkedHashMap<>();
        fallback.put("review", student.getName() + "的" + best + "表现最好，" + worst + "相对薄弱，整体处于" + level + "。"
                + "建议把练习重心放在" + worst + "上，每周至少 3 次、每次 10 分钟。");
        fallback.put("suggestions", List.of(
                "每天 10 分钟" + worst + "专项练习，固定时间",
                "保持打卡，连续 21 天形成习惯",
                "两周后复测一次，对比" + worst + "的变化"));
        fallback.put("level", level);
        fallback.put("total", total);
        fallback.put("source", "TEMPLATE");
        return fallback;
    }

    private String levelOf(int total) {
        if (total >= 85) {
            return "优势突出 · 进阶型";
        }
        if (total >= 72) {
            return "稳步上升 · 潜力型";
        }
        if (total >= 60) {
            return "基础巩固 · 待唤醒";
        }
        return "启蒙起步 · 需陪伴";
    }

    private String dimName(String key) {
        return switch (key) {
            case "listening" -> "听力理解";
            case "speaking" -> "口语表达";
            case "reading" -> "阅读解码";
            case "phonics" -> "自然拼读";
            case "confidence" -> "表达自信";
            case "habit" -> "学习习惯";
            default -> key;
        };
    }

    private Map<String, Object> view(Assessment assessment, Student student) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", assessment.getId());
        view.put("studentId", assessment.getStudentId());
        view.put("studentName", student == null ? "" : student.getName());
        view.put("assessDate", assessment.getAssessDate());
        view.put("scores", parseMap(assessment.getScores()));
        view.put("total", assessment.getTotal());
        view.put("level", assessment.getLevel());
        view.put("aiReview", assessment.getAiReview());
        view.put("suggestions", parseList(assessment.getSuggestions()));
        view.put("status", assessment.getStatus());
        view.put("createdAt", assessment.getCreatedAt());
        return view;
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            return "[]";
        }
    }

    private Map<String, Object> parseMap(String raw) {
        if (raw == null || raw.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(raw, new TypeReference<LinkedHashMap<String, Object>>() {
            });
        } catch (Exception e) {
            return Map.of();
        }
    }

    private List<String> parseList(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(raw, new TypeReference<List<String>>() {
            });
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }
}
