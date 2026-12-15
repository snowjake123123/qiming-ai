package com.qiming.ai.job;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.entity.Attendance;
import com.qiming.ai.entity.Lesson;
import com.qiming.ai.mapper.AttendanceMapper;
import com.qiming.ai.mapper.LessonMapper;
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
import java.util.Objects;

/**
 * 课次状态推进：把「过了上课时间仍是 PLANNED」的课次按时间推进到
 * 进行中 / 待点名 / 已结束未点名，并在超时未点名时给任课老师生成待办。
 *
 * 状态机：
 * PLANNED（待上课） --到开始时间--> ONGOING（进行中）
 *   --到结束时间且未点名--> PENDING_ROLLCALL（待点名）
 *   --超过宽限期仍未点名--> MISSED（已结束未点名，标红 + 待办）
 *   --老师完成点名并结课--> FINISHED
 * 已点名但未结课的课次保持 ONGOING，不自动结课（结课会扣课时，必须由老师确认）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class LessonStatusJob {

    public static final String STATUS_ONGOING = "ONGOING";
    public static final String STATUS_PENDING_ROLLCALL = "PENDING_ROLLCALL";
    public static final String STATUS_MISSED = "MISSED";
    /** 已点名但老师迟迟没点「结束课程」：超过 24 小时不再停留在进行中 */
    public static final String STATUS_PENDING_FINISH = "PENDING_FINISH";
    public static final String TODO_TYPE = "LESSON_ROLLCALL_MISSED";
    public static final String TODO_FINISH_TYPE = "LESSON_FINISH_PENDING";
    /** 下课后给老师的点名宽限期（分钟） */
    private static final int ROLLCALL_GRACE_MINUTES = 30;
    /** 已点名未结课的兜底时限：超过后转为「已点名待结课」并生成待办 */
    private static final int FINISH_GRACE_HOURS = 24;

    private final LessonMapper lessonMapper;
    private final AttendanceMapper attendanceMapper;
    private final TodoService todoService;

    @EventListener(ApplicationReadyEvent.class)
    public void onStartup() {
        try {
            advance();
        } catch (Exception e) {
            log.warn("lesson status advance on startup failed: {}", e.getMessage());
        }
    }

    @Scheduled(cron = "0 */5 * * * ?")
    public void scheduled() {
        try {
            advance();
        } catch (Exception e) {
            log.warn("lesson status advance failed: {}", e.getMessage());
        }
    }

    /**
     * 扫描今天及以前所有未结课课次：只按「今天/昨天」扫描会让历史课次一直停在待上课，
     * 现在已经过点的课次必须继续推进到进行中 / 待点名 / 已结束未点名
     */
    public int advance() {
        LocalDate today = LocalDate.now();
        List<Lesson> lessons = lessonMapper.selectList(new LambdaQueryWrapper<Lesson>()
                .le(Lesson::getLessonDate, today)
                .in(Lesson::getStatus, List.of("PLANNED", STATUS_ONGOING, STATUS_PENDING_ROLLCALL,
                        STATUS_MISSED, STATUS_PENDING_FINISH)));
        if (lessons.isEmpty()) {
            return 0;
        }
        LocalDateTime now = LocalDateTime.now();
        int changed = 0;
        for (Lesson lesson : lessons) {
            String previous = lesson.getStatus();
            String next = nextStatus(lesson, now);
            if (next == null || Objects.equals(next, lesson.getStatus())) {
                continue;
            }
            lesson.setStatus(next);
            lessonMapper.updateById(lesson);
            changed++;
            if (STATUS_MISSED.equals(next)) {
                createMissedTodo(lesson);
            } else if (STATUS_PENDING_FINISH.equals(next)) {
                createFinishTodo(lesson);
            }
            if (STATUS_MISSED.equals(previous) && STATUS_ONGOING.equals(next)) {
                // 补点名后从「已结束未点名」恢复：关闭未点名待办，避免遗留红标
                todoService.closePendingByRef(lesson.getOrgId(), TODO_TYPE, "LESSON", lesson.getId(), null);
            }
        }
        if (changed > 0) {
            log.info("lesson status advanced: {}", changed);
        }
        return changed;
    }

    /**
     * 按课次日期 + 起止时间计算应处状态；时间缺失或格式异常时不动，避免误标
     */
    private String nextStatus(Lesson lesson, LocalDateTime now) {
        if (lesson.getLessonDate() == null || lesson.getStartTime() == null || lesson.getEndTime() == null) {
            return null;
        }
        LocalTime start = parseTime(lesson.getStartTime());
        LocalTime end = parseTime(lesson.getEndTime());
        if (start == null || end == null) {
            return null;
        }
        LocalDateTime startAt = LocalDateTime.of(lesson.getLessonDate(), start);
        LocalDateTime endAt = LocalDateTime.of(lesson.getLessonDate(), end);
        if (now.isBefore(startAt)) {
            return "PLANNED";
        }
        boolean rolledCall = hasAttendance(lesson.getId());
        if (now.isBefore(endAt)) {
            return STATUS_ONGOING;
        }
        // 已点名但老师还没点「结束课程」：当天保持进行中可继续补点；
        // 超过兜底时限不再永久停在 ONGOING，转为「已点名待结课」并提醒老师结课
        if (rolledCall) {
            return now.isAfter(endAt.plusHours(FINISH_GRACE_HOURS))
                    ? STATUS_PENDING_FINISH : STATUS_ONGOING;
        }
        if (now.isBefore(endAt.plusMinutes(ROLLCALL_GRACE_MINUTES))) {
            return STATUS_PENDING_ROLLCALL;
        }
        return STATUS_MISSED;
    }

    private boolean hasAttendance(Long lessonId) {
        if (lessonId == null) {
            return false;
        }
        Long count = attendanceMapper.selectCount(new LambdaQueryWrapper<Attendance>()
                .eq(Attendance::getLessonId, lessonId));
        return count != null && count > 0;
    }

    /**
     * 超时未点名待办：同课次只生成一条，老师处理后由待办中心关闭
     */
    private void createMissedTodo(Lesson lesson) {
        if (lesson.getTeacherId() == null) {
            return;
        }
        String timeText = lesson.getLessonDate() + " " + lesson.getStartTime() + "-" + lesson.getEndTime();
        todoService.createIfAbsent(lesson.getOrgId(), lesson.getCampusId(), TODO_TYPE,
                "课次未点名：" + timeText,
                "课次 " + timeText + " 已结束但还没有点名，家长端会显示「已结束未点名」，请尽快补点名并结课。",
                "LESSON", lesson.getId(), lesson.getTeacherId(), LocalDateTime.now().plusDays(1));
    }

    /**
     * 已点名未结课待办：提醒老师尽快结课，同课次只保留一条
     */
    private void createFinishTodo(Lesson lesson) {
        if (lesson.getTeacherId() == null) {
            return;
        }
        String timeText = lesson.getLessonDate() + " " + lesson.getStartTime() + "-" + lesson.getEndTime();
        todoService.createIfAbsent(lesson.getOrgId(), lesson.getCampusId(), TODO_FINISH_TYPE,
                "课次待结课：" + timeText,
                "课次 " + timeText + " 已点名但还没有点「结束课程」，请尽快结课，否则课时与课酬都停在未结状态。",
                "LESSON", lesson.getId(), lesson.getTeacherId(), LocalDateTime.now().plusDays(1));
    }

    private LocalTime parseTime(String raw) {
        try {
            String text = raw.trim();
            if (text.length() >= 5) {
                text = text.substring(0, 5);
            }
            return LocalTime.parse(text);
        } catch (Exception e) {
            return null;
        }
    }
}
