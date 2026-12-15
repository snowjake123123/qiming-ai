package com.qiming.ai.job;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.entity.Lead;
import com.qiming.ai.entity.Trial;
import com.qiming.ai.mapper.LeadMapper;
import com.qiming.ai.mapper.TrialMapper;
import com.qiming.ai.service.LeadFollowupService;
import com.qiming.ai.service.TodoService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;

/**
 * 逾期试听自动转爽约：已过试听结束时间仍是 BOOKED 的记录置为 NO_SHOW，
 * 同步把线索跟进任务拉回当天重新邀约，并给负责人生成「试听爽约跟进」待办。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TrialNoShowJob {

    public static final String STATUS_NO_SHOW = "NO_SHOW";
    public static final String TODO_TYPE = "TRIAL_NO_SHOW";

    private final TrialMapper trialMapper;
    private final LeadMapper leadMapper;
    private final TodoService todoService;
    private final LeadFollowupService followupService;

    @EventListener(ApplicationReadyEvent.class)
    public void onStartup() {
        try {
            run();
        } catch (Exception e) {
            log.warn("trial no-show scan on startup failed: {}", e.getMessage());
        }
    }

    @Scheduled(cron = "0 */10 * * * ?")
    public void scheduled() {
        try {
            run();
        } catch (Exception e) {
            log.warn("trial no-show scan failed: {}", e.getMessage());
        }
    }

    public int run() {
        LocalDate today = LocalDate.now();
        List<Trial> trials = trialMapper.selectList(new LambdaQueryWrapper<Trial>()
                .eq(Trial::getStatus, "BOOKED")
                .le(Trial::getTrialDate, today));
        if (trials.isEmpty()) {
            return 0;
        }
        LocalDateTime now = LocalDateTime.now();
        int marked = 0;
        for (Trial trial : trials) {
            if (!isOverdue(trial, now)) {
                continue;
            }
            trial.setStatus(STATUS_NO_SHOW);
            trialMapper.updateById(trial);
            marked++;
            Lead lead = trial.getLeadId() == null ? null : leadMapper.selectById(trial.getLeadId());
            if (lead != null) {
                followupService.onTrialCanceled(lead);
                lead.setUpdatedAt(LocalDateTime.now());
                leadMapper.updateById(lead);
            }
            Long assignee = lead != null && lead.getOwnerId() != null
                    ? lead.getOwnerId() : trial.getCreatedBy();
            todoService.createIfAbsent(trial.getOrgId(), trial.getCampusId(), TODO_TYPE,
                    "试听爽约跟进：" + trial.getChildName(),
                    "试听 " + trial.getTrialDate() + " " + trial.getStartTime() + "-" + trial.getEndTime()
                            + " 已超时未到店，系统已标记爽约，请当天重新邀约或改期。",
                    "TRIAL", trial.getId(), assignee, LocalDateTime.now().plusDays(1));
        }
        if (marked > 0) {
            log.info("overdue trials marked NO_SHOW: {}", marked);
        }
        return marked;
    }

    /**
     * 只有试听结束时间已过才算爽约；当天未到结束时间不提前标记
     */
    private boolean isOverdue(Trial trial, LocalDateTime now) {
        if (trial.getTrialDate() == null) {
            return false;
        }
        if (trial.getTrialDate().isBefore(now.toLocalDate())) {
            return true;
        }
        LocalTime end = parseTime(trial.getEndTime(), LocalTime.of(23, 59));
        return now.isAfter(LocalDateTime.of(trial.getTrialDate(), end));
    }

    private LocalTime parseTime(String raw, LocalTime fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            String text = raw.trim();
            if (text.length() > 5) {
                text = text.substring(0, 5);
            }
            return LocalTime.parse(text);
        } catch (Exception e) {
            return fallback;
        }
    }
}
