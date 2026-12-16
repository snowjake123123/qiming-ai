package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.Classroom;
import com.qiming.ai.entity.EduClass;
import com.qiming.ai.entity.EduMakeupLesson;
import com.qiming.ai.entity.Lesson;
import com.qiming.ai.entity.Student;
import com.qiming.ai.entity.Trial;
import com.qiming.ai.mapper.ClassroomMapper;
import com.qiming.ai.mapper.EduClassMapper;
import com.qiming.ai.mapper.EduMakeupLessonMapper;
import com.qiming.ai.mapper.LessonMapper;
import com.qiming.ai.mapper.StudentMapper;
import com.qiming.ai.mapper.TrialMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * 排课冲突检测：同一个老师 / 同一间教室在同一时间段只能有一节课。
 * 班级排课、智能排课看板、拖拽调课、补课排课、试听预约都复用这里的判断，保证提示口径一致。
 * 已排课的补课（SCHEDULED）与试听（BOOKED / DONE / CONVERTED）都占用老师和教室的时段，
 * 与课次互相校验，避免老师和教室被重复占用。
 */
@Service
@RequiredArgsConstructor
public class LessonConflictService {

    private final LessonMapper lessonMapper;
    private final EduClassMapper classMapper;
    private final ClassroomMapper classroomMapper;
    private final EduMakeupLessonMapper makeupMapper;
    private final TrialMapper trialMapper;
    private final StudentMapper studentMapper;

    /** 参与时段占用的补课状态：已排课、已完成（取消的不占时段） */
    private static final List<String> BUSY_MAKEUP_STATUS = List.of("SCHEDULED", "DONE");

    /** 参与时段占用的试听状态：待试听、已到店试听、已转化（取消的不占时段） */
    private static final List<String> BUSY_TRIAL_STATUS = List.of("BOOKED", "DONE", "CONVERTED");

    /**
     * 班级课次的学员冲突：班内任一学员在同日同一时段已有一对一 / 已排补课，
     * 就不再给这个班排课，避免同一个孩子在两个地方同时上课。
     */
    public void checkClassStudentConflict(Long classId, LocalDate date, String startTime,
                                          String endTime, Long excludeLessonId) {
        if (classId == null || date == null) {
            return;
        }
        List<Student> students = studentMapper.selectList(new LambdaQueryWrapper<Student>()
                .eq(Student::getOrgId, UserContext.orgId())
                .eq(Student::getClassId, classId));
        if (students.isEmpty()) {
            return;
        }
        List<Long> studentIds = students.stream().map(Student::getId).toList();
        String start = normalizeTime(startTime, "18:00");
        String end = normalizeTime(endTime, addHour(start));
        for (Lesson other : lessonMapper.selectList(new LambdaQueryWrapper<Lesson>()
                .eq(Lesson::getOrgId, UserContext.orgId())
                .eq(Lesson::getLessonDate, date)
                .ne(Lesson::getStatus, "CANCELED")
                .in(Lesson::getStudentId, studentIds))) {
            if (excludeLessonId != null && excludeLessonId.equals(other.getId())) {
                continue;
            }
            String otherStart = normalizeTime(other.getStartTime(), "18:00");
            String otherEnd = normalizeTime(other.getEndTime(), addHour(otherStart));
            if (start.compareTo(otherEnd) < 0 && otherStart.compareTo(end) < 0) {
                Student student = students.stream()
                        .filter(s -> s.getId().equals(other.getStudentId())).findFirst().orElse(null);
                throw new BizException(409, "学员「" + (student == null ? "该学员" : student.getName()) + "」"
                        + date + " " + otherStart + "-" + otherEnd + " 已有一对一或其它课次，班级排课冲突");
            }
        }
        for (EduMakeupLesson makeup : makeupMapper.selectList(new LambdaQueryWrapper<EduMakeupLesson>()
                .eq(EduMakeupLesson::getOrgId, UserContext.orgId())
                .eq(EduMakeupLesson::getMakeupDate, date)
                .in(EduMakeupLesson::getStudentId, studentIds)
                .in(EduMakeupLesson::getStatus, BUSY_MAKEUP_STATUS))) {
            String otherStart = normalizeTime(makeup.getStartTime(), "18:00");
            String otherEnd = normalizeTime(makeup.getEndTime(), addHour(otherStart));
            if (start.compareTo(otherEnd) < 0 && otherStart.compareTo(end) < 0) {
                Student student = students.stream()
                        .filter(s -> s.getId().equals(makeup.getStudentId())).findFirst().orElse(null);
                throw new BizException(409, "学员「" + (student == null ? "该学员" : student.getName()) + "」"
                        + date + " " + otherStart + "-" + otherEnd + " 已排补课，班级排课冲突");
            }
        }
    }

    public void checkTeacherConflict(Long teacherId, LocalDate date, String startTime, String endTime, Long excludeLessonId) {
        if (teacherId == null || date == null) {
            return;
        }
        String start = normalizeTime(startTime, "18:00");
        String end = normalizeTime(endTime, addHour(start));
        List<Lesson> sameDay = lessonMapper.selectList(new LambdaQueryWrapper<Lesson>()
                .eq(Lesson::getOrgId, UserContext.orgId())
                .eq(Lesson::getTeacherId, teacherId)
                .eq(Lesson::getLessonDate, date)
                .ne(Lesson::getStatus, "CANCELED"));
        for (Lesson other : sameDay) {
            if (excludeLessonId != null && excludeLessonId.equals(other.getId())) {
                continue;
            }
            String otherStart = normalizeTime(other.getStartTime(), "18:00");
            String otherEnd = normalizeTime(other.getEndTime(), addHour(otherStart));
            if (start.compareTo(otherEnd) < 0 && otherStart.compareTo(end) < 0) {
                throw new BizException(409, "该老师 " + date + " " + otherStart + "-" + otherEnd
                        + " 已有课（" + lessonLabel(other) + "），请换个时间或换老师");
            }
        }
        // 已排课的补课同样占用老师的时段
        for (EduMakeupLesson makeup : scheduledMakeups(UserContext.orgId(), date, teacherId, null)) {
            String otherStart = normalizeTime(makeup.getStartTime(), "18:00");
            String otherEnd = normalizeTime(makeup.getEndTime(), addHour(otherStart));
            if (start.compareTo(otherEnd) < 0 && otherStart.compareTo(end) < 0) {
                throw new BizException(409, "该老师 " + date + " " + otherStart + "-" + otherEnd
                        + " 已排了补课（" + makeupTitle(makeup) + "），请换个时间或换老师");
            }
        }
        // 试听也要占老师的时间：不拦的话排课会和试听撞车，老师被重复占用
        for (Trial trial : activeTrials(UserContext.orgId(), date, teacherId, null, null)) {
            String otherStart = normalizeTime(trial.getStartTime(), "18:00");
            String otherEnd = normalizeTime(trial.getEndTime(), addHour(otherStart));
            if (start.compareTo(otherEnd) < 0 && otherStart.compareTo(end) < 0) {
                throw new BizException(409, "该老师 " + date + " " + otherStart + "-" + otherEnd
                        + " 已安排了试听（" + trialTitle(trial) + "），请换个时间或换老师");
            }
        }
    }

    /**
     * 同一个班级在同一时段只能有一节课：新建、调课时都要校验，避免出现「同一班级同一时段两节课」
     */
    public void checkClassConflict(Long classId, LocalDate date, String startTime, String endTime, Long excludeLessonId) {
        if (classId == null || date == null) {
            return;
        }
        String start = normalizeTime(startTime, "18:00");
        String end = normalizeTime(endTime, addHour(start));
        List<Lesson> sameDay = lessonMapper.selectList(new LambdaQueryWrapper<Lesson>()
                .eq(Lesson::getOrgId, UserContext.orgId())
                .eq(Lesson::getClassId, classId)
                .eq(Lesson::getLessonDate, date)
                .ne(Lesson::getStatus, "CANCELED"));
        for (Lesson other : sameDay) {
            if (excludeLessonId != null && excludeLessonId.equals(other.getId())) {
                continue;
            }
            String otherStart = normalizeTime(other.getStartTime(), "18:00");
            String otherEnd = normalizeTime(other.getEndTime(), addHour(otherStart));
            if (start.compareTo(otherEnd) < 0 && otherStart.compareTo(end) < 0) {
                throw new BizException(409, "该班级 " + date + " " + otherStart + "-" + otherEnd
                        + " 已经有课，请换个时间段");
            }
        }
    }

    public void checkRoomConflict(Long roomId, LocalDate date, String startTime, String endTime, Long excludeLessonId) {
        if (roomId == null || date == null) {
            return;
        }
        String start = normalizeTime(startTime, "18:00");
        String end = normalizeTime(endTime, addHour(start));
        List<Lesson> sameDay = lessonMapper.selectList(new LambdaQueryWrapper<Lesson>()
                .eq(Lesson::getOrgId, UserContext.orgId())
                .eq(Lesson::getRoomId, roomId)
                .eq(Lesson::getLessonDate, date)
                .ne(Lesson::getStatus, "CANCELED"));
        for (Lesson other : sameDay) {
            if (excludeLessonId != null && excludeLessonId.equals(other.getId())) {
                continue;
            }
            String otherStart = normalizeTime(other.getStartTime(), "18:00");
            String otherEnd = normalizeTime(other.getEndTime(), addHour(otherStart));
            if (start.compareTo(otherEnd) < 0 && otherStart.compareTo(end) < 0) {
                Classroom room = classroomMapper.selectById(roomId);
                throw new BizException(409, (room == null ? "该教室" : room.getName()) + " " + date + " "
                        + otherStart + "-" + otherEnd + " 已有课（"
                        + lessonLabel(other) + "），请换教室或换时间");
            }
        }
        // 已排课的补课同样占用教室的时段
        for (EduMakeupLesson makeup : scheduledMakeups(UserContext.orgId(), date, null, roomId)) {
            String otherStart = normalizeTime(makeup.getStartTime(), "18:00");
            String otherEnd = normalizeTime(makeup.getEndTime(), addHour(otherStart));
            if (start.compareTo(otherEnd) < 0 && otherStart.compareTo(end) < 0) {
                Classroom room = classroomMapper.selectById(roomId);
                throw new BizException(409, (room == null ? "该教室" : room.getName()) + " " + date + " "
                        + otherStart + "-" + otherEnd + " 已排了补课（" + makeupTitle(makeup)
                        + "），请换教室或换时间");
            }
        }
        // 试听也占用教室：同一间教室同一时段不能再排课
        for (Trial trial : activeTrials(UserContext.orgId(), date, null, roomId, null)) {
            String otherStart = normalizeTime(trial.getStartTime(), "18:00");
            String otherEnd = normalizeTime(trial.getEndTime(), addHour(otherStart));
            if (start.compareTo(otherEnd) < 0 && otherStart.compareTo(end) < 0) {
                Classroom room = classroomMapper.selectById(roomId);
                throw new BizException(409, (room == null ? "该教室" : room.getName()) + " " + date + " "
                        + otherStart + "-" + otherEnd + " 已安排了试听（" + trialTitle(trial)
                        + "），请换教室或换时间");
            }
        }
    }

    /**
     * 补课排课校验：和课次走同一套「同老师 / 同教室同时段」判断，
     * 既能挡住撞课次，也能挡住和另一张已排补课撞时段。
     */
    public void checkMakeupConflict(Long makeupId, Long teacherId, Long roomId, LocalDate date,
                                    String startTime, String endTime) {
        if (date == null) {
            return;
        }
        String start = normalizeTime(startTime, "18:00");
        String end = normalizeTime(endTime, addHour(start));
        if (start.compareTo(end) >= 0) {
            throw new BizException("补课结束时间需要晚于开始时间");
        }
        if (teacherId != null) {
            List<Lesson> lessons = lessonMapper.selectList(new LambdaQueryWrapper<Lesson>()
                    .eq(Lesson::getOrgId, UserContext.orgId())
                    .eq(Lesson::getTeacherId, teacherId)
                    .eq(Lesson::getLessonDate, date)
                    .ne(Lesson::getStatus, "CANCELED"));
            for (Lesson other : lessons) {
                String otherStart = normalizeTime(other.getStartTime(), "18:00");
                String otherEnd = normalizeTime(other.getEndTime(), addHour(otherStart));
                if (start.compareTo(otherEnd) < 0 && otherStart.compareTo(end) < 0) {
                    throw new BizException(409, "该老师 " + date + " " + otherStart + "-" + otherEnd
                            + " 已有课（" + lessonLabel(other)
                            + "），补课请换个时间或换老师");
                }
            }
            for (EduMakeupLesson makeup : scheduledMakeups(UserContext.orgId(), date, teacherId, null)) {
                if (makeupId != null && makeupId.equals(makeup.getId())) {
                    continue;
                }
                String otherStart = normalizeTime(makeup.getStartTime(), "18:00");
                String otherEnd = normalizeTime(makeup.getEndTime(), addHour(otherStart));
                if (start.compareTo(otherEnd) < 0 && otherStart.compareTo(end) < 0) {
                    throw new BizException(409, "该老师 " + date + " " + otherStart + "-" + otherEnd
                            + " 已排了补课（" + makeupTitle(makeup) + "），请换个时间或换老师");
                }
            }
            // 试听也占老师的时间：不拦的话补课会和试听撞车，老师被重复占用
            for (Trial trial : activeTrials(UserContext.orgId(), date, teacherId, null, null)) {
                String otherStart = normalizeTime(trial.getStartTime(), "18:00");
                String otherEnd = normalizeTime(trial.getEndTime(), addHour(otherStart));
                if (start.compareTo(otherEnd) < 0 && otherStart.compareTo(end) < 0) {
                    throw new BizException(409, "该老师 " + date + " " + otherStart + "-" + otherEnd
                            + " 已安排了试听（" + trialTitle(trial) + "），补课请换个时间或换老师");
                }
            }
        }
        if (roomId != null) {
            List<Lesson> lessons = lessonMapper.selectList(new LambdaQueryWrapper<Lesson>()
                    .eq(Lesson::getOrgId, UserContext.orgId())
                    .eq(Lesson::getRoomId, roomId)
                    .eq(Lesson::getLessonDate, date)
                    .ne(Lesson::getStatus, "CANCELED"));
            for (Lesson other : lessons) {
                String otherStart = normalizeTime(other.getStartTime(), "18:00");
                String otherEnd = normalizeTime(other.getEndTime(), addHour(otherStart));
                if (start.compareTo(otherEnd) < 0 && otherStart.compareTo(end) < 0) {
                    Classroom room = classroomMapper.selectById(roomId);
                    throw new BizException(409, (room == null ? "该教室" : room.getName()) + " " + date + " "
                            + otherStart + "-" + otherEnd + " 已有课（"
                            + lessonLabel(other)
                            + "），补课请换教室或换时间");
                }
            }
            for (EduMakeupLesson makeup : scheduledMakeups(UserContext.orgId(), date, null, roomId)) {
                if (makeupId != null && makeupId.equals(makeup.getId())) {
                    continue;
                }
                String otherStart = normalizeTime(makeup.getStartTime(), "18:00");
                String otherEnd = normalizeTime(makeup.getEndTime(), addHour(otherStart));
                if (start.compareTo(otherEnd) < 0 && otherStart.compareTo(end) < 0) {
                    Classroom room = classroomMapper.selectById(roomId);
                    throw new BizException(409, (room == null ? "该教室" : room.getName()) + " " + date + " "
                            + otherStart + "-" + otherEnd + " 已排了补课（" + makeupTitle(makeup)
                            + "），请换教室或换时间");
                }
            }
            // 试听同样占教室：同一间教室同一时段不能再排补课
            for (Trial trial : activeTrials(UserContext.orgId(), date, null, roomId, null)) {
                String otherStart = normalizeTime(trial.getStartTime(), "18:00");
                String otherEnd = normalizeTime(trial.getEndTime(), addHour(otherStart));
                if (start.compareTo(otherEnd) < 0 && otherStart.compareTo(end) < 0) {
                    Classroom room = classroomMapper.selectById(roomId);
                    throw new BizException(409, (room == null ? "该教室" : room.getName()) + " " + date + " "
                            + otherStart + "-" + otherEnd + " 已安排了试听（" + trialTitle(trial)
                            + "），补课请换教室或换时间");
                }
            }
        }
    }

    /**
     * 试听预约校验：试听同样占用老师和教室的时段，新建与改时间/老师/教室时都要走这里，
     * 同时挡住课次、已排补课和别的试听，避免试听排上去以后老师和教室被重复占用。
     */
    public List<String> checkTrialConflict(Long trialId, Long teacherId, Long roomId, LocalDate date,
                                           String startTime, String endTime, String phone) {
        List<String> warnings = new ArrayList<>();
        if (date == null) {
            warnings.add("未选择试听日期，无法校验时段冲突");
            return warnings;
        }
        String start = normalizeTime(startTime, "18:00");
        String end = normalizeTime(endTime, addHour(start));
        if (start.compareTo(end) >= 0) {
            throw new BizException("试听结束时间需要晚于开始时间");
        }
        if (teacherId == null) {
            // 没选老师也要说清楚哪一维没校验，不能静默当成「无冲突」
            warnings.add("未指定老师，无法校验老师在该时段是否已有课");
        } else {
            List<Lesson> lessons = lessonMapper.selectList(new LambdaQueryWrapper<Lesson>()
                    .eq(Lesson::getOrgId, UserContext.orgId())
                    .eq(Lesson::getTeacherId, teacherId)
                    .eq(Lesson::getLessonDate, date)
                    .ne(Lesson::getStatus, "CANCELED"));
            for (Lesson other : lessons) {
                String otherStart = normalizeTime(other.getStartTime(), "18:00");
                String otherEnd = normalizeTime(other.getEndTime(), addHour(otherStart));
                if (start.compareTo(otherEnd) < 0 && otherStart.compareTo(end) < 0) {
                    throw new BizException(409, "该老师 " + date + " " + otherStart + "-" + otherEnd
                            + " 已有课（" + lessonLabel(other)
                            + "），试听请换个时间或换老师");
                }
            }
            for (EduMakeupLesson makeup : scheduledMakeups(UserContext.orgId(), date, teacherId, null)) {
                String otherStart = normalizeTime(makeup.getStartTime(), "18:00");
                String otherEnd = normalizeTime(makeup.getEndTime(), addHour(otherStart));
                if (start.compareTo(otherEnd) < 0 && otherStart.compareTo(end) < 0) {
                    throw new BizException(409, "该老师 " + date + " " + otherStart + "-" + otherEnd
                            + " 已排了补课（" + makeupTitle(makeup) + "），试听请换个时间或换老师");
                }
            }
            for (Trial other : activeTrials(UserContext.orgId(), date, teacherId, null, trialId)) {
                String otherStart = normalizeTime(other.getStartTime(), "18:00");
                String otherEnd = normalizeTime(other.getEndTime(), addHour(otherStart));
                if (start.compareTo(otherEnd) < 0 && otherStart.compareTo(end) < 0) {
                    throw new BizException(409, "该老师 " + date + " " + otherStart + "-" + otherEnd
                            + " 已安排了试听（" + trialTitle(other) + "），请换个时间或换老师");
                }
            }
        }
        if (roomId == null) {
            warnings.add("未指定教室，无法校验教室在该时段是否被占用");
        } else {
            List<Lesson> lessons = lessonMapper.selectList(new LambdaQueryWrapper<Lesson>()
                    .eq(Lesson::getOrgId, UserContext.orgId())
                    .eq(Lesson::getRoomId, roomId)
                    .eq(Lesson::getLessonDate, date)
                    .ne(Lesson::getStatus, "CANCELED"));
            for (Lesson other : lessons) {
                String otherStart = normalizeTime(other.getStartTime(), "18:00");
                String otherEnd = normalizeTime(other.getEndTime(), addHour(otherStart));
                if (start.compareTo(otherEnd) < 0 && otherStart.compareTo(end) < 0) {
                    Classroom room = classroomMapper.selectById(roomId);
                    throw new BizException(409, (room == null ? "该教室" : room.getName()) + " " + date + " "
                            + otherStart + "-" + otherEnd + " 已有课（"
                            + lessonLabel(other)
                            + "），试听请换教室或换时间");
                }
            }
            for (EduMakeupLesson makeup : scheduledMakeups(UserContext.orgId(), date, null, roomId)) {
                String otherStart = normalizeTime(makeup.getStartTime(), "18:00");
                String otherEnd = normalizeTime(makeup.getEndTime(), addHour(otherStart));
                if (start.compareTo(otherEnd) < 0 && otherStart.compareTo(end) < 0) {
                    Classroom room = classroomMapper.selectById(roomId);
                    throw new BizException(409, (room == null ? "该教室" : room.getName()) + " " + date + " "
                            + otherStart + "-" + otherEnd + " 已排了补课（" + makeupTitle(makeup)
                            + "），试听请换教室或换时间");
                }
            }
            for (Trial other : activeTrials(UserContext.orgId(), date, null, roomId, trialId)) {
                String otherStart = normalizeTime(other.getStartTime(), "18:00");
                String otherEnd = normalizeTime(other.getEndTime(), addHour(otherStart));
                if (start.compareTo(otherEnd) < 0 && otherStart.compareTo(end) < 0) {
                    Classroom room = classroomMapper.selectById(roomId);
                    throw new BizException(409, (room == null ? "该教室" : room.getName()) + " " + date + " "
                            + otherStart + "-" + otherEnd + " 已安排了试听（" + trialTitle(other)
                            + "），请换教室或换时间");
                }
            }
        }
        // 同一家长 / 同一孩子同一时段只能约一场试听：按家长电话判断，未填电话时只能给出提示
        if (phone == null || phone.isBlank()) {
            warnings.add("未填写家长电话，无法校验学员是否重复预约试听");
        } else {
            for (Trial other : activeTrials(UserContext.orgId(), date, null, null, trialId)) {
                if (other.getPhone() == null || !phone.trim().equals(other.getPhone().trim())) {
                    continue;
                }
                String otherStart = normalizeTime(other.getStartTime(), "18:00");
                String otherEnd = normalizeTime(other.getEndTime(), addHour(otherStart));
                if (start.compareTo(otherEnd) < 0 && otherStart.compareTo(end) < 0) {
                    throw new BizException(409, "该家长 " + date + " " + otherStart + "-" + otherEnd
                            + " 已为「" + (other.getChildName() == null ? "孩子" : other.getChildName())
                            + "」预约了试听，请勿重复预约");
                }
            }
        }
        return warnings;
    }

    /**
     * 提交前预检：把冲突转成可展示的文案，同时回传哪些维度因为缺少老师 / 教室 / 电话而无法校验
     */
    public java.util.Map<String, Object> previewTrialConflict(Long trialId, Long teacherId, Long roomId,
                                                              LocalDate date, String startTime, String endTime,
                                                              String phone) {
        List<String> conflicts = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        try {
            warnings = checkTrialConflict(trialId, teacherId, roomId, date, startTime, endTime, phone);
        } catch (BizException e) {
            conflicts.add(e.getMessage());
        }
        java.util.Map<String, Object> result = new java.util.LinkedHashMap<>();
        result.put("conflicts", conflicts);
        result.put("warnings", warnings);
        return result;
    }

    /**
     * 当天占用时段的试听：待试听 / 已到店 / 已转化都算，取消的不占用
     */
    private List<Trial> activeTrials(Long orgId, LocalDate date, Long teacherId, Long roomId, Long excludeTrialId) {
        if (orgId == null || date == null) {
            return List.of();
        }
        LambdaQueryWrapper<Trial> query = new LambdaQueryWrapper<Trial>()
                .eq(Trial::getOrgId, orgId)
                .eq(Trial::getTrialDate, date)
                .in(Trial::getStatus, BUSY_TRIAL_STATUS);
        if (teacherId != null) {
            query.eq(Trial::getTeacherId, teacherId);
        }
        if (roomId != null) {
            query.eq(Trial::getRoomId, roomId);
        }
        if (excludeTrialId != null) {
            query.ne(Trial::getId, excludeTrialId);
        }
        return trialMapper.selectList(query);
    }

    private String trialTitle(Trial trial) {
        if (trial.getChildName() != null && !trial.getChildName().isBlank()) {
            return "试听 " + trial.getChildName();
        }
        return "试听单 " + trial.getId();
    }

    /**
     * 当天已排课 / 已完成的补课：老师与教室占用的共同数据源
     */
    private List<EduMakeupLesson> scheduledMakeups(Long orgId, LocalDate date, Long teacherId, Long roomId) {
        if (orgId == null || date == null) {
            return List.of();
        }
        LambdaQueryWrapper<EduMakeupLesson> query = new LambdaQueryWrapper<EduMakeupLesson>()
                .eq(EduMakeupLesson::getOrgId, orgId)
                .eq(EduMakeupLesson::getMakeupDate, date)
                .in(EduMakeupLesson::getStatus, BUSY_MAKEUP_STATUS);
        if (teacherId != null) {
            query.eq(EduMakeupLesson::getTeacherId, teacherId);
        }
        if (roomId != null) {
            query.eq(EduMakeupLesson::getRoomId, roomId);
        }
        return makeupMapper.selectList(query);
    }

    private String makeupTitle(EduMakeupLesson makeup) {
        if (makeup.getTitle() != null && !makeup.getTitle().isBlank()) {
            return makeup.getTitle();
        }
        return "补课单 " + makeup.getId();
    }

    /**
     * 冲突提示里的课次名称：班级课次显示班级名，1对1 课次没有班级，统一显示「1对1 课次」
     */
    private String lessonLabel(Lesson lesson) {
        if (lesson.getClassId() == null) {
            return lesson.getStudentId() == null ? "其它课次" : "1对1 课次";
        }
        EduClass clazz = classMapper.selectById(lesson.getClassId());
        return clazz == null || clazz.getName() == null ? "其它班级" : clazz.getName();
    }

    /**
     * 时间统一成 HH:mm，方便按字符串比较先后
     */
    public String normalizeTime(String time, String fallback) {
        if (time == null || time.isBlank()) {
            return fallback;
        }
        String value = time.trim();
        return value.length() == 4 ? "0" + value : value;
    }

    private String addHour(String time) {
        String[] parts = normalizeTime(time, "18:00").split(":");
        int hour = Integer.parseInt(parts[0]);
        int minute = parts.length > 1 ? Integer.parseInt(parts[1]) : 0;
        return String.format("%02d:%02d", Math.min(23, hour + 1), minute);
    }
}
