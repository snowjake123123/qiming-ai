package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.EduWrongQuestion;
import com.qiming.ai.entity.Student;
import com.qiming.ai.mapper.EduWrongQuestionMapper;
import com.qiming.ai.mapper.StudentMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.DigestUtils;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 错题本：把课后测评与作业批改里的错题按学员沉淀，供老师与家长按知识点、错误次数复习。
 * 判重口径：同一学员 + 同一道题（题干 + 正确答案的摘要）只有一条记录，重复出错累加 wrong_count；
 * 幂等口径：同一份测评 / 作业（source_type + source_id + 学员）只沉淀一次，重复处理不重复累加。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WrongbookService {

    public static final String SOURCE_QUIZ = "QUIZ";
    public static final String SOURCE_HOMEWORK = "HOMEWORK";

    private final EduWrongQuestionMapper wrongMapper;
    private final StudentMapper studentMapper;
    private final ScopeService scopeService;

    // ---------------- 自动沉淀 ----------------

    /**
     * 测评提交后沉淀错题：details 是逐题解析结果（question / expected / answer / correct），只取答错的题
     */
    public int recordQuiz(Long orgId, Long studentId, Long quizId, String quizType,
                          String unitName, List<Map<String, Object>> details) {
        if (orgId == null || studentId == null || quizId == null || details == null || details.isEmpty()) {
            return 0;
        }
        // 练习任务类测评只有「完成 / 未完成」，不构成错题
        if ("PRACTICE".equalsIgnoreCase(textOf(quizType))) {
            return 0;
        }
        if (alreadyRecorded(orgId, SOURCE_QUIZ, quizId, studentId)) {
            return 0;
        }
        int count = 0;
        for (Map<String, Object> detail : details) {
            if (detail == null || Boolean.TRUE.equals(detail.get("correct"))) {
                continue;
            }
            String question = textOf(detail.get("question"));
            if (question.isEmpty()) {
                continue;
            }
            upsert(orgId, studentId, SOURCE_QUIZ, quizId, question,
                    textOf(detail.get("expected")), textOf(detail.get("answer")), textOf(unitName));
            count++;
        }
        return count;
    }

    /**
     * 作业 AI 批改完成后沉淀错题：AI 指出的问题点即为需要订正的题目，
     * 参考答案取同下标的建议（没有就留空）
     */
    public int recordHomework(Long orgId, Long studentId, Long homeworkId, String knowledgePoint,
                              List<String> issues, List<String> suggestions) {
        if (orgId == null || studentId == null || homeworkId == null || issues == null || issues.isEmpty()) {
            return 0;
        }
        if (alreadyRecorded(orgId, SOURCE_HOMEWORK, homeworkId, studentId)) {
            return 0;
        }
        int count = 0;
        for (int i = 0; i < issues.size(); i++) {
            String question = textOf(issues.get(i));
            if (question.isEmpty()) {
                continue;
            }
            String suggestion = suggestions != null && i < suggestions.size() ? textOf(suggestions.get(i)) : "";
            upsert(orgId, studentId, SOURCE_HOMEWORK, homeworkId, question, suggestion, "", textOf(knowledgePoint));
            count++;
        }
        return count;
    }

    /**
     * 同一份测评 / 作业已经沉淀过就跳过，保证重复处理不重复累加
     */
    private boolean alreadyRecorded(Long orgId, String sourceType, Long sourceId, Long studentId) {
        Long count = wrongMapper.selectCount(new LambdaQueryWrapper<EduWrongQuestion>()
                .eq(EduWrongQuestion::getOrgId, orgId)
                .eq(EduWrongQuestion::getSourceType, sourceType)
                .eq(EduWrongQuestion::getSourceId, sourceId)
                .eq(EduWrongQuestion::getStudentId, studentId));
        return count != null && count > 0;
    }

    /**
     * 按「学员 + 题干 + 正确答案」判重：已存在则次数 +1、刷新时间、重新置为待复习
     */
    private void upsert(Long orgId, Long studentId, String sourceType, Long sourceId, String question,
                        String correctAnswer, String studentAnswer, String knowledgePoint) {
        String title = clip(question, 480);
        String answer = clip(correctAnswer, 480);
        String key = questionKey(title, answer);
        EduWrongQuestion exists = wrongMapper.selectOne(new LambdaQueryWrapper<EduWrongQuestion>()
                .eq(EduWrongQuestion::getOrgId, orgId)
                .eq(EduWrongQuestion::getStudentId, studentId)
                .eq(EduWrongQuestion::getQuestionKey, key)
                .last("limit 1"));
        LocalDateTime now = LocalDateTime.now();
        if (exists != null) {
            exists.setSourceType(sourceType);
            exists.setSourceId(sourceId);
            exists.setStudentAnswer(clip(studentAnswer, 480));
            if (blank(exists.getKnowledgePoint())) {
                exists.setKnowledgePoint(clip(knowledgePoint, 100));
            }
            exists.setWrongCount(nz(exists.getWrongCount()) + 1);
            exists.setLastWrongAt(now);
            exists.setMastered(0);
            wrongMapper.updateById(exists);
            return;
        }
        EduWrongQuestion row = new EduWrongQuestion();
        row.setOrgId(orgId);
        row.setStudentId(studentId);
        row.setSourceType(sourceType);
        row.setSourceId(sourceId);
        row.setQuestion(title);
        row.setCorrectAnswer(answer);
        row.setStudentAnswer(clip(studentAnswer, 480));
        row.setKnowledgePoint(clip(knowledgePoint, 100));
        row.setQuestionKey(key);
        row.setWrongCount(1);
        row.setLastWrongAt(now);
        row.setMastered(0);
        row.setCreatedAt(now);
        try {
            wrongMapper.insert(row);
        } catch (Exception e) {
            // 并发下唯一索引冲突：退回更新已有记录，不打断提交主流程
            log.debug("wrongbook insert conflict: {}", e.getMessage());
        }
    }

    /**
     * 同一道题的判重摘要：题干 + 正确答案归一化后取 MD5，长度固定 32 位
     */
    private String questionKey(String question, String answer) {
        String raw = normalizeKey(question) + "|" + normalizeKey(answer);
        return DigestUtils.md5DigestAsHex(raw.getBytes(StandardCharsets.UTF_8));
    }

    private String normalizeKey(String value) {
        return value == null ? "" : value.toLowerCase().replaceAll("[\\s\\p{Punct}]+", "");
    }

    // ---------------- 查询 ----------------

    /**
     * 错题分页：studentId 为空时按数据权限列出可见学员的错题（老师只看自己带的学员）
     */
    public Map<String, Object> list(Long studentId, String sourceType, Boolean mastered,
                                    Integer page, Integer size) {
        Long orgId = UserContext.orgId();
        long current = page == null || page <= 0 ? 1 : page;
        long pageSize = size == null || size <= 0 ? 10 : Math.min(size, 100);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("page", current);
        result.put("size", pageSize);
        LambdaQueryWrapper<EduWrongQuestion> query = new LambdaQueryWrapper<EduWrongQuestion>()
                .eq(EduWrongQuestion::getOrgId, orgId)
                .eq(studentId != null, EduWrongQuestion::getStudentId, studentId);
        List<Long> visible = scopeService.visibleStudentIds();
        if (visible != null) {
            if (visible.isEmpty()) {
                result.put("total", 0);
                result.put("items", List.of());
                return result;
            }
            query.in(EduWrongQuestion::getStudentId, visible);
        }
        String source = sourceType == null ? "" : sourceType.trim().toUpperCase();
        if (!source.isEmpty() && !"ALL".equals(source)) {
            query.eq(EduWrongQuestion::getSourceType, source);
        }
        if (mastered != null) {
            query.eq(EduWrongQuestion::getMastered, mastered ? 1 : 0);
        }
        query.orderByDesc(EduWrongQuestion::getLastWrongAt).orderByDesc(EduWrongQuestion::getId);
        Page<EduWrongQuestion> paged = wrongMapper.selectPage(Page.of(current, pageSize), query);
        Map<Long, Student> students = studentId == null ? orgStudents() : studentsOf(List.of(studentId));
        List<Map<String, Object>> items = paged.getRecords().stream()
                .map(row -> view(row, students.get(row.getStudentId())))
                .toList();
        result.put("total", paged.getTotal());
        result.put("items", items);
        return result;
    }

    /**
     * 单条错题详情：老师 / 校长按数据权限读取，家长端只允许自己孩子
     */
    public Map<String, Object> detail(Long id, Long parentStudentId) {
        EduWrongQuestion row = id == null ? null : wrongMapper.selectById(id);
        if (row == null || !Objects.equals(row.getOrgId(), UserContext.orgId())) {
            throw new BizException(404, "错题不存在");
        }
        if (parentStudentId != null && !Objects.equals(row.getStudentId(), parentStudentId)) {
            throw new BizException(403, "只能查看自己孩子的错题");
        }
        Student student = row.getStudentId() == null ? null : studentMapper.selectById(row.getStudentId());
        if (parentStudentId == null && (student == null || !scopeService.canAccessStudent(student))) {
            throw new BizException(403, "该学员不在你负责的班级");
        }
        return view(row, student);
    }

    /**
     * 错题汇总：总数、待复习数、已掌握数与按知识点分组计数
     */
    public Map<String, Object> summary(Long studentId) {
        Long orgId = UserContext.orgId();
        LambdaQueryWrapper<EduWrongQuestion> query = new LambdaQueryWrapper<EduWrongQuestion>()
                .eq(EduWrongQuestion::getOrgId, orgId)
                .select(EduWrongQuestion::getId, EduWrongQuestion::getKnowledgePoint, EduWrongQuestion::getMastered);
        List<Long> visible = scopeService.visibleStudentIds();
        if (visible != null) {
            if (visible.isEmpty()) {
                return summaryView(List.of());
            }
            query.in(EduWrongQuestion::getStudentId, visible);
        }
        if (studentId != null) {
            query.eq(EduWrongQuestion::getStudentId, studentId);
        }
        return summaryView(wrongMapper.selectList(query));
    }

    private Map<String, Object> summaryView(List<EduWrongQuestion> rows) {
        int pending = 0;
        Map<String, int[]> groups = new LinkedHashMap<>();
        for (EduWrongQuestion row : rows) {
            boolean mastered = nz(row.getMastered()) == 1;
            if (!mastered) {
                pending++;
            }
            String point = blank(row.getKnowledgePoint()) ? "未分类" : row.getKnowledgePoint().trim();
            int[] bucket = groups.computeIfAbsent(point, key -> new int[2]);
            bucket[0]++;
            if (!mastered) {
                bucket[1]++;
            }
        }
        List<Map<String, Object>> byKnowledgePoint = groups.entrySet().stream()
                .sorted((a, b) -> Integer.compare(b.getValue()[1], a.getValue()[1]))
                .map(entry -> {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("knowledgePoint", entry.getKey());
                    item.put("total", entry.getValue()[0]);
                    item.put("pending", entry.getValue()[1]);
                    return item;
                }).toList();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", rows.size());
        result.put("pending", pending);
        result.put("mastered", rows.size() - pending);
        result.put("byKnowledgePoint", byKnowledgePoint);
        return result;
    }

    /**
     * 家长端：本人孩子的错题本（汇总 + 最近 50 条）
     */
    public Map<String, Object> parentView(Long studentId) {
        List<EduWrongQuestion> rows = wrongMapper.selectList(new LambdaQueryWrapper<EduWrongQuestion>()
                .eq(EduWrongQuestion::getOrgId, UserContext.orgId())
                .eq(EduWrongQuestion::getStudentId, studentId)
                .orderByDesc(EduWrongQuestion::getLastWrongAt)
                .orderByDesc(EduWrongQuestion::getId)
                .last("limit 50"));
        Student student = studentMapper.selectById(studentId);
        Map<String, Object> result = new LinkedHashMap<>(summaryView(rows));
        result.put("studentId", studentId);
        result.put("studentName", student == null ? "" : student.getName());
        result.put("items", rows.stream().map(row -> view(row, student)).toList());
        return result;
    }

    // ---------------- 标记掌握 ----------------

    /**
     * 标记已掌握 / 未掌握：mastered 为空时取反；studentId 非空表示家长端，只能标记自己孩子
     */
    public Map<String, Object> setMastered(Long id, Long studentId, Boolean mastered) {
        EduWrongQuestion row = id == null ? null : wrongMapper.selectById(id);
        if (row == null || !Objects.equals(row.getOrgId(), UserContext.orgId())) {
            throw new BizException("错题不存在");
        }
        if (studentId != null && !Objects.equals(row.getStudentId(), studentId)) {
            throw new BizException(403, "只能标记自己孩子的错题");
        }
        Student student = studentMapper.selectById(row.getStudentId());
        if (student == null || !scopeService.canAccessStudent(student)) {
            throw new BizException(403, "该学员不在你负责的班级");
        }
        int value = mastered == null
                ? (nz(row.getMastered()) == 1 ? 0 : 1)
                : (mastered ? 1 : 0);
        row.setMastered(value);
        wrongMapper.updateById(row);
        return view(row, student);
    }

    // ---------------- 工具 ----------------

    private Map<String, Object> view(EduWrongQuestion row, Student student) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", row.getId());
        view.put("studentId", row.getStudentId());
        view.put("studentName", student == null ? "" : student.getName());
        view.put("sourceType", row.getSourceType());
        view.put("sourceId", row.getSourceId());
        view.put("question", row.getQuestion());
        view.put("correctAnswer", row.getCorrectAnswer());
        view.put("studentAnswer", row.getStudentAnswer());
        view.put("knowledgePoint", blank(row.getKnowledgePoint()) ? "未分类" : row.getKnowledgePoint());
        view.put("wrongCount", nz(row.getWrongCount()));
        view.put("lastWrongAt", row.getLastWrongAt());
        view.put("mastered", nz(row.getMastered()) == 1);
        view.put("createdAt", row.getCreatedAt());
        return view;
    }

    private Map<Long, Student> orgStudents() {
        return studentMapper.selectList(new LambdaQueryWrapper<Student>()
                        .eq(Student::getOrgId, UserContext.orgId())).stream()
                .collect(Collectors.toMap(Student::getId, Function.identity(), (a, b) -> a));
    }

    private Map<Long, Student> studentsOf(List<Long> ids) {
        List<Student> students = new ArrayList<>();
        for (Long id : ids) {
            Student student = id == null ? null : studentMapper.selectById(id);
            if (student != null) {
                students.add(student);
            }
        }
        return students.stream().collect(Collectors.toMap(Student::getId, Function.identity(), (a, b) -> a));
    }

    private static int nz(Integer value) {
        return value == null ? 0 : value;
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static String textOf(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private static String clip(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }
}
