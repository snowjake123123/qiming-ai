package com.qiming.ai.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.EduClass;
import com.qiming.ai.entity.EduParentMeeting;
import com.qiming.ai.entity.Student;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.EduClassMapper;
import com.qiming.ai.mapper.EduParentMeetingMapper;
import com.qiming.ai.mapper.StudentMapper;
import com.qiming.ai.mapper.SysUserMapper;
import com.qiming.ai.service.CampusService;
import com.qiming.ai.service.NotificationService;
import com.qiming.ai.service.TodoService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 家长会 / 面谈记录：记录沟通主题、内容与后续待办，方便老师交接和复盘
 */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class ParentMeetingController {

    private final EduParentMeetingMapper meetingMapper;
    private final StudentMapper studentMapper;
    private final EduClassMapper classMapper;
    private final SysUserMapper userMapper;
    private final ScopeService scopeService;
    private final CampusService campusService;
    private final TodoService todoService;
    private final NotificationService notificationService;

    @GetMapping("/parent-meetings")
    public Result<List<Map<String, Object>>> list(@RequestParam(required = false) Long studentId,
                                                  @RequestParam(required = false) String from,
                                                  @RequestParam(required = false) String to) {
        if (scopeService.isParent()) {
            throw new BizException(403, "家长账号请通过家长端查看沟通记录");
        }
        LambdaQueryWrapper<EduParentMeeting> query = new LambdaQueryWrapper<EduParentMeeting>()
                .eq(EduParentMeeting::getOrgId, UserContext.orgId())
                .eq(studentId != null, EduParentMeeting::getStudentId, studentId)
                .orderByDesc(EduParentMeeting::getMeetingDate)
                .orderByDesc(EduParentMeeting::getId)
                .last("limit 200");
        LocalDate start = parseDate(from);
        LocalDate end = parseDate(to);
        if (start != null) {
            query.ge(EduParentMeeting::getMeetingDate, start);
        }
        if (end != null) {
            query.le(EduParentMeeting::getMeetingDate, end);
        }
        Long campus = scopeService.campusFilter();
        if (campus != null) {
            query.eq(EduParentMeeting::getCampusId, campus);
        }
        List<EduParentMeeting> meetings = meetingMapper.selectList(query);
        List<Long> visible = scopeService.visibleStudentIds();
        if (visible != null) {
            meetings = meetings.stream()
                    .filter(m -> m.getStudentId() != null && visible.contains(m.getStudentId()))
                    .toList();
        }
        Map<Long, Student> students = studentMapper.selectList(new LambdaQueryWrapper<Student>()
                        .eq(Student::getOrgId, UserContext.orgId())).stream()
                .collect(Collectors.toMap(Student::getId, Function.identity()));
        Map<Long, String> classes = classMapper.selectList(new LambdaQueryWrapper<EduClass>()
                        .eq(EduClass::getOrgId, UserContext.orgId())).stream()
                .collect(Collectors.toMap(EduClass::getId, EduClass::getName));
        Map<Long, String> users = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getOrgId, UserContext.orgId())).stream()
                .collect(Collectors.toMap(SysUser::getId, SysUser::getName));
        return Result.ok(meetings.stream().map(m -> {
            Student student = m.getStudentId() == null ? null : students.get(m.getStudentId());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", m.getId());
            row.put("studentId", m.getStudentId());
            row.put("studentName", student == null ? "学员" : student.getName());
            row.put("parentPhone", student == null ? "" : student.getParentPhone());
            row.put("classId", m.getClassId());
            row.put("className", m.getClassId() == null ? "" : classes.getOrDefault(m.getClassId(), ""));
            row.put("meetingDate", m.getMeetingDate());
            row.put("topic", m.getTopic());
            row.put("content", m.getContent());
            row.put("actionItems", m.getActionItems());
            row.put("teacherId", m.getTeacherId());
            row.put("teacherName", m.getTeacherId() == null ? "" : users.getOrDefault(m.getTeacherId(), ""));
            row.put("createdAt", m.getCreatedAt());
            return row;
        }).toList());
    }

    public record SaveRequest(Long studentId, Long classId, String meetingDate, String topic,
                              String content, String actionItems, Long teacherId, String followUpDue) {
    }

    @PostMapping("/parent-meetings")
    public Result<Map<String, Object>> create(@RequestBody SaveRequest request) {
        if (scopeService.isParent() || scopeService.isSales()) {
            throw new BizException(403, "仅校长、老师或平台管理员可记录家长会");
        }
        Student student = requireStudent(request.studentId());
        LocalDate date = parseDate(request.meetingDate());
        if (date == null) {
            throw new BizException("请选择家长会日期");
        }
        EduParentMeeting meeting = new EduParentMeeting();
        meeting.setOrgId(UserContext.orgId());
        meeting.setCampusId(student.getCampusId() == null ? campusService.currentCampusId() : student.getCampusId());
        meeting.setStudentId(student.getId());
        meeting.setClassId(request.classId() == null ? student.getClassId() : request.classId());
        meeting.setMeetingDate(date);
        meeting.setTopic(blankTo(request.topic(), "家长会沟通记录"));
        meeting.setContent(request.content());
        meeting.setActionItems(request.actionItems());
        meeting.setTeacherId(request.teacherId() == null ? UserContext.userId() : request.teacherId());
        meeting.setCreatedBy(UserContext.userId());
        meeting.setCreatedAt(LocalDateTime.now());
        meetingMapper.insert(meeting);
        notificationService.notifyStudent(meeting.getOrgId(), meeting.getStudentId(), "MEETING",
                "家长会记录已更新", meeting.getTopic(), "MEETING", meeting.getId());
        if (meeting.getActionItems() != null && !meeting.getActionItems().isBlank()) {
            LocalDate dueDate = parseDate(request.followUpDue());
            todoService.create(meeting.getOrgId(), meeting.getCampusId(), "PARENT_MEETING",
                    "家长会跟进：" + student.getName(), meeting.getActionItems(),
                    "PARENT_MEETING", meeting.getId(), meeting.getTeacherId(),
                    dueDate == null ? LocalDateTime.now().plusDays(3) : dueDate.atTime(18, 0));
        }
        return Result.ok(Map.of("id", meeting.getId()));
    }

    @PutMapping("/parent-meetings/{id}")
    public Result<Map<String, Object>> update(@PathVariable Long id, @RequestBody SaveRequest request) {
        EduParentMeeting meeting = requireMeeting(id);
        boolean manager = scopeService.isBoss() || scopeService.isPlatformAdmin();
        if (!manager && !Objects.equals(meeting.getCreatedBy(), UserContext.userId())
                && !Objects.equals(meeting.getTeacherId(), UserContext.userId())) {
            throw new BizException(403, "只能修改自己记录的家长会");
        }
        if (request.studentId() != null && !Objects.equals(request.studentId(), meeting.getStudentId())) {
            Student student = requireStudent(request.studentId());
            meeting.setStudentId(student.getId());
            if (request.classId() == null) {
                meeting.setClassId(student.getClassId());
            }
        }
        if (request.classId() != null) {
            meeting.setClassId(request.classId());
        }
        LocalDate date = parseDate(request.meetingDate());
        if (date != null) {
            meeting.setMeetingDate(date);
        }
        if (request.topic() != null && !request.topic().isBlank()) {
            meeting.setTopic(request.topic().trim());
        }
        if (request.content() != null) {
            meeting.setContent(request.content());
        }
        if (request.actionItems() != null) {
            meeting.setActionItems(request.actionItems());
        }
        if (request.teacherId() != null) {
            meeting.setTeacherId(request.teacherId());
        }
        meetingMapper.updateById(meeting);
        if (meeting.getActionItems() != null && !meeting.getActionItems().isBlank()) {
            Student student = requireStudent(meeting.getStudentId());
            LocalDate dueDate = parseDate(request.followUpDue());
            todoService.createIfAbsent(meeting.getOrgId(), meeting.getCampusId(), "PARENT_MEETING",
                    "家长会跟进：" + student.getName(), meeting.getActionItems(),
                    "PARENT_MEETING", meeting.getId(), meeting.getTeacherId(),
                    dueDate == null ? LocalDateTime.now().plusDays(3) : dueDate.atTime(18, 0));
        }
        return Result.ok(Map.of("id", meeting.getId()));
    }

    @DeleteMapping("/parent-meetings/{id}")
    public Result<Map<String, Object>> remove(@PathVariable Long id) {
        EduParentMeeting meeting = requireMeeting(id);
        boolean manager = scopeService.isBoss() || scopeService.isPlatformAdmin();
        if (!manager && !Objects.equals(meeting.getCreatedBy(), UserContext.userId())
                && !Objects.equals(meeting.getTeacherId(), UserContext.userId())) {
            throw new BizException(403, "只能删除自己记录的家长会");
        }
        meetingMapper.deleteById(id);
        return Result.ok(Map.of("id", id));
    }

    private Student requireStudent(Long studentId) {
        if (studentId == null) {
            throw new BizException("请选择学员");
        }
        Student student = studentMapper.selectById(studentId);
        if (student == null || !Objects.equals(student.getOrgId(), UserContext.orgId())) {
            throw new BizException("学员不存在");
        }
        if (!scopeService.canAccessStudent(student)) {
            throw new BizException(403, "该学员不在你负责的班级");
        }
        return student;
    }

    private EduParentMeeting requireMeeting(Long id) {
        EduParentMeeting meeting = meetingMapper.selectById(id);
        if (meeting == null || !Objects.equals(meeting.getOrgId(), UserContext.orgId())) {
            throw new BizException("家长会记录不存在");
        }
        return meeting;
    }

    private static LocalDate parseDate(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(text.trim());
        } catch (Exception e) {
            return null;
        }
    }

    private static String blankTo(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim();
    }
}
