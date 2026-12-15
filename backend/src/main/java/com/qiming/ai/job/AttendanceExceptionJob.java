package com.qiming.ai.job;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.entity.Attendance;
import com.qiming.ai.entity.Lesson;
import com.qiming.ai.entity.LeaveRequest;
import com.qiming.ai.entity.Student;
import com.qiming.ai.mapper.AttendanceMapper;
import com.qiming.ai.mapper.LeaveRequestMapper;
import com.qiming.ai.mapper.LessonMapper;
import com.qiming.ai.mapper.StudentMapper;
import com.qiming.ai.service.SettingService;
import com.qiming.ai.service.TodoService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 异常考勤提醒：每晚扫当天考勤，把「缺勤且未请假」与「迟到超过机构容差」的记录生成老师待办。
 * 同一学员同一天的同一类异常只生成一条待办（按学员 + 日期 + ABSENT/LATE 稳定业务键判重），
 * 定时任务重跑、手动补跑以及当天多条考勤都不会重复堆记录。
 * 容差分钟数、缺勤提醒开关、每日扫描时间都在「系统设置 - 考勤规则」里配置。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AttendanceExceptionJob {

    private final LessonMapper lessonMapper;
    private final AttendanceMapper attendanceMapper;
    private final StudentMapper studentMapper;
    private final LeaveRequestMapper leaveMapper;
    private final SettingService settingService;
    private final TodoService todoService;

    /** 每个机构当天是否已经扫过：定时任务每 10 分钟醒一次，只有过了机构配置的扫描时间才真正跑 */
    private final Map<Long, LocalDate> scannedDay = new ConcurrentHashMap<>();

    /**
     * 每 10 分钟检查一次：机构配置的扫描时间（默认 20:30）到了就扫当天考勤，
     * 同一天同一机构只扫一次；服务重启或错过时间点时，第一个满足条件的检查会补扫。
     */
    @Scheduled(cron = "0 */10 * * * ?")
    public void scheduled() {
        LocalDate day = LocalDate.now();
        LocalTime now = LocalTime.now();
        for (Long orgId : orgIdsWithLessons(day)) {
            if (now.isBefore(scanTimeOf(orgId)) || day.equals(scannedDay.get(orgId))) {
                continue;
            }
            try {
                scan(orgId, day);
                scannedDay.put(orgId, day);
            } catch (Exception e) {
                log.warn("attendance exception scan failed org={}, reason={}", orgId, e.getMessage());
            }
        }
    }

    /**
     * 手动补跑：只扫指定机构，返回扫描课次数 / 异常数 / 新建待办数
     */
    public Map<String, Object> scan(LocalDate day) {
        return scan(null, day);
    }

    /**
     * 扫某一天（orgId 为空表示全机构）的考勤异常，并给老师生成待办
     */
    public Map<String, Object> scan(Long orgId, LocalDate day) {
        LocalDate target = day == null ? LocalDate.now() : day;
        LambdaQueryWrapper<Lesson> lessonQuery = new LambdaQueryWrapper<Lesson>()
                .isNotNull(Lesson::getOrgId)
                .eq(Lesson::getLessonDate, target);
        if (orgId != null) {
            lessonQuery.eq(Lesson::getOrgId, orgId);
        }
        List<Lesson> lessons = lessonMapper.selectList(lessonQuery
                .orderByAsc(Lesson::getId)
                .last("limit 1000"));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("date", target.toString());
        result.put("lessons", lessons.size());
        if (lessons.isEmpty()) {
            result.put("absent", 0);
            result.put("late", 0);
            result.put("exceptions", 0);
            result.put("todo", 0);
            return result;
        }
        Map<Long, Lesson> lessonMap = new LinkedHashMap<>();
        lessons.forEach(lesson -> lessonMap.put(lesson.getId(), lesson));
        List<Attendance> records = attendanceMapper.selectList(new LambdaQueryWrapper<Attendance>()
                .in(Attendance::getLessonId, lessonMap.keySet())
                .in(Attendance::getStatus, List.of("ABSENT", "LATE"))
                .orderByAsc(Attendance::getId));
        // 机构级规则在本次扫描内缓存，避免每条考勤都查一次设置
        Map<Long, Integer> toleranceCache = new HashMap<>();
        Map<Long, Boolean> absentNoticeCache = new HashMap<>();
        int absent = 0;
        int late = 0;
        int todoCreated = 0;
        // 同一学员同一天同一异常类型只出一条待办，先在本次扫描内去重
        Set<String> handled = new LinkedHashSet<>();
        for (Attendance record : records) {
            Lesson lesson = lessonMap.get(record.getLessonId());
            if (lesson == null || lesson.getOrgId() == null) {
                continue;
            }
            Student student = record.getStudentId() == null ? null : studentMapper.selectById(record.getStudentId());
            if (student == null || !Objects.equals(student.getOrgId(), lesson.getOrgId())) {
                continue;
            }
            String issue;
            String issueType;
            if ("ABSENT".equals(record.getStatus())) {
                // 机构关掉「缺勤未请假提醒」后只跳过这一类，不影响迟到异常
                if (!absentNoticeCache.computeIfAbsent(lesson.getOrgId(), settingService::attendanceAbsentNoticeEnabled)) {
                    continue;
                }
                if (hasLeave(lesson.getOrgId(), student.getId(), target)) {
                    continue;
                }
                absent++;
                issueType = "缺勤未请假";
                issue = "课次 " + timeRange(lesson) + " 未到校且没有请假记录";
            } else {
                int minutes = lateMinutesOf(record, lesson);
                int tolerance = toleranceCache.computeIfAbsent(lesson.getOrgId(),
                        settingService::attendanceLateToleranceMinutes);
                if (minutes <= tolerance) {
                    continue;
                }
                late++;
                issueType = "迟到 " + minutes + " 分钟";
                issue = "课次 " + timeRange(lesson) + " 迟到 " + minutes + " 分钟，超过容差 " + tolerance + " 分钟";
            }
            String exceptionType = "ABSENT".equals(record.getStatus()) ? "ABSENT" : "LATE";
            String key = student.getId() + "#" + target + "#" + exceptionType;
            if (!handled.add(key)) {
                continue;
            }
            // sys_todo.ref_id 是 BIGINT：refId 固定学员，日期与异常类型放 refType 组成稳定键。
            // 不再使用考勤记录 id，避免同一学员当天多条课次 / 多次扫描生成多条待办。
            String todoRefType = "ATTENDANCE:" + target + ":" + exceptionType;
            try {
                String titleType = "ABSENT".equals(exceptionType) ? "缺勤" : "迟到";
                todoService.createIfAbsent(lesson.getOrgId(), lesson.getCampusId(), "ATTENDANCE_EXCEPTION",
                        "考勤异常：" + student.getName() + "（" + target + "，" + titleType + "）",
                        student.getName() + " " + issueType + "，" + issue
                                + "。请核实情况，并联系家长确认原因；如属请假，请补录请假记录以免误扣课时。",
                        todoRefType, student.getId(), lesson.getTeacherId(), LocalDateTime.now().plusDays(1));
                todoCreated++;
            } catch (Exception e) {
                log.warn("attendance exception todo failed attendance={}, reason={}",
                        record.getId(), e.getMessage());
            }
        }
        result.put("absent", absent);
        result.put("late", late);
        result.put("exceptions", absent + late);
        result.put("todo", todoCreated);
        log.info("attendance exception scan {} org={}: lessons {}, absent {}, late {}, todo {}",
                target, orgId, lessons.size(), absent, late, todoCreated);
        return result;
    }

    /**
     * 当天有排课的机构：定时任务按机构配置的扫描时间分别跑
     */
    private List<Long> orgIdsWithLessons(LocalDate day) {
        List<Lesson> rows = lessonMapper.selectList(new LambdaQueryWrapper<Lesson>()
                .select(Lesson::getOrgId)
                .eq(Lesson::getLessonDate, day)
                .isNotNull(Lesson::getOrgId));
        return rows.stream().map(Lesson::getOrgId).filter(Objects::nonNull).distinct().toList();
    }

    /**
     * 机构配置的扫描时间；读取或解析失败时用默认 20:30，并留日志说明
     */
    private LocalTime scanTimeOf(Long orgId) {
        LocalTime fallback = LocalTime.parse(SettingService.DEFAULT_ATTENDANCE_SCAN_HOUR);
        try {
            return LocalTime.parse(settingService.attendanceScanTime(orgId));
        } catch (Exception e) {
            log.warn("attendance scan time invalid org={}, fallback to {}",
                    orgId, SettingService.DEFAULT_ATTENDANCE_SCAN_HOUR);
            return fallback;
        }
    }

    /**
     * 是否已请假：当天有请假记录（被驳回的不算）就跳过缺勤提醒
     */
    private boolean hasLeave(Long orgId, Long studentId, LocalDate day) {
        Long count = leaveMapper.selectCount(new LambdaQueryWrapper<LeaveRequest>()
                .eq(LeaveRequest::getOrgId, orgId)
                .eq(LeaveRequest::getStudentId, studentId)
                .eq(LeaveRequest::getLeaveDate, day)
                .and(w -> w.isNull(LeaveRequest::getStatus).or().ne(LeaveRequest::getStatus, "REJECTED")));
        return count != null && count > 0;
    }

    /**
     * 迟到分钟数：优先用点名时填写的分钟数，没填就按到校时间与上课时间算
     */
    private int lateMinutesOf(Attendance record, Lesson lesson) {
        if (record.getLateMinutes() != null && record.getLateMinutes() > 0) {
            return record.getLateMinutes();
        }
        LocalTime start = parseTime(lesson.getStartTime());
        if (start == null || record.getCheckInTime() == null) {
            return 0;
        }
        long minutes = Duration.between(start, record.getCheckInTime().toLocalTime()).toMinutes();
        return (int) Math.max(0, minutes);
    }

    private String timeRange(Lesson lesson) {
        List<String> parts = new ArrayList<>();
        if (lesson.getStartTime() != null) {
            parts.add(lesson.getStartTime());
        }
        if (lesson.getEndTime() != null) {
            parts.add(lesson.getEndTime());
        }
        String range = String.join("-", parts);
        return range.isEmpty() ? "当日" : range;
    }

    private LocalTime parseTime(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            String text = raw.trim();
            return LocalTime.parse(text.length() == 5 ? text : text.substring(0, 5));
        } catch (Exception e) {
            return null;
        }
    }
}
