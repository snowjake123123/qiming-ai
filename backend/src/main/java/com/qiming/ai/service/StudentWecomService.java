package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.EduClass;
import com.qiming.ai.entity.Lesson;
import com.qiming.ai.entity.Notice;
import com.qiming.ai.entity.Student;
import com.qiming.ai.entity.WecomConversation;
import com.qiming.ai.mapper.EduClassMapper;
import com.qiming.ai.mapper.LessonMapper;
import com.qiming.ai.mapper.NoticeMapper;
import com.qiming.ai.mapper.StudentMapper;
import com.qiming.ai.mapper.WecomConversationMapper;
import com.qiming.ai.wecom.WecomService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * 学员家长与企微客户打通：学员档案绑定企微微信客户后，可查看聊天、直接推送提醒
 */
@Service
@RequiredArgsConstructor
public class StudentWecomService {

    private final StudentMapper studentMapper;
    private final EduClassMapper classMapper;
    private final LessonMapper lessonMapper;
    private final NoticeMapper noticeMapper;
    private final WecomConversationMapper conversationMapper;
    private final WecomService wecomService;
    private final com.qiming.ai.wecom.WecomReadService readService;
    private final ScopeService scopeService;

    /**
     * 学员档案里的企微绑定信息
     */
    public Map<String, Object> binding(Long studentId) {
        Student student = requireStudent(studentId);
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("studentId", student.getId());
        view.put("studentName", student.getName());
        view.put("externalUserId", student.getWecomExternalUserId());
        boolean bound = student.getWecomExternalUserId() != null && !student.getWecomExternalUserId().isBlank();
        view.put("bound", bound);
        view.put("boundAt", student.getWecomBoundAt());
        if (bound) {
            WecomConversation conversation = latestConversation(student.getWecomExternalUserId());
            view.put("nickname", conversation == null ? "" : conversation.getNickname());
            view.put("openKfId", conversation == null ? "" : conversation.getOpenKfId());
            view.put("lastMessage", conversation == null ? "" : conversation.getLastMessage());
            view.put("lastMessageTime", conversation == null ? null : conversation.getLastMessageTime());
            // 未读按当前登录人的已读水位算，不再读会话上的机构级计数
            view.put("unread", readService.unreadForCustomer(UserContext.orgId(), UserContext.userId(),
                    student.getWecomExternalUserId()));
        }
        return view;
    }

    /**
     * 可绑定的企微客户：排除已经被学员占用的微信客户（含当前学员已绑定的那条，避免重复选）
     */
    public List<Map<String, Object>> candidates(String keyword) {
        String key = keyword == null ? "" : keyword.trim();
        List<String> occupied = studentMapper.selectList(new LambdaQueryWrapper<Student>()
                        .eq(Student::getOrgId, UserContext.orgId())
                        .isNotNull(Student::getWecomExternalUserId)
                        .ne(Student::getWecomExternalUserId, ""))
                .stream()
                .map(Student::getWecomExternalUserId)
                .toList();
        LambdaQueryWrapper<WecomConversation> query = new LambdaQueryWrapper<WecomConversation>()
                .eq(WecomConversation::getOrgId, UserContext.orgId())
                .isNotNull(WecomConversation::getExternalUserId)
                .ne(WecomConversation::getExternalUserId, "")
                .orderByDesc(WecomConversation::getLastMessageTime)
                .last("limit 100");
        if (!occupied.isEmpty()) {
            query.notIn(WecomConversation::getExternalUserId, occupied);
        }
        List<WecomConversation> list = conversationMapper.selectList(query).stream()
                .filter(c -> key.isEmpty()
                        || (c.getNickname() != null && c.getNickname().contains(key))
                        || (c.getLastMessage() != null && c.getLastMessage().contains(key)))
                .toList();
        Map<String, Integer> unread = readService.unreadByCustomer(UserContext.orgId(), UserContext.userId(),
                list.stream().map(WecomConversation::getExternalUserId).toList());
        return list.stream()
                .map(c -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("externalUserId", c.getExternalUserId());
                    row.put("nickname", c.getNickname());
                    row.put("openKfId", c.getOpenKfId());
                    row.put("lastMessage", c.getLastMessage());
                    row.put("lastMessageTime", c.getLastMessageTime());
                    row.put("unread", unread.getOrDefault(c.getExternalUserId(), 0));
                    return row;
                }).toList();
    }

    /**
     * 会话窗口里挑学员家长：只列还没绑定微信客户的学员
     */
    public List<Map<String, Object>> studentCandidates(String keyword) {
        String key = keyword == null ? "" : keyword.trim();
        LambdaQueryWrapper<Student> query = new LambdaQueryWrapper<Student>()
                .eq(Student::getOrgId, UserContext.orgId())
                .and(w -> w.isNull(Student::getWecomExternalUserId).or().eq(Student::getWecomExternalUserId, ""))
                .orderByDesc(Student::getCreatedAt)
                .last("limit 50");
        Long campus = scopeService.campusFilter();
        if (campus != null) {
            query.eq(Student::getCampusId, campus);
        }
        List<Student> students = studentMapper.selectList(query);
        Map<Long, String> classNames = classMapper.selectList(new LambdaQueryWrapper<EduClass>()
                        .eq(EduClass::getOrgId, UserContext.orgId())).stream()
                .collect(Collectors.toMap(EduClass::getId, EduClass::getName));
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Student student : students) {
            String name = student.getName() == null ? "" : student.getName();
            String parent = student.getParentName() == null ? "" : student.getParentName();
            String phone = student.getParentPhone() == null ? "" : student.getParentPhone();
            if (!key.isEmpty() && !name.contains(key) && !parent.contains(key) && !phone.contains(key)) {
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", student.getId());
            row.put("name", name);
            row.put("parentName", parent);
            row.put("parentPhone", phone);
            row.put("className", student.getClassId() == null ? "" : classNames.getOrDefault(student.getClassId(), ""));
            row.put("remaining", Math.max(0, nz(student.getTotalLessons()) - nz(student.getUsedLessons())));
            rows.add(row);
        }
        return rows;
    }

    /**
     * 绑定家长：一个微信客户只允许绑定一个学员，避免提醒发错人
     */
    public Map<String, Object> bind(Long studentId, String externalUserId) {
        if (externalUserId == null || externalUserId.isBlank()) {
            throw new BizException("请选择要关联的微信客户");
        }
        Student student = requireStudent(studentId);
        WecomConversation conversation = conversationMapper.selectOne(new LambdaQueryWrapper<WecomConversation>()
                .eq(WecomConversation::getOrgId, UserContext.orgId())
                .eq(WecomConversation::getExternalUserId, externalUserId.trim())
                .last("limit 1"));
        if (conversation == null) {
            throw new BizException("该微信客户不存在，请先在微信客服会话里同步消息");
        }
        Student occupied = studentMapper.selectOne(new LambdaQueryWrapper<Student>()
                .eq(Student::getOrgId, UserContext.orgId())
                .eq(Student::getWecomExternalUserId, externalUserId.trim())
                .ne(Student::getId, student.getId())
                .last("limit 1"));
        if (occupied != null) {
            throw new BizException("该微信客户已绑定学员「" + occupied.getName() + "」，请先解绑");
        }
        studentMapper.update(null, new LambdaUpdateWrapper<Student>()
                .eq(Student::getId, student.getId())
                .set(Student::getWecomExternalUserId, externalUserId.trim())
                .set(Student::getWecomBoundAt, LocalDateTime.now()));
        return binding(student.getId());
    }

    public Map<String, Object> unbind(Long studentId) {
        Student student = requireStudent(studentId);
        studentMapper.update(null, new LambdaUpdateWrapper<Student>()
                .eq(Student::getId, student.getId())
                .set(Student::getWecomExternalUserId, null)
                .set(Student::getWecomBoundAt, null));
        return Map.of("studentId", student.getId(), "bound", false, "externalUserId", "");
    }

    /**
     * 给家长推送提醒：没传文案时按下一节课自动生成上课提醒，发送成功同时落一条提醒记录
     */
    public Map<String, Object> pushReminder(Long studentId, String content, String type) {
        Student student = requireStudent(studentId);
        String externalUserId = student.getWecomExternalUserId();
        if (externalUserId == null || externalUserId.isBlank()) {
            throw new BizException("该学员还没关联家长的企微微信，请先关联");
        }
        String text = content == null ? "" : content.trim();
        Lesson next = null;
        if (text.isEmpty()) {
            next = nextLesson(student);
            if (next == null) {
                throw new BizException("该学员近期没有排课，请先排课或填写自定义提醒内容");
            }
            text = lessonReminderText(student, next);
        }
        WecomConversation conversation = latestConversation(externalUserId);
        wecomService.send(UserContext.orgId(), externalUserId, text,
                conversation == null ? null : conversation.getOpenKfId());

        Notice notice = new Notice();
        notice.setOrgId(UserContext.orgId());
        notice.setType(type != null && !type.isBlank() ? type.trim().toUpperCase()
                : (next == null ? "CUSTOM_REMIND" : "LESSON_REMIND"));
        notice.setStudentId(student.getId());
        notice.setLessonId(next == null ? null : next.getId());
        notice.setRoomId(next == null ? null : next.getRoomId());
        notice.setTitle("家长提醒 · " + student.getName());
        notice.setContent(text);
        notice.setChannel("WECOM");
        notice.setStatus("SENT");
        notice.setSentAt(LocalDateTime.now());
        notice.setCreatedAt(LocalDateTime.now());
        noticeMapper.insert(notice);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("sent", true);
        result.put("content", text);
        result.put("nickname", conversation == null ? "" : conversation.getNickname());
        result.put("noticeId", notice.getId());
        result.put("type", notice.getType());
        return result;
    }

    private Lesson nextLesson(Student student) {
        if (student.getClassId() == null) {
            return null;
        }
        return lessonMapper.selectOne(new LambdaQueryWrapper<Lesson>()
                .eq(Lesson::getOrgId, UserContext.orgId())
                .eq(Lesson::getClassId, student.getClassId())
                .ge(Lesson::getLessonDate, LocalDate.now())
                .ne(Lesson::getStatus, "CANCELED")
                .orderByAsc(Lesson::getLessonDate)
                .orderByAsc(Lesson::getStartTime)
                .last("limit 1"));
    }

    private String lessonReminderText(Student student, Lesson lesson) {
        String className = "";
        EduClass clazz = classMapper.selectById(lesson.getClassId());
        if (clazz != null) {
            className = clazz.getName();
        }
        return "【上课提醒】" + student.getName() + "家长您好，"
                + lesson.getLessonDate() + " " + safe(lesson.getStartTime()) + "-" + safe(lesson.getEndTime())
                + " 在" + (className.isBlank() ? "校区" : className) + "上《"
                + safe(lesson.getCourseName()) + (safe(lesson.getUnitName()).isBlank()
                ? "" : " · " + lesson.getUnitName()) + "》。请提前 10 分钟到校，如需请假请提前在家长端提交。";
    }

    private WecomConversation latestConversation(String externalUserId) {
        return conversationMapper.selectOne(new LambdaQueryWrapper<WecomConversation>()
                .eq(WecomConversation::getOrgId, UserContext.orgId())
                .eq(WecomConversation::getExternalUserId, externalUserId)
                .orderByDesc(WecomConversation::getLastMessageTime)
                .last("limit 1"));
    }

    private Student requireStudent(Long studentId) {
        Student student = studentMapper.selectById(studentId);
        if (student == null || !Objects.equals(student.getOrgId(), UserContext.orgId())) {
            throw new BizException("学员不存在");
        }
        if (!scopeService.canAccessStudent(student)) {
            throw new BizException(403, "该学员不在你负责的班级");
        }
        return student;
    }

    private int nz(Integer value) {
        return value == null ? 0 : value;
    }

    private String safe(String value) {
        return value == null ? "" : value;
    }
}
