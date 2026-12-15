package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.entity.Attendance;
import com.qiming.ai.entity.Classroom;
import com.qiming.ai.entity.EduClass;
import com.qiming.ai.entity.Lesson;
import com.qiming.ai.entity.Notice;
import com.qiming.ai.entity.Student;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.AttendanceMapper;
import com.qiming.ai.mapper.ClassroomMapper;
import com.qiming.ai.mapper.EduClassMapper;
import com.qiming.ai.mapper.LessonMapper;
import com.qiming.ai.mapper.NoticeMapper;
import com.qiming.ai.mapper.StudentMapper;
import com.qiming.ai.mapper.SysUserMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 上课提醒与课次同步：提醒文案里的日期 / 时间 / 教室 / 老师 / 单元一律按课次当前值重算。
 * 课次调课、换老师、换教室后回写已有提醒（未发送和已发送都改文案，发送状态不变），
 * 课次取消或删除时清掉未发送提醒、已发送的标记为失效，避免家长端和提醒中心看到过期时间。
 */
@Service
@RequiredArgsConstructor
public class LessonReminderService {

    public static final String TYPE = "LESSON_REMIND";
    public static final String STATUS_STALE = "STALE";

    private final NoticeMapper noticeMapper;
    private final StudentMapper studentMapper;
    private final EduClassMapper classMapper;
    private final ClassroomMapper classroomMapper;
    private final SysUserMapper userMapper;
    private final AttendanceMapper attendanceMapper;
    private final LessonMapper lessonMapper;

    /**
     * @param created 新增的提醒数
     * @param updated 回写文案 / 标记失效的记录数
     * @param removed 去重或失效删掉的记录数
     * @param skipped 无需改动的提醒数（含请假跳过的学员）
     * @param roster  课次所属班级的学员数
     */
    public record SyncResult(int created, int updated, int removed, int skipped, int roster) {
        public static SyncResult empty() {
            return new SyncResult(0, 0, 0, 0, 0);
        }
    }

    public String buildTitle(String studentName) {
        return "上课提醒 · " + studentName;
    }

    /**
     * 提醒文案：时间、教室、老师、单元全部取课次当前值，不写死快照
     */
    public String buildContent(Lesson lesson, String studentName, String className, String roomName, String teacherName) {
        String venue = roomName == null || roomName.isBlank()
                ? (className == null ? "" : className) : roomName;
        String unit = lesson.getUnitName() == null ? "" : lesson.getUnitName();
        String teacher = teacherName == null ? "" : teacherName;
        return "【上课提醒】" + studentName + "家长您好，"
                + lesson.getLessonDate() + " " + safe(lesson.getStartTime()) + "-" + safe(lesson.getEndTime())
                + " 在" + venue + "上《"
                + safe(lesson.getCourseName()) + (unit.isBlank() ? "" : " · " + unit) + "》"
                + (teacher.isBlank() ? "" : "，任课老师 " + teacher)
                + "。请提前 10 分钟到校，如需请假请提前在家长端提交。";
    }

    /**
     * 按课次重算提醒：调课、换老师、换教室、删除课次后都要调用
     *
     * @param createMissing 课次还没有提醒时是否补生成（提醒中心「生成上课提醒」传 true，排课写接口传 false）
     */
    public SyncResult syncLesson(Lesson lesson, boolean createMissing) {
        if (lesson == null || lesson.getId() == null) {
            return SyncResult.empty();
        }
        if ("CANCELED".equals(lesson.getStatus())) {
            invalidate(lesson.getId());
            return SyncResult.empty();
        }
        List<Notice> lessonNotices = noticeMapper.selectList(new LambdaQueryWrapper<Notice>()
                .eq(Notice::getType, TYPE)
                .eq(Notice::getLessonId, lesson.getId()));
        // 排课 / 调课入口只负责纠正已有提醒，不凭空给整学期课次补提醒
        if (!createMissing && lessonNotices.isEmpty()) {
            return SyncResult.empty();
        }
        String className = className(lesson.getClassId());
        String roomName = roomName(lesson.getRoomId());
        String teacherName = teacherName(lesson.getTeacherId());
        List<Student> roster = studentMapper.selectList(new LambdaQueryWrapper<Student>()
                .eq(Student::getOrgId, lesson.getOrgId())
                .eq(Student::getClassId, lesson.getClassId())
                .orderByAsc(Student::getId));
        Set<Long> rosterIds = roster.stream().map(Student::getId).collect(Collectors.toSet());

        int created = 0;
        int updated = 0;
        int removed = 0;
        int skipped = 0;
        for (Student student : roster) {
            boolean leave = attendanceMapper.selectCount(new LambdaQueryWrapper<Attendance>()
                    .eq(Attendance::getLessonId, lesson.getId())
                    .eq(Attendance::getStudentId, student.getId())
                    .eq(Attendance::getStatus, "LEAVE")) > 0;
            if (leave) {
                skipped++;
                continue;
            }
            String title = buildTitle(student.getName());
            String content = buildContent(lesson, student.getName(), className, roomName, teacherName);
            List<Notice> existing = lessonNotices.stream()
                    .filter(notice -> Objects.equals(notice.getStudentId(), student.getId()))
                    .sorted((a, b) -> Long.compare(a.getId(), b.getId()))
                    .toList();
            if (existing.isEmpty()) {
                if (!createMissing) {
                    skipped++;
                    continue;
                }
                Notice notice = new Notice();
                notice.setOrgId(lesson.getOrgId());
                notice.setType(TYPE);
                notice.setStudentId(student.getId());
                notice.setLessonId(lesson.getId());
                notice.setRoomId(lesson.getRoomId());
                notice.setTitle(title);
                notice.setContent(content);
                notice.setChannel("INAPP");
                notice.setStatus("PENDING");
                notice.setCreatedAt(java.time.LocalDateTime.now());
                noticeMapper.insert(notice);
                created++;
                continue;
            }
            // 同一课次同一学员只留一条：优先保留待发送的那条，没有就保留最近一条已发送记录
            Notice keeper = existing.stream()
                    .filter(notice -> "PENDING".equals(notice.getStatus()))
                    .findFirst()
                    .orElse(existing.get(existing.size() - 1));
            for (Notice duplicate : existing) {
                if (Objects.equals(duplicate.getId(), keeper.getId())) {
                    continue;
                }
                noticeMapper.deleteById(duplicate.getId());
                removed++;
            }
            if (Objects.equals(keeper.getTitle(), title)
                    && Objects.equals(keeper.getContent(), content)
                    && Objects.equals(keeper.getRoomId(), lesson.getRoomId())) {
                skipped++;
                continue;
            }
            keeper.setTitle(title);
            keeper.setContent(content);
            keeper.setRoomId(lesson.getRoomId());
            noticeMapper.updateById(keeper);
            updated++;
        }
        // 学员调班或退班后，课次上残留的提醒同样要失效，避免继续显示不在该班学员的提醒
        for (Notice notice : lessonNotices) {
            if (notice.getStudentId() != null && rosterIds.contains(notice.getStudentId())) {
                continue;
            }
            if ("PENDING".equals(notice.getStatus())) {
                noticeMapper.deleteById(notice.getId());
                removed++;
            } else if (!STATUS_STALE.equals(notice.getStatus())) {
                notice.setStatus(STATUS_STALE);
                noticeMapper.updateById(notice);
                updated++;
            }
        }
        return new SyncResult(created, updated, removed, skipped, roster.size());
    }

    /**
     * 课次取消或删除：未发送的提醒直接删掉，已发送的标记失效（保留发送痕迹，不再显示成待发送）
     */
    public void invalidate(Long lessonId) {
        if (lessonId == null) {
            return;
        }
        List<Notice> notices = noticeMapper.selectList(new LambdaQueryWrapper<Notice>()
                .eq(Notice::getType, TYPE)
                .eq(Notice::getLessonId, lessonId));
        for (Notice notice : notices) {
            if ("PENDING".equals(notice.getStatus())) {
                noticeMapper.deleteById(notice.getId());
            } else if (!STATUS_STALE.equals(notice.getStatus())) {
                notice.setStatus(STATUS_STALE);
                noticeMapper.updateById(notice);
            }
        }
    }

    /**
     * 发送前校验提醒是否仍然有效：课次存在、班级存在、学员仍在该班且该课次没有请假。
     * 课次被删除后提醒就成了孤儿，必须拦住，否则家长会收到已经不存在课次的提醒。
     *
     * @return null 表示有效；否则返回不可发送的中文原因
     */
    public String invalidReason(Notice notice) {
        if (notice == null) {
            return "提醒不存在";
        }
        if (notice.getLessonId() == null) {
            // 自定义提醒等不绑定课次的类型不做课次校验
            return TYPE.equals(notice.getType()) ? "上课提醒未关联课次" : null;
        }
        Lesson lesson = lessonMapper.selectById(notice.getLessonId());
        if (lesson == null) {
            return "对应课次已删除";
        }
        if ("CANCELED".equals(lesson.getStatus())) {
            return "对应课次已取消";
        }
        if (lesson.getClassId() == null || classMapper.selectById(lesson.getClassId()) == null) {
            return "对应班级已删除";
        }
        Student student = notice.getStudentId() == null ? null : studentMapper.selectById(notice.getStudentId());
        if (student == null) {
            return "学员已删除";
        }
        if (!Objects.equals(student.getClassId(), lesson.getClassId())) {
            return "学员已不在该班级";
        }
        boolean leave = attendanceMapper.selectCount(new LambdaQueryWrapper<Attendance>()
                .eq(Attendance::getLessonId, lesson.getId())
                .eq(Attendance::getStudentId, student.getId())
                .eq(Attendance::getStatus, "LEAVE")) > 0;
        if (leave) {
            return "学员该课次已请假";
        }
        return null;
    }

    /**
     * 把提醒置为失效：未发送的也不能继续留在待发送里被推送出去，已发送的保留发送痕迹
     */
    public void markStale(Notice notice) {
        if (notice == null || notice.getId() == null || STATUS_STALE.equals(notice.getStatus())) {
            return;
        }
        notice.setStatus(STATUS_STALE);
        noticeMapper.updateById(notice);
    }

    /**
     * 生成提醒前清理孤儿提醒：课次已被删除的上课提醒一律置为失效，不参与后续重建与发送
     *
     * @return 本次新置为失效的记录数
     */
    public int sweepOrphanNotices(Long orgId) {
        if (orgId == null) {
            return 0;
        }
        List<Notice> notices = noticeMapper.selectList(new LambdaQueryWrapper<Notice>()
                .eq(Notice::getOrgId, orgId)
                .eq(Notice::getType, TYPE)
                .isNotNull(Notice::getLessonId)
                .ne(Notice::getStatus, STATUS_STALE));
        if (notices.isEmpty()) {
            return 0;
        }
        List<Long> lessonIds = notices.stream().map(Notice::getLessonId).distinct().toList();
        Set<Long> existing = lessonMapper.selectBatchIds(lessonIds).stream()
                .map(Lesson::getId).collect(Collectors.toSet());
        int stale = 0;
        for (Notice notice : notices) {
            if (existing.contains(notice.getLessonId())) {
                continue;
            }
            markStale(notice);
            stale++;
        }
        return stale;
    }

    private String className(Long classId) {
        if (classId == null) {
            return "";
        }
        EduClass clazz = classMapper.selectById(classId);
        return clazz == null || clazz.getName() == null ? "" : clazz.getName();
    }

    private String roomName(Long roomId) {
        if (roomId == null) {
            return "";
        }
        Classroom room = classroomMapper.selectById(roomId);
        return room == null || room.getName() == null ? "" : room.getName();
    }

    private String teacherName(Long teacherId) {
        if (teacherId == null) {
            return "";
        }
        SysUser teacher = userMapper.selectById(teacherId);
        return teacher == null || teacher.getName() == null ? "" : teacher.getName();
    }

    private String safe(String value) {
        return value == null ? "" : value;
    }
}
