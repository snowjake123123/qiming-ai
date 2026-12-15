package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.Course;
import com.qiming.ai.entity.EduClass;
import com.qiming.ai.entity.Lesson;
import com.qiming.ai.mapper.CourseMapper;
import com.qiming.ai.mapper.EduClassMapper;
import com.qiming.ai.mapper.LessonMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.List;

/**
 * 课次课程名的唯一取数规则（课程名三源治理）。
 * <p>
 * 1. 课次表上的 course_name 只是「班级当前课程」的快照，取数只认班级：class.course_name 优先，
 * 为空时按 class.course_id 查课程字典兜底；
 * 2. 客户端提交的 courseName / courseId 一律忽略，课次课程必须和班级同源，
 * 否则同一个班级会出现牛津树 / 自然拼读 / 幼儿英语启蒙 三种课程名；
 * 3. 班级换课程 / 换教材、课程改名时，把该班「未上课次」的快照刷成新课程名。
 * 已结课（FINISHED）和日期早于今天的课次是历史事实，点名、消课、已发提醒都以当时课程名为准，保留原值。
 */
@Service
@RequiredArgsConstructor
public class LessonCourseService {

    private final CourseMapper courseMapper;
    private final EduClassMapper classMapper;
    private final LessonMapper lessonMapper;
    private final LessonReminderService reminderService;

    /** 课次要写入的课程归属：课程 ID + 课程名 */
    public record CourseSnapshot(Long courseId, String courseName) {
    }

    /**
     * 班级当前课程：优先班级上的课程名，为空时按班级 courseId 查课程字典
     */
    public CourseSnapshot of(EduClass clazz) {
        if (clazz == null) {
            return new CourseSnapshot(null, "");
        }
        String name = clazz.getCourseName() == null ? "" : clazz.getCourseName().trim();
        if (!name.isEmpty()) {
            return new CourseSnapshot(clazz.getCourseId(), name);
        }
        if (clazz.getCourseId() != null) {
            Course course = courseMapper.selectById(clazz.getCourseId());
            if (course != null && course.getName() != null && !course.getName().isBlank()) {
                return new CourseSnapshot(course.getId(), course.getName().trim());
            }
        }
        return new CourseSnapshot(clazz.getCourseId(), "");
    }

    /**
     * 按班级 id 取当前课程，给手上没有班级对象的写入口用（导入等）
     */
    public CourseSnapshot ofClass(Long classId) {
        return of(classId == null ? null : classMapper.selectById(classId));
    }

    /**
     * 班级换课程 / 换教材后刷新未上课次：课程 ID、课程名一起改，
     * 并把这些课次已经生成的提醒文案一并回写，保证家长端课表与提醒口径一致。
     *
     * @return 受影响的未上课次数
     */
    public int syncUnscheduled(Long classId) {
        if (classId == null) {
            return 0;
        }
        CourseSnapshot snapshot = of(classMapper.selectById(classId));
        if (snapshot.courseName().isEmpty()) {
            return 0;
        }
        List<Lesson> pending = lessonMapper.selectList(new LambdaQueryWrapper<Lesson>()
                .eq(Lesson::getOrgId, UserContext.orgId())
                .eq(Lesson::getClassId, classId)
                .eq(Lesson::getStatus, "PLANNED")
                .ge(Lesson::getLessonDate, LocalDate.now()));
        if (pending.isEmpty()) {
            return 0;
        }
        lessonMapper.update(null, new LambdaUpdateWrapper<Lesson>()
                .eq(Lesson::getOrgId, UserContext.orgId())
                .in(Lesson::getId, pending.stream().map(Lesson::getId).toList())
                .set(Lesson::getCourseId, snapshot.courseId())
                .set(Lesson::getCourseName, snapshot.courseName()));
        for (Lesson lesson : pending) {
            lesson.setCourseId(snapshot.courseId());
            lesson.setCourseName(snapshot.courseName());
            // 提醒文案里带着课程名，一并回写；没有提醒的课次不会被补生成
            reminderService.syncLesson(lesson, false);
        }
        return pending.size();
    }

    /**
     * 课程改名后，把引用它的班级与这些班级的未上课次一起刷新，避免课程字典改了课表还是旧名
     */
    public void syncCourseRename(Long courseId, String courseName) {
        if (courseId == null || courseName == null || courseName.isBlank()) {
            return;
        }
        List<EduClass> classes = classMapper.selectList(new LambdaQueryWrapper<EduClass>()
                .eq(EduClass::getOrgId, UserContext.orgId())
                .eq(EduClass::getCourseId, courseId));
        if (classes.isEmpty()) {
            return;
        }
        classMapper.update(null, new LambdaUpdateWrapper<EduClass>()
                .eq(EduClass::getOrgId, UserContext.orgId())
                .eq(EduClass::getCourseId, courseId)
                .set(EduClass::getCourseName, courseName.trim()));
        for (EduClass clazz : classes) {
            syncUnscheduled(clazz.getId());
        }
    }
}
