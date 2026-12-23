package com.qiming.ai.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qiming.ai.ai.AiService;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.Checkin;
import com.qiming.ai.entity.Course;
import com.qiming.ai.entity.EduClass;
import com.qiming.ai.entity.Org;
import com.qiming.ai.entity.Student;
import com.qiming.ai.mapper.CheckinMapper;
import com.qiming.ai.mapper.CourseMapper;
import com.qiming.ai.mapper.EduClassMapper;
import com.qiming.ai.mapper.OrgMapper;
import com.qiming.ai.mapper.StudentMapper;
import com.qiming.ai.service.AsrService;
import com.qiming.ai.service.GrowthService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@Slf4j
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class CheckinController {

    private final CheckinMapper checkinMapper;
    private final StudentMapper studentMapper;
    private final EduClassMapper classMapper;
    private final CourseMapper courseMapper;
    private final OrgMapper orgMapper;
    private final AiService aiService;
    private final AsrService asrService;
    private final ScopeService scopeService;
    private final GrowthService growthService;
    private final com.qiming.ai.service.PointsService pointsService;
    private final com.qiming.ai.service.AiQuotaService quotaService;
    private final ObjectMapper objectMapper;

    @GetMapping("/checkins")
    public Result<List<Map<String, Object>>> list(@RequestParam(required = false) String date,
                                                  @RequestParam(required = false) Long studentId,
                                                  @RequestParam(required = false) Boolean pendingOnly) {
        LocalDate day = parseDay(date, LocalDate.now());
        LambdaQueryWrapper<Checkin> query = new LambdaQueryWrapper<Checkin>()
                .eq(Checkin::getOrgId, UserContext.orgId())
                .orderByDesc(Checkin::getId);
        if (Boolean.TRUE.equals(pendingOnly)) {
            query.eq(Checkin::getCommentStatus, "PENDING").last("limit 50");
        } else {
            query.eq(Checkin::getCheckinDate, day);
        }
        if (studentId != null) {
            query.eq(Checkin::getStudentId, studentId);
        }
        List<Long> visible = scopeService.visibleStudentIds();
        if (visible != null) {
            if (visible.isEmpty()) {
                return Result.ok(List.of());
            }
            query.in(Checkin::getStudentId, visible);
        }
        List<Checkin> checkins = checkinMapper.selectList(query);
        Map<Long, Student> students = studentMapper.selectList(new LambdaQueryWrapper<Student>()
                        .eq(Student::getOrgId, UserContext.orgId())).stream()
                .collect(Collectors.toMap(Student::getId, Function.identity()));
        Map<Long, EduClass> classes = classMapper.selectList(new LambdaQueryWrapper<EduClass>()
                        .eq(EduClass::getOrgId, UserContext.orgId())).stream()
                .collect(Collectors.toMap(EduClass::getId, Function.identity()));

        List<Map<String, Object>> items = checkins.stream().map(c -> {
            Student student = students.get(c.getStudentId());
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("id", c.getId());
            view.put("studentId", c.getStudentId());
            view.put("studentName", student == null ? "学员" : student.getName());
            view.put("className", student == null || student.getClassId() == null || classes.get(student.getClassId()) == null
                    ? "" : classes.get(student.getClassId()).getName());
            view.put("avatarColor", student == null ? "#17524A" : student.getAvatarColor());
            view.put("type", c.getType());
            view.put("mode", c.getMode());
            view.put("quizId", c.getQuizId());
            view.put("quizTitle", c.getQuizTitle());
            view.put("durationSec", c.getDurationSec());
            view.put("speakCount", c.getSpeakCount());
            view.put("score", c.getScore());
            view.put("errorWords", c.getErrorWords());
            view.put("audioKey", c.getAudioKey());
            view.put("imageKey", c.getImageKey());
            view.put("teacherScore", c.getTeacherScore());
            view.put("scoreEstimated", c.getScoreEstimated());
            view.put("aiComment", c.getAiComment());
            view.put("commentStatus", c.getCommentStatus());
            view.put("teacherComment", c.getTeacherComment());
            view.put("transcript", c.getTranscript());
            view.put("expectedText", c.getExpectedText());
            view.put("asrStatus", c.getAsrStatus());
            view.put("shareToken", c.getShareToken());
            // 待点评列表跨日期，前端必须拿到真实打卡日期与创建时间，
            // 不能再靠「今天」兜底，否则 12-11 的打卡也会显示成今天
            view.put("checkinDate", c.getCheckinDate());
            view.put("createdAt", c.getCreatedAt());
            // 互动测验类打卡没有录音，点评时要把孩子每道题的真实作答带出来
            if ("QUIZ".equals(c.getMode())) {
                List<Map<String, Object>> answers = answerDetails(c);
                if (!answers.isEmpty()) {
                    view.put("answerDetails", answers);
                }
            }
            return view;
        }).toList();
        return Result.ok(items);
    }

    /**
     * 把打卡里存的题目与作答逐题配对：quizJson 是下发时去掉答案的题目，answersJson 是孩子提交的答案
     */
    private List<Map<String, Object>> answerDetails(Checkin checkin) {
        List<Map<String, Object>> questions = readJsonList(checkin.getQuizJson());
        List<String> answers = readJsonStrings(checkin.getAnswersJson());
        List<Map<String, Object>> details = new ArrayList<>();
        for (int i = 0; i < questions.size(); i++) {
            Map<String, Object> question = questions.get(i);
            String title = firstText(question, "sentence", "question", "task", "word");
            if (title.isEmpty()) {
                title = firstText(question, "hint");
            }
            String answer = i < answers.size() ? answers.get(i) : "";
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("index", i + 1);
            item.put("question", title.isEmpty() ? "第 " + (i + 1) + " 题" : title);
            item.put("answer", answer == null || answer.isBlank() ? "未作答" : answer);
            details.add(item);
        }
        return details;
    }

    private String firstText(Map<String, Object> source, String... keys) {
        for (String key : keys) {
            Object value = source.get(key);
            if (value != null && !String.valueOf(value).isBlank()) {
                return String.valueOf(value).trim();
            }
        }
        return "";
    }

    private List<Map<String, Object>> readJsonList(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            Object parsed = objectMapper.readValue(json, Object.class);
            if (!(parsed instanceof List<?> list)) {
                return List.of();
            }
            List<Map<String, Object>> result = new ArrayList<>();
            for (Object item : list) {
                if (item instanceof Map<?, ?> map) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    map.forEach((key, value) -> row.put(String.valueOf(key), value));
                    result.add(row);
                }
            }
            return result;
        } catch (Exception e) {
            log.warn("解析打卡题目失败: {}", e.getMessage());
            return List.of();
        }
    }

    private List<String> readJsonStrings(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            Object parsed = objectMapper.readValue(json, Object.class);
            if (!(parsed instanceof List<?> list)) {
                return List.of();
            }
            List<String> result = new ArrayList<>();
            for (Object item : list) {
                result.add(item == null ? "" : String.valueOf(item));
            }
            return result;
        } catch (Exception e) {
            log.warn("解析打卡作答失败: {}", e.getMessage());
            return List.of();
        }
    }

    public record RecordRequest(Long studentId, String type, Integer durationSec, Integer speakCount,
                                String audioUrl, String imageUrl, String errorWords, Integer teacherScore) {
    }

    @PostMapping("/checkins/record")
    public Result<Map<String, Object>> record(@RequestBody RecordRequest request) {
        if (request.studentId() == null) {
            throw new BizException("缺少学员");
        }
        Student student = studentMapper.selectById(request.studentId());
        if (student == null || !Objects.equals(student.getOrgId(), UserContext.orgId())) {
            throw new BizException("学员不存在");
        }
        if (!scopeService.canAccessStudent(student)) {
            throw new BizException(403, "该学员不在你负责的班级");
        }
        String type = request.type() == null ? "" : request.type().trim().toUpperCase();
        boolean visual = "IMAGE".equals(type) || "VIDEO".equals(type);
        int duration = request.durationSec() == null ? 0 : Math.max(0, request.durationSec());
        if (visual) {
            if (request.imageUrl() == null || request.imageUrl().isBlank()) {
                throw new BizException("请先上传作品图片或练习视频");
            }
        } else {
            type = type.isEmpty() ? "AUDIO" : type;
            if (duration <= 0) {
                throw new BizException("录音时长无效，请重新录制");
            }
            if (request.audioUrl() == null || request.audioUrl().isBlank()) {
                throw new BizException("请先上传打卡录音");
            }
        }
        int speak = visual ? 0
                : request.speakCount() == null ? Math.max(1, duration / 25) : Math.max(1, request.speakCount());

        com.qiming.ai.service.AiQuotaService.Hold asrHold = null;
        if (!visual) {
            // 成本管控：录音识别前先校验功能授权与四级额度并按录音秒数冻结，超额立即拦截（不建打卡、不调 ASR）
            asrHold = quotaService.begin(UserContext.orgId(), UserContext.userId(),
                    "asr_transcribe", duration, "CHECKIN", null);
        }
        Checkin checkin = new Checkin();
        checkin.setOrgId(UserContext.orgId());
        checkin.setStudentId(student.getId());
        checkin.setCheckinDate(LocalDate.now());
        checkin.setType(type);
        checkin.setDurationSec(duration);
        checkin.setSpeakCount(speak);
        checkin.setAudioKey(request.audioUrl());
        checkin.setImageKey(request.imageUrl());
        checkin.setErrorWords(request.errorWords());
        checkin.setCommentStatus("PENDING");
        checkin.setCreatedAt(LocalDateTime.now());
        if (request.teacherScore() != null) {
            checkin.setScore(request.teacherScore());
            checkin.setTeacherScore(request.teacherScore());
            checkin.setScoreEstimated(0);
        } else {
            checkin.setScoreEstimated(1);
        }
        try {
            checkinMapper.insert(checkin);
        } catch (RuntimeException e) {
            if (asrHold != null) {
                quotaService.release(asrHold.id(), "保存打卡记录失败自动退回");
            }
            throw e;
        }
        if (asrHold != null) {
            quotaService.bindBiz(asrHold.id(), checkin.getId());
        }
        String asrMessage = null;
        if (!visual) {
            asrMessage = applyVoiceRecognition(checkin, student, asrHold, duration);
            // 转写结果必须先落库：AI 点评会按 id 重新读取打卡记录
            checkinMapper.updateById(checkin);
        }

        Map<String, Object> ai = aiService.checkinComment(checkin.getId());
        checkin.setAiComment(Objects.toString(ai.get("draft"), ""));
        applyAiScore(checkin, ai);
        checkinMapper.updateById(checkin);
        if (checkin.getScore() != null) {
            growthService.record(checkin.getOrgId(), checkin.getStudentId(),
                    growthService.primaryDimension(subjectCodeOf(student)), checkin.getScore());
        }
        // 打卡完成加积分：按打卡记录 id 幂等，同一条记录重复处理不会重复加分
        try {
            pointsService.earnForCheckin(checkin.getOrgId(), checkin.getStudentId(), checkin.getId());
        } catch (Exception e) {
            log.warn("checkin points failed: {}", e.getMessage());
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("checkin", checkin);
        result.put("ai", ai);
        result.put("asrMessage", asrMessage);
        result.put("transcript", checkin.getTranscript());
        return Result.ok(result);
    }

    /**
     * 语音打卡：先转写，再把转写文本交给 AI 点评；识别失败不阻断提交，但要如实告知
     */
    private String applyVoiceRecognition(Checkin checkin, Student student,
                                         com.qiming.ai.service.AiQuotaService.Hold asrHold, int durationSec) {
        checkin.setExpectedText(aiService.expectedFor(student));
        try {
            String transcript = asrService.transcribeUpload(checkin.getAudioKey());
            if (transcript == null || transcript.isBlank()) {
                checkin.setAsrStatus("FAILED");
                quotaService.release(asrHold == null ? null : asrHold.id(), "未识别到语音内容自动退回");
                return "没有识别到语音内容，请靠近麦克风重新录一遍";
            }
            checkin.setTranscript(transcript);
            checkin.setAsrStatus("DONE");
            quotaService.settle(asrHold == null ? null : asrHold.id(), Math.max(1, durationSec),
                    "asr", 0, 0, "打卡录音识别成功");
            return null;
        } catch (BizException e) {
            checkin.setAsrStatus("FAILED");
            quotaService.release(asrHold == null ? null : asrHold.id(), "录音识别失败自动退回");
            log.warn("checkin asr failed: {}", e.getMessage());
            return e.getMessage();
        }
    }

    private void applyAiScore(Checkin checkin, Map<String, Object> ai) {
        if (checkin.getScore() == null && ai.get("score") instanceof Number number) {
            checkin.setScore(Math.max(0, Math.min(100, number.intValue())));
            checkin.setScoreEstimated(1);
        }
        if ((checkin.getErrorWords() == null || checkin.getErrorWords().isBlank())
                && ai.get("missing") instanceof List<?> list && !list.isEmpty()) {
            checkin.setErrorWords(list.stream().map(String::valueOf).limit(5).collect(Collectors.joining("、")));
        }
    }

    @PutMapping("/checkins/{id}/score")
    public Result<Checkin> score(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        Checkin checkin = checkinMapper.selectById(id);
        if (checkin == null || !Objects.equals(checkin.getOrgId(), UserContext.orgId())) {
            throw new BizException("打卡记录不存在");
        }
        requireScope(checkin);
        Object value = body.get("score");
        if (value == null) {
            throw new BizException("请填写评分");
        }
        int score = Integer.parseInt(String.valueOf(value));
        if (score < 0 || score > 100) {
            throw new BizException("评分需在 0-100 之间");
        }
        checkin.setScore(score);
        checkin.setTeacherScore(score);
        checkin.setScoreEstimated(0);
        checkinMapper.updateById(checkin);
        Student student = studentMapper.selectById(checkin.getStudentId());
        growthService.record(checkin.getOrgId(), checkin.getStudentId(),
                growthService.primaryDimension(subjectCodeOf(student)), score);
        return Result.ok(checkin);
    }

    private LocalDate parseDay(String text, LocalDate fallback) {
        if (text == null || text.isBlank()) {
            return fallback;
        }
        try {
            return LocalDate.parse(text.trim());
        } catch (Exception e) {
            throw new BizException(400, "日期格式不正确，应为 yyyy-MM-dd");
        }
    }

    /**
     * 学员所属学科：班级课程优先，其次机构品类
     */
    private String subjectCodeOf(Student student) {
        if (student == null) {
            return null;
        }
        EduClass clazz = student.getClassId() == null ? null : classMapper.selectById(student.getClassId());
        Course course = clazz == null || clazz.getCourseId() == null
                ? null : courseMapper.selectById(clazz.getCourseId());
        if (course != null && course.getSubject() != null && !course.getSubject().isBlank()) {
            return course.getSubject();
        }
        Org org = orgMapper.selectById(UserContext.orgId());
        return org == null ? null : org.getCategory();
    }

    @PostMapping("/ai/checkin-comment")
    public Result<Map<String, Object>> aiComment(@RequestBody Map<String, Object> body) {
        Long checkinId = body.get("checkinId") == null ? null : Long.valueOf(body.get("checkinId").toString());
        if (checkinId == null) {
            throw new BizException("缺少打卡记录");
        }
        Checkin checkin = checkinMapper.selectById(checkinId);
        if (checkin == null || !Objects.equals(checkin.getOrgId(), UserContext.orgId())) {
            throw new BizException("打卡记录不存在");
        }
        requireScope(checkin);
        Map<String, Object> ai = aiService.checkinComment(checkinId);
        checkin.setAiComment(String.valueOf(ai.get("draft")));
        checkinMapper.updateById(checkin);
        return Result.ok(ai);
    }

    @PutMapping("/checkins/{id}/comment")
    public Result<Checkin> updateComment(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        Checkin checkin = checkinMapper.selectById(id);
        if (checkin == null || !Objects.equals(checkin.getOrgId(), UserContext.orgId())) {
            throw new BizException("打卡记录不存在");
        }
        requireScope(checkin);
        String comment = Objects.toString(body.get("comment"), "").trim();
        if (comment.isEmpty()) {
            throw new BizException("点评不能为空");
        }
        checkin.setTeacherComment(comment);
        checkin.setAiComment(comment);
        // 确认即对家长可见：无论老师是否改过文案，确认后统一置为 CONFIRMED
        checkin.setCommentStatus("CONFIRMED");
        if (checkin.getShareToken() == null || checkin.getShareToken().isBlank()) {
            checkin.setShareToken(UUID.randomUUID().toString().replace("-", ""));
        }
        checkinMapper.updateById(checkin);
        return Result.ok(checkin);
    }

    private void requireScope(Checkin checkin) {
        if (!scopeService.canAccessStudent(studentMapper.selectById(checkin.getStudentId()))) {
            throw new BizException(403, "该学员不在你负责的班级");
        }
    }
}
