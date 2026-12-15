package com.qiming.ai.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.auth.PasswordUtil;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.Course;
import com.qiming.ai.entity.EduClass;
import com.qiming.ai.entity.Lesson;
import com.qiming.ai.entity.Student;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.CourseMapper;
import com.qiming.ai.mapper.EduClassMapper;
import com.qiming.ai.mapper.LessonMapper;
import com.qiming.ai.mapper.StudentMapper;
import com.qiming.ai.mapper.SysUserMapper;
import com.qiming.ai.service.CampusService;
import com.qiming.ai.service.LessonCourseService;
import com.qiming.ai.service.ParentAccountService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 学员 / 班级 / 老师账号的 CSV 批量导入（前端解析成行数据后提交）
 */
@RestController
@RequestMapping("/api/import")
@RequiredArgsConstructor
public class ImportController {

    private final StudentMapper studentMapper;
    private final EduClassMapper classMapper;
    private final CourseMapper courseMapper;
    private final SysUserMapper userMapper;
    private final LessonMapper lessonMapper;
    private final ScopeService scopeService;
    private final ParentAccountService parentAccountService;
    private final CampusService campusService;
    private final LessonCourseService lessonCourseService;

    public record RowRequest(List<Map<String, Object>> rows) {
    }

    @PostMapping("/courses")
    public Result<Map<String, Object>> courses(@RequestBody RowRequest request) {
        requireManager();
        List<Map<String, Object>> rows = rows(request);
        int created = 0;
        int updated = 0;
        List<Map<String, Object>> errors = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) {
            try {
                Map<String, Object> row = rows.get(i);
                String name = text(row, "name");
                if (name.isEmpty()) {
                    throw new BizException("课程名称不能为空");
                }
                Course course = courseMapper.selectOne(new LambdaQueryWrapper<Course>()
                        .eq(Course::getOrgId, UserContext.orgId())
                        .eq(Course::getName, name)
                        .last("limit 1"));
                boolean isNew = course == null;
                if (isNew) {
                    course = new Course();
                    course.setOrgId(UserContext.orgId());
                    course.setName(name);
                    course.setStatus("ACTIVE");
                    course.setCreatedAt(LocalDateTime.now());
                }
                if (!text(row, "category").isEmpty()) course.setCategory(text(row, "category"));
                if (!text(row, "level").isEmpty()) course.setLevel(text(row, "level"));
                if (!text(row, "ageRange").isEmpty()) course.setAgeRange(text(row, "ageRange"));
                if (!text(row, "totalLessons").isEmpty()) {
                    course.setTotalLessons(Math.max(0, intOf(text(row, "totalLessons"))));
                }
                if (!text(row, "description").isEmpty()) course.setDescription(text(row, "description"));
                course.setUpdatedAt(LocalDateTime.now());
                if (isNew) {
                    courseMapper.insert(course);
                    created++;
                } else {
                    courseMapper.updateById(course);
                    updated++;
                }
            } catch (Exception e) {
                errors.add(error(i, e));
            }
        }
        return Result.ok(summary(rows.size(), created, updated, errors, Map.of()));
    }

    @PostMapping("/classes")
    public Result<Map<String, Object>> classes(@RequestBody RowRequest request) {
        requireManager();
        List<Map<String, Object>> rows = rows(request);
        int created = 0;
        int updated = 0;
        List<Map<String, Object>> errors = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) {
            try {
                ClassSave save = saveClass(rows.get(i));
                if (save.created()) {
                    created++;
                } else {
                    updated++;
                }
            } catch (Exception e) {
                errors.add(error(i, e));
            }
        }
        return Result.ok(summary(rows.size(), created, updated, errors, Map.of()));
    }

    /**
     * 班级 + 排课一次导入：班级不存在则创建，并按星期批量生成课次
     */
    @PostMapping("/class-schedules")
    public Result<Map<String, Object>> classSchedules(@RequestBody RowRequest request) {
        requireManager();
        List<Map<String, Object>> rows = rows(request);
        int created = 0;
        int updated = 0;
        int lessonsCreated = 0;
        List<Map<String, Object>> errors = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) {
            try {
                ClassSave save = saveClass(rows.get(i));
                if (save.created()) {
                    created++;
                } else {
                    updated++;
                }
                lessonsCreated += createLessons(save.clazz(), rows.get(i));
            } catch (Exception e) {
                errors.add(error(i, e));
            }
        }
        return Result.ok(summary(rows.size(), created, updated, errors,
                Map.of("lessonsCreated", lessonsCreated)));
    }

    public record ClassSave(EduClass clazz, boolean created) {
    }

    private ClassSave saveClass(Map<String, Object> row) {
        String name = text(row, "name");
        if (name.isEmpty()) {
            name = text(row, "className");
        }
        if (name.isEmpty()) {
            throw new BizException("班级名称不能为空");
        }
        EduClass clazz = classMapper.selectOne(new LambdaQueryWrapper<EduClass>()
                .eq(EduClass::getOrgId, UserContext.orgId())
                .eq(EduClass::getName, name)
                .last("limit 1"));
        boolean isNew = clazz == null;
        if (isNew) {
            clazz = new EduClass();
            clazz.setOrgId(UserContext.orgId());
            clazz.setName(name);
            clazz.setStudentCount(0);
        }
        String teacherName = text(row, "teacherName");
        if (!teacherName.isEmpty()) {
            SysUser teacher = findUserByName(teacherName);
            if (teacher == null) {
                throw new BizException("找不到老师：" + teacherName);
            }
            clazz.setTeacherId(teacher.getId());
        }
        if (!text(row, "courseName").isEmpty()) {
            String courseName = text(row, "courseName");
            clazz.setCourseName(courseName);
            Course course = courseMapper.selectOne(new LambdaQueryWrapper<Course>()
                    .eq(Course::getOrgId, UserContext.orgId())
                    .eq(Course::getName, courseName)
                    .last("limit 1"));
            if (course != null) {
                clazz.setCourseId(course.getId());
            }
        }
        if (!text(row, "unitName").isEmpty()) {
            clazz.setUnitName(text(row, "unitName"));
        }
        if (!text(row, "scheduleText").isEmpty()) {
            clazz.setScheduleText(text(row, "scheduleText"));
        }
        if (isNew) {
            classMapper.insert(clazz);
        } else {
            classMapper.updateById(clazz);
        }
        return new ClassSave(clazz, isNew);
    }

    private int createLessons(EduClass clazz, Map<String, Object> row) {
        String startText = text(row, "startDate");
        if (startText.isEmpty()) {
            startText = text(row, "lessonDate");
        }
        LocalDate start = startText.isEmpty() ? LocalDate.now() : parseDate(startText, "开始日期");

        String weekdayText = text(row, "weekdays");
        if (weekdayText.isEmpty()) {
            weekdayText = clazz.getScheduleText();
        }
        List<Integer> weekdays = parseWeekdays(weekdayText);

        String startTime = text(row, "startTime");
        if (startTime.isEmpty()) {
            Matcher matcher = Pattern.compile("(\\d{1,2})[:：](\\d{2})")
                    .matcher(text(row, "scheduleText").isEmpty()
                            ? String.valueOf(clazz.getScheduleText()) : text(row, "scheduleText"));
            if (matcher.find()) {
                startTime = String.format("%02d:%s", Integer.parseInt(matcher.group(1)), matcher.group(2));
            }
        }
        if (startTime.isEmpty()) {
            startTime = "18:00";
        }
        String endTime = text(row, "endTime");
        if (endTime.isEmpty()) {
            endTime = plusHour(startTime);
        }
        String unitName = text(row, "unitName").isEmpty() ? clazz.getUnitName() : text(row, "unitName");
        int weeks = text(row, "weeks").isEmpty() ? 8 : Math.min(Math.max(1, intOf(text(row, "weeks"))), 26);

        int count = 0;
        if (weekdays.isEmpty()) {
            if (!lessonExists(clazz.getId(), start, startTime)) {
                lessonMapper.insert(buildLesson(clazz, start, startTime, endTime, unitName));
                count++;
            }
            return count;
        }
        LocalDate end = start.plusWeeks(weeks).minusDays(1);
        for (LocalDate day = start; !day.isAfter(end); day = day.plusDays(1)) {
            if (!weekdays.contains(day.getDayOfWeek().getValue())) {
                continue;
            }
            if (lessonExists(clazz.getId(), day, startTime)) {
                continue;
            }
            lessonMapper.insert(buildLesson(clazz, day, startTime, endTime, unitName));
            count++;
        }
        return count;
    }

    private boolean lessonExists(Long classId, LocalDate date, String startTime) {
        return lessonMapper.selectCount(new LambdaQueryWrapper<Lesson>()
                .eq(Lesson::getOrgId, UserContext.orgId())
                .eq(Lesson::getClassId, classId)
                .eq(Lesson::getLessonDate, date)
                .eq(Lesson::getStartTime, startTime)) > 0;
    }

    private Lesson buildLesson(EduClass clazz, LocalDate date, String startTime,
                               String endTime, String unitName) {
        Lesson lesson = new Lesson();
        lesson.setOrgId(UserContext.orgId());
        lesson.setCampusId(clazz.getCampusId());
        lesson.setClassId(clazz.getId());
        // 课程名和排课 / 调课入口走同一取数方法，只按班级当前课程写快照
        LessonCourseService.CourseSnapshot course = lessonCourseService.of(clazz);
        lesson.setCourseId(course.courseId());
        lesson.setCourseName(course.courseName());
        lesson.setUnitName(unitName);
        lesson.setLessonDate(date);
        lesson.setStartTime(startTime);
        lesson.setEndTime(endTime);
        lesson.setTeacherId(clazz.getTeacherId());
        lesson.setStatus("PLANNED");
        return lesson;
    }

    private List<Integer> parseWeekdays(String text) {
        String source = text == null ? "" : text;
        Map<Character, Integer> chinese = new LinkedHashMap<>();
        chinese.put('一', 1);
        chinese.put('二', 2);
        chinese.put('三', 3);
        chinese.put('四', 4);
        chinese.put('五', 5);
        chinese.put('六', 6);
        chinese.put('日', 7);
        chinese.put('天', 7);
        Set<Integer> days = new LinkedHashSet<>();
        boolean hasChinese = source.chars().anyMatch(ch -> chinese.containsKey((char) ch));
        if (hasChinese) {
            for (char ch : source.toCharArray()) {
                Integer day = chinese.get(ch);
                if (day != null) {
                    days.add(day);
                }
            }
        } else {
            Matcher matcher = Pattern.compile("\\d+").matcher(source);
            while (matcher.find()) {
                int day = Integer.parseInt(matcher.group());
                if (day >= 1 && day <= 7) {
                    days.add(day);
                }
            }
        }
        return new ArrayList<>(days);
    }

    private String plusHour(String time) {
        try {
            String[] parts = time.split(":");
            int hour = Math.min(23, Integer.parseInt(parts[0]) + 1);
            return String.format("%02d:%s", hour, parts[1]);
        } catch (Exception e) {
            return "19:00";
        }
    }

    @PostMapping("/students")
    public Result<Map<String, Object>> students(@RequestBody RowRequest request) {
        requireManager();
        List<Map<String, Object>> rows = rows(request);
        int created = 0;
        int updated = 0;
        int parentAccounts = 0;
        List<Map<String, Object>> errors = new ArrayList<>();
        Set<Long> touchedClasses = new HashSet<>();
        for (int i = 0; i < rows.size(); i++) {
            try {
                Map<String, Object> row = rows.get(i);
                String name = text(row, "name");
                if (name.isEmpty()) {
                    throw new BizException("学员姓名不能为空");
                }
                String phone = text(row, "parentPhone");
                Student student = phone.isEmpty() ? null : studentMapper.selectOne(new LambdaQueryWrapper<Student>()
                        .eq(Student::getOrgId, UserContext.orgId())
                        .eq(Student::getName, name)
                        .eq(Student::getParentPhone, phone)
                        .last("limit 1"));
                boolean isNew = student == null;
                if (isNew) {
                    student = new Student();
                    student.setOrgId(UserContext.orgId());
                    student.setCampusId(campusService.currentCampusId());
                    student.setName(name);
                    student.setAvatarColor(pickColor(name));
                    student.setCreatedAt(LocalDateTime.now());
                }
                String className = text(row, "className");
                if (!className.isEmpty()) {
                    EduClass clazz = findOrCreateClass(className);
                    boolean classChanged = isNew || !Objects.equals(student.getClassId(), clazz.getId());
                    if (classChanged && clazz.getCapacity() != null && clazz.getCapacity() > 0) {
                        long current = studentMapper.selectCount(new LambdaQueryWrapper<Student>()
                                .eq(Student::getOrgId, UserContext.orgId())
                                .eq(Student::getClassId, clazz.getId())
                                .eq(Student::getStatus, "ACTIVE")
                                .ne(!isNew && student.getId() != null, Student::getId, student.getId()));
                        if (current >= clazz.getCapacity()) {
                            throw new BizException("班级「" + clazz.getName() + "」已满（满班 "
                                    + clazz.getCapacity() + " 人），请先调整满班人数或换班后再导入");
                        }
                    }
                    if (classChanged) {
                        touchedClasses.add(clazz.getId());
                        if (student.getClassId() != null) {
                            touchedClasses.add(student.getClassId());
                        }
                    }
                    student.setClassId(clazz.getId());
                }
                if (!text(row, "gender").isEmpty()) {
                    student.setGender(text(row, "gender"));
                }
                if (!text(row, "birthday").isEmpty()) {
                    student.setBirthday(parseDate(text(row, "birthday"), "生日"));
                }
                if (!text(row, "parentName").isEmpty()) {
                    student.setParentName(text(row, "parentName"));
                }
                if (!phone.isEmpty()) {
                    student.setParentPhone(phone);
                }
                String status = text(row, "status");
                student.setStatus(status.isEmpty() ? (isNew ? "ACTIVE" : student.getStatus()) : statusOf(status));
                if (!text(row, "totalLessons").isEmpty()) {
                    student.setTotalLessons(Math.max(0, intOf(text(row, "totalLessons"))));
                }
                if (!text(row, "usedLessons").isEmpty()) {
                    student.setUsedLessons(Math.max(0, intOf(text(row, "usedLessons"))));
                }
                if (!text(row, "enrollEndDate").isEmpty()) {
                    student.setEnrollEndDate(parseDate(text(row, "enrollEndDate"), "到期日"));
                }
                if (!text(row, "rankLevel").isEmpty()) {
                    student.setRankLevel(text(row, "rankLevel"));
                }
                if (isNew) {
                    if (student.getTotalLessons() == null) student.setTotalLessons(0);
                    if (student.getUsedLessons() == null) student.setUsedLessons(0);
                    if (student.getStatus() == null) student.setStatus("ACTIVE");
                    studentMapper.insert(student);
                    created++;
                } else {
                    studentMapper.updateById(student);
                    updated++;
                }
                Map<String, Object> account = parentAccountService.ensure(student);
                if (Boolean.TRUE.equals(account.get("created"))) {
                    parentAccounts++;
                }
            } catch (Exception e) {
                errors.add(error(i, e));
            }
        }
        for (Long classId : touchedClasses) {
            refreshClassCount(classId);
        }
        return Result.ok(summary(rows.size(), created, updated, errors, Map.of("parentAccounts", parentAccounts)));
    }

    @PostMapping("/users")
    public Result<Map<String, Object>> users(@RequestBody RowRequest request) {
        requireManager();
        List<Map<String, Object>> rows = rows(request);
        int created = 0;
        int updated = 0;
        List<Map<String, Object>> errors = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) {
            try {
                Map<String, Object> row = rows.get(i);
                String name = text(row, "name");
                String phone = text(row, "phone");
                String username = text(row, "username");
                if (username.isEmpty()) {
                    username = phone;
                }
                if (name.isEmpty()) {
                    throw new BizException("姓名不能为空");
                }
                if (username.isEmpty()) {
                    throw new BizException("账号或手机号不能为空");
                }
                String role = roleOf(text(row, "role"));
                String password = text(row, "password");
                if (password.isEmpty()) {
                    password = "123456";
                }
                if (password.length() < 6) {
                    throw new BizException("密码至少 6 位");
                }
                SysUser existing = userMapper.selectOne(new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getOrgId, UserContext.orgId())
                        .eq(SysUser::getUsername, username)
                        .last("limit 1"));
                if (existing != null) {
                    existing.setName(name);
                    existing.setRole(role);
                    if (!phone.isEmpty()) existing.setPhone(phone);
                    if (!text(row, "title").isEmpty()) existing.setTitle(text(row, "title"));
                    userMapper.updateById(existing);
                    updated++;
                    continue;
                }
                SysUser duplicate = userMapper.selectOne(new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getUsername, username).last("limit 1"));
                if (duplicate != null) {
                    throw new BizException("登录账号已被占用：" + username);
                }
                SysUser user = new SysUser();
                user.setOrgId(UserContext.orgId());
                user.setCampusId(campusService.currentCampusId());
                user.setName(name);
                user.setUsername(username);
                user.setPassword(PasswordUtil.encode(password, username + "-salt"));
                user.setRole(role);
                user.setPhone(phone);
                user.setTitle(text(row, "title").isEmpty() ? roleName(role) : text(row, "title"));
                user.setStatus("ACTIVE");
                user.setCreatedAt(LocalDateTime.now());
                userMapper.insert(user);
                created++;
            } catch (Exception e) {
                errors.add(error(i, e));
            }
        }
        return Result.ok(summary(rows.size(), created, updated, errors, Map.of()));
    }

    private void requireManager() {
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin()) {
            throw new BizException(403, "仅校长或平台管理员可导入数据");
        }
    }

    private List<Map<String, Object>> rows(RowRequest request) {
        if (request == null || request.rows() == null || request.rows().isEmpty()) {
            throw new BizException("没有可导入的数据，请先粘贴或上传 CSV");
        }
        if (request.rows().size() > 500) {
            throw new BizException("单次最多导入 500 行，请分批处理");
        }
        return request.rows();
    }

    private EduClass findOrCreateClass(String name) {
        EduClass clazz = classMapper.selectOne(new LambdaQueryWrapper<EduClass>()
                .eq(EduClass::getOrgId, UserContext.orgId())
                .eq(EduClass::getName, name)
                .last("limit 1"));
        if (clazz != null) {
            return clazz;
        }
        clazz = new EduClass();
        clazz.setOrgId(UserContext.orgId());
        clazz.setCampusId(campusService.currentCampusId());
        clazz.setName(name);
        clazz.setStudentCount(0);
        classMapper.insert(clazz);
        return clazz;
    }

    private SysUser findUserByName(String name) {
        return userMapper.selectOne(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getOrgId, UserContext.orgId())
                .eq(SysUser::getRole, "TEACHER")
                .eq(SysUser::getName, name)
                .last("limit 1"));
    }

    private void refreshClassCount(Long classId) {
        EduClass clazz = classMapper.selectById(classId);
        if (clazz == null) {
            return;
        }
        long count = studentMapper.selectCount(new LambdaQueryWrapper<Student>()
                .eq(Student::getClassId, classId)
                .eq(Student::getOrgId, UserContext.orgId())
                // 班级人数只计在读学员
                .eq(Student::getStatus, "ACTIVE"));
        clazz.setStudentCount((int) count);
        classMapper.updateById(clazz);
    }

    private String statusOf(String raw) {
        return switch (raw) {
            case "在读", "ACTIVE" -> "ACTIVE";
            case "风险", "续费风险", "RISK" -> "RISK";
            case "流失", "已流失", "LOST" -> "LOST";
            default -> "ACTIVE";
        };
    }

    private String roleOf(String raw) {
        return switch (raw) {
            case "校长", "BOSS", "boss" -> "BOSS";
            case "招生顾问", "销售", "SALES", "sales" -> "SALES";
            case "老师", "教师", "TEACHER", "teacher" -> "TEACHER";
            default -> throw new BizException("无法识别的角色：" + raw + "（可填 校长 / 招生顾问 / 老师）");
        };
    }

    private String roleName(String role) {
        return switch (role) {
            case "BOSS" -> "校长";
            case "SALES" -> "招生顾问";
            case "TEACHER" -> "老师";
            default -> role;
        };
    }

    private LocalDate parseDate(String text, String label) {
        try {
            return LocalDate.parse(text.replace("/", "-").replace(".", "-"));
        } catch (Exception e) {
            throw new BizException(label + "格式应为 2026-09-01：" + text);
        }
    }

    private int intOf(String text) {
        try {
            return (int) Math.round(Double.parseDouble(text));
        } catch (Exception e) {
            return 0;
        }
    }

    private String pickColor(String name) {
        String[] colors = {"#17524A", "#C0452F", "#2E7D5B", "#A96B2A", "#3E5C76", "#7A4E48"};
        int index = name == null ? 0 : Math.abs(name.hashCode()) % colors.length;
        return colors[index];
    }

    private String text(Map<String, Object> row, String key) {
        if (row == null) {
            return "";
        }
        Object value = row.get(key);
        return value == null ? "" : String.valueOf(value).trim();
    }

    private Map<String, Object> error(int index, Exception e) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("row", index + 2);
        item.put("message", e.getMessage() == null ? "导入失败" : e.getMessage());
        return item;
    }

    private Map<String, Object> summary(int total, int created, int updated,
                                       List<Map<String, Object>> errors, Map<String, Object> extra) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", total);
        result.put("created", created);
        result.put("updated", updated);
        result.put("failed", errors.size());
        result.put("errors", errors);
        result.putAll(extra);
        return result;
    }
}
