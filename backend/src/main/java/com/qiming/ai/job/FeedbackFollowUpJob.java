package com.qiming.ai.job;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.entity.Feedback;
import com.qiming.ai.entity.Student;
import com.qiming.ai.mapper.FeedbackMapper;
import com.qiming.ai.mapper.StudentMapper;
import com.qiming.ai.service.TodoService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 课后反馈闭环：已发送但家长 48 小时没打开、草稿超过 24 小时没发给家长，
 * 都生成老师待办，避免反馈写了却没人看、或者停在草稿里没人发。
 * 同一反馈只对应一条待办（按 refType + refId 判重）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class FeedbackFollowUpJob {

    /** 已发送超过多少小时仍未打开算未读 */
    private static final int UNREAD_HOURS = 48;
    /** 草稿停留超过多少小时提醒发送 */
    private static final int DRAFT_HOURS = 24;

    private final FeedbackMapper feedbackMapper;
    private final StudentMapper studentMapper;
    private final TodoService todoService;

    @EventListener(ApplicationReadyEvent.class)
    public void onStartup() {
        try {
            run();
        } catch (Exception e) {
            log.warn("feedback follow up on startup failed: {}", e.getMessage());
        }
    }

    @Scheduled(cron = "0 15 * * * ?")
    public void scheduled() {
        try {
            run();
        } catch (Exception e) {
            log.warn("feedback follow up job failed: {}", e.getMessage());
        }
    }

    public Map<String, Object> run() {
        LocalDateTime now = LocalDateTime.now();
        // 先收掉历史重复：同一学员同一类型的提醒只保留最新一条
        int deduped = todoService.closeDuplicatePending(List.of("FEEDBACK_UNREAD", "FEEDBACK_UNSENT"));
        int unread = remindUnread(now);
        int drafts = remindUnsent(now);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("deduped", deduped);
        result.put("unread", unread);
        result.put("drafts", drafts);
        if (unread > 0 || drafts > 0) {
            log.info("feedback follow up: unread {}, drafts {}", unread, drafts);
        }
        return result;
    }

    /**
     * 已发送且超过 48 小时未读：提醒老师换渠道联系家长
     */
    private int remindUnread(LocalDateTime now) {
        List<Feedback> feedbacks = feedbackMapper.selectList(new LambdaQueryWrapper<Feedback>()
                .eq(Feedback::getStatus, "SENT")
                .isNull(Feedback::getViewedAt)
                .isNotNull(Feedback::getSentAt)
                .le(Feedback::getSentAt, now.minusHours(UNREAD_HOURS))
                .orderByAsc(Feedback::getId)
                .last("limit 100"));
        int count = 0;
        for (Feedback feedback : feedbacks) {
            Student student = feedback.getStudentId() == null ? null : studentMapper.selectById(feedback.getStudentId());
            createTodo(feedback, student, "FEEDBACK_UNREAD", "反馈未被查看：" + nameOf(student),
                    "这条课后反馈已发送超过 " + UNREAD_HOURS + " 小时，家长还没有打开查看链接，"
                            + "建议微信或电话提醒家长查看。");
            count++;
        }
        return count;
    }

    /**
     * 草稿超过 24 小时还没发送：提醒老师补发，避免反馈烂在草稿里
     */
    private int remindUnsent(LocalDateTime now) {
        List<Feedback> feedbacks = feedbackMapper.selectList(new LambdaQueryWrapper<Feedback>()
                .eq(Feedback::getStatus, "DRAFT")
                .isNotNull(Feedback::getCreatedAt)
                .le(Feedback::getCreatedAt, now.minusHours(DRAFT_HOURS))
                .orderByAsc(Feedback::getId)
                .last("limit 100"));
        int count = 0;
        for (Feedback feedback : feedbacks) {
            Student student = feedback.getStudentId() == null ? null : studentMapper.selectById(feedback.getStudentId());
            createTodo(feedback, student, "FEEDBACK_UNSENT", "反馈待发送：" + nameOf(student),
                    "这条课后反馈还是草稿，已经超过 " + DRAFT_HOURS + " 小时没有发给家长，请确认内容后发送。");
            count++;
        }
        return count;
    }

    private void createTodo(Feedback feedback, Student student, String type, String title, String content) {
        try {
            // 同一学员同一类型的提醒只保留一条：多条未读反馈不再各生成一条同名待办
            Long assignee = feedback.getTeacherId();
            // 没有责任老师的反馈会落到校长/管理员可见的未指派池：标题与文案明确标注，
            // 避免与老师侧的同一学员提醒看起来像重复待办
            String finalTitle = assignee == null ? title + "（未指派老师）" : title;
            String finalContent = assignee == null
                    ? "这条反馈没有指定责任老师，请校长先指派跟进人。" + content
                    : content;
            if (todoService.hasPendingByTitle(feedback.getOrgId(), type, finalTitle, assignee)) {
                return;
            }
            todoService.createIfAbsent(feedback.getOrgId(), student == null ? null : student.getCampusId(),
                    type, finalTitle, finalContent, "FEEDBACK", feedback.getId(), assignee,
                    LocalDateTime.now().plusDays(1));
        } catch (Exception e) {
            log.warn("feedback todo create failed id={}, type={}, reason={}",
                    feedback.getId(), type, e.getMessage());
        }
    }

    private String nameOf(Student student) {
        return student == null || student.getName() == null || student.getName().isBlank()
                ? "学员" : student.getName();
    }
}
