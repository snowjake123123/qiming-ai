package com.qiming.ai.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.qiming.ai.ai.AiService;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.Feedback;
import com.qiming.ai.entity.Student;
import com.qiming.ai.mapper.FeedbackMapper;
import com.qiming.ai.mapper.StudentMapper;
import com.qiming.ai.service.NotificationService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class FeedbackController {

    private final FeedbackMapper feedbackMapper;
    private final StudentMapper studentMapper;
    private final AiService aiService;
    private final ScopeService scopeService;
    private final NotificationService notificationService;
    private final com.qiming.ai.service.TodoService todoService;

    @GetMapping("/feedbacks")
    public Result<List<Map<String, Object>>> list(@RequestParam(required = false) String date,
                                                   @RequestParam(required = false) Long studentId) {
        LambdaQueryWrapper<Feedback> query = new LambdaQueryWrapper<Feedback>()
                .eq(Feedback::getOrgId, UserContext.orgId());
        if (date != null && !date.isBlank()) {
            query.eq(Feedback::getFeedbackDate, LocalDate.parse(date));
        }
        if (studentId != null) {
            query.eq(Feedback::getStudentId, studentId);
        }
        List<Long> visible = scopeService.visibleStudentIds();
        if (visible != null) {
            if (visible.isEmpty()) {
                return Result.ok(List.of());
            }
            query.in(Feedback::getStudentId, visible);
        }
        query.orderByDesc(Feedback::getId);
        List<Feedback> feedbacks = feedbackMapper.selectList(query);
        Map<Long, Student> students = studentMapper.selectList(new LambdaQueryWrapper<Student>()
                        .eq(Student::getOrgId, UserContext.orgId())).stream()
                .collect(Collectors.toMap(Student::getId, Function.identity()));
        return Result.ok(feedbacks.stream().map(f -> view(f, students.get(f.getStudentId()))).toList());
    }

    public record DraftRequest(Long studentId, Long lessonId, String note, String length) {
    }

    @PostMapping("/ai/feedback-draft")
    public Result<Map<String, Object>> draft(@RequestBody DraftRequest request) {
        if (request.studentId() == null) {
            throw new BizException("缺少学员");
        }
        return Result.ok(aiService.feedbackDraft(request.studentId(), request.lessonId(),
                request.note(), request.length()));
    }

    @PostMapping("/ai/parent-reply")
    public Result<Map<String, Object>> parentReply(@RequestBody Map<String, Object> body) {
        Long studentId = body.get("studentId") == null ? null : Long.valueOf(body.get("studentId").toString());
        if (studentId == null) {
            throw new BizException("缺少学员");
        }
        return Result.ok(aiService.parentReply(studentId,
                Objects.toString(body.get("parentText"), ""),
                Objects.toString(body.get("scene"), "家长沟通")));
    }

    @PostMapping("/feedbacks")
    public Result<Feedback> save(@RequestBody Map<String, Object> body) {
        Long studentId = body.get("studentId") == null ? null : Long.valueOf(body.get("studentId").toString());
        if (studentId == null) {
            throw new BizException("缺少学员");
        }
        Student student = studentMapper.selectById(studentId);
        if (student == null || !Objects.equals(student.getOrgId(), UserContext.orgId())) {
            throw new BizException("学员不存在");
        }
        if (!scopeService.canAccessStudent(student)) {
            throw new BizException(403, "该学员不在你负责的班级");
        }
        Feedback feedback = new Feedback();
        feedback.setOrgId(UserContext.orgId());
        feedback.setStudentId(studentId);
        feedback.setLessonId(body.get("lessonId") == null ? null : Long.valueOf(body.get("lessonId").toString()));
        feedback.setFeedbackDate(LocalDate.now());
        feedback.setTeacherId(UserContext.userId());
        feedback.setRawNote(Objects.toString(body.get("rawNote"), null));
        feedback.setDraftShort(Objects.toString(body.get("draftShort"), null));
        feedback.setDraftLong(Objects.toString(body.get("draftLong"), null));
        feedback.setEvidences(Objects.toString(body.get("evidences"), null));
        // 简短版与详细版至少都有一份内容，避免家长端/列表出现空白
        String content = firstContent(feedback.getDraftShort(), feedback.getDraftLong(), feedback.getRawNote());
        if (content != null) {
            if (isBlank(feedback.getDraftShort())) {
                feedback.setDraftShort(content);
            }
            if (isBlank(feedback.getDraftLong())) {
                feedback.setDraftLong(content);
            }
        }
        // 同一学员同一天同一课次只保留一条反馈：重复点击保存时更新原记录，不再插入新行
        Feedback existing = findSameDayFeedback(feedback.getOrgId(), studentId,
                feedback.getLessonId(), feedback.getFeedbackDate());
        if (existing != null) {
            feedbackMapper.update(null, new LambdaUpdateWrapper<Feedback>()
                    .eq(Feedback::getId, existing.getId())
                    .set(Feedback::getDraftShort, feedback.getDraftShort())
                    .set(Feedback::getDraftLong, feedback.getDraftLong())
                    .set(Feedback::getRawNote, feedback.getRawNote())
                    .set(Feedback::getEvidences, feedback.getEvidences())
                    .set(Feedback::getTeacherId, feedback.getTeacherId()));
            existing.setDraftShort(feedback.getDraftShort());
            existing.setDraftLong(feedback.getDraftLong());
            existing.setRawNote(feedback.getRawNote());
            existing.setEvidences(feedback.getEvidences());
            return Result.ok(existing);
        }
        feedback.setStatus("DRAFT");
        feedback.setCreatedAt(LocalDateTime.now());
        feedbackMapper.insert(feedback);
        return Result.ok(feedback);
    }

    /**
     * 查同一学员同一天同一课次已有的反馈（撤回的不算），用于发送 / 保存时判重
     */
    private Feedback findSameDayFeedback(Long orgId, Long studentId, Long lessonId, LocalDate date) {
        LambdaQueryWrapper<Feedback> query = new LambdaQueryWrapper<Feedback>()
                .eq(Feedback::getOrgId, orgId)
                .eq(Feedback::getStudentId, studentId)
                .eq(Feedback::getFeedbackDate, date)
                .ne(Feedback::getStatus, "RECALLED")
                .orderByDesc(Feedback::getId)
                .last("limit 1");
        if (lessonId == null) {
            query.isNull(Feedback::getLessonId);
        } else {
            query.eq(Feedback::getLessonId, lessonId);
        }
        return feedbackMapper.selectOne(query);
    }

    @PutMapping("/feedbacks/{id}")
    public Result<Feedback> update(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        Feedback feedback = requireFeedback(id);
        if (body.get("draftShort") != null) feedback.setDraftShort(Objects.toString(body.get("draftShort")));
        if (body.get("draftLong") != null) feedback.setDraftLong(Objects.toString(body.get("draftLong")));
        if (body.get("rawNote") != null) feedback.setRawNote(Objects.toString(body.get("rawNote")));

        String status = Objects.toString(body.get("status"), null);
        if (status == null) {
            status = feedback.getStatus();
        }
        String content = firstContent(feedback.getDraftShort(), feedback.getDraftLong(), feedback.getRawNote());
        if ("SENT".equals(status)) {
            if (content == null) {
                throw new BizException("反馈内容为空，请先生成或填写内容再发送");
            }
            if (isBlank(feedback.getDraftShort())) feedback.setDraftShort(content);
            if (isBlank(feedback.getDraftLong())) feedback.setDraftLong(content);
        }
        boolean becameSent = "SENT".equals(status) && !"SENT".equals(feedback.getStatus());
        if (becameSent) {
            // 同一学员同一天同一课次只允许一条已发送反馈：已经发过就更新原记录，不再新增一条重复反馈
            Feedback sent = findSameDayFeedback(feedback.getOrgId(), feedback.getStudentId(),
                    feedback.getLessonId(), feedback.getFeedbackDate());
            if (sent != null && !Objects.equals(sent.getId(), id) && "SENT".equals(sent.getStatus())) {
                if (isBlank(sent.getShareToken())) {
                    sent.setShareToken(UUID.randomUUID().toString().replace("-", ""));
                }
                LocalDateTime sentAt = LocalDateTime.now();
                feedbackMapper.update(null, new LambdaUpdateWrapper<Feedback>()
                        .eq(Feedback::getId, sent.getId())
                        .set(Feedback::getDraftShort, feedback.getDraftShort())
                        .set(Feedback::getDraftLong, feedback.getDraftLong())
                        .set(Feedback::getRawNote, feedback.getRawNote())
                        .set(Feedback::getSentAt, sentAt)
                        .set(Feedback::getShareToken, sent.getShareToken()));
                // 重复的这条直接删掉，避免列表里同一天同课次出现两条已发送反馈
                feedbackMapper.deleteById(id);
                sent.setDraftShort(feedback.getDraftShort());
                sent.setDraftLong(feedback.getDraftLong());
                sent.setRawNote(feedback.getRawNote());
                sent.setSentAt(sentAt);
                // 内容只是并回原记录，家长侧不重复推送通知
                return Result.ok(sent);
            }
        }
        feedback.setStatus(status);
        if (becameSent) {
            String brief = feedback.getDraftShort() == null || feedback.getDraftShort().isBlank()
                    ? "点击查看本次课的学习反馈"
                    : (feedback.getDraftShort().length() > 200
                    ? feedback.getDraftShort().substring(0, 200) : feedback.getDraftShort());
            notificationService.notifyStudent(feedback.getOrgId(), feedback.getStudentId(), "FEEDBACK",
                    "老师发来课后反馈", brief, "FEEDBACK", feedback.getId());
        }
        if ("SENT".equals(status)) {
            feedback.setSentAt(LocalDateTime.now());
            if (isBlank(feedback.getShareToken())) {
                feedback.setShareToken(UUID.randomUUID().toString().replace("-", ""));
            }
        } else {
            // 撤回或退回草稿：旧链接立即失效
            feedback.setSentAt(null);
            feedback.setShareToken(null);
        }
        feedbackMapper.update(null, new LambdaUpdateWrapper<Feedback>()
                .eq(Feedback::getId, id)
                .set(Feedback::getDraftShort, feedback.getDraftShort())
                .set(Feedback::getDraftLong, feedback.getDraftLong())
                .set(Feedback::getRawNote, feedback.getRawNote())
                .set(Feedback::getStatus, feedback.getStatus())
                .set(Feedback::getSentAt, feedback.getSentAt())
                .set(Feedback::getShareToken, feedback.getShareToken()));
        if ("SENT".equals(status)) {
            // 已经发给家长：「反馈待发送」待办自动完成
            todoService.closePendingByRef(feedback.getOrgId(), "FEEDBACK_UNSENT",
                    "FEEDBACK", id, UserContext.userId());
        }
        return Result.ok(feedback);
    }

    /**
     * 撤回已发送的反馈：家长链接立即失效，记录回到草稿，可修改后重新发送
     */
    @PostMapping("/feedbacks/{id}/recall")
    public Result<Feedback> recall(@PathVariable Long id) {
        Feedback feedback = requireFeedback(id);
        if (!"SENT".equals(feedback.getStatus())) {
            throw new BizException("这条反馈还没有发送，不需要撤回");
        }
        feedbackMapper.update(null, new LambdaUpdateWrapper<Feedback>()
                .eq(Feedback::getId, id)
                .set(Feedback::getStatus, "RECALLED")
                .set(Feedback::getSentAt, null)
                .set(Feedback::getShareToken, null));
        feedback.setStatus("RECALLED");
        feedback.setSentAt(null);
        feedback.setShareToken(null);
        return Result.ok(feedback);
    }

    private Feedback requireFeedback(Long id) {
        Feedback feedback = feedbackMapper.selectById(id);
        if (feedback == null || !Objects.equals(feedback.getOrgId(), UserContext.orgId())) {
            throw new BizException("反馈不存在");
        }
        if (!scopeService.canAccessStudent(studentMapper.selectById(feedback.getStudentId()))) {
            throw new BizException(403, "该学员不在你负责的班级");
        }
        return feedback;
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private String firstContent(String... values) {
        for (String value : values) {
            if (!isBlank(value)) {
                return value;
            }
        }
        return null;
    }

    private Map<String, Object> view(Feedback f, Student student) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", f.getId());
        view.put("studentId", f.getStudentId());
        view.put("studentName", student == null ? "学员" : student.getName());
        view.put("avatarColor", student == null ? "#17524A" : student.getAvatarColor());
        view.put("feedbackDate", f.getFeedbackDate());
        view.put("rawNote", f.getRawNote());
        view.put("draftShort", f.getDraftShort());
        view.put("draftLong", f.getDraftLong());
        view.put("evidences", f.getEvidences());
        view.put("status", f.getStatus());
        view.put("sentAt", f.getSentAt());
        view.put("shareToken", f.getShareToken());
        // 已读 = 家长至少打开过一次分享链接
        view.put("viewed", f.getViewedAt() != null);
        view.put("viewedAt", f.getViewedAt());
        return view;
    }
}
