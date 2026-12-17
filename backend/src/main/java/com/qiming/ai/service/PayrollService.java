package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.entity.Attendance;
import com.qiming.ai.entity.EduMakeupLesson;
import com.qiming.ai.entity.EduTeacherPayroll;
import com.qiming.ai.entity.Lesson;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.AttendanceMapper;
import com.qiming.ai.mapper.EduMakeupLessonMapper;
import com.qiming.ai.mapper.EduTeacherPayrollMapper;
import com.qiming.ai.mapper.LessonMapper;
import com.qiming.ai.mapper.SysUserMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * P1-11 教师课酬与工资结算。
 *
 * 规则：机构级默认规则存 org_setting.setting_key = payroll_rule，
 * 老师级覆盖存 payroll_rule_teacher_{teacherId}，值都是
 * {"ruleType":"LESSON","unitPrice":120.00,"effectiveFrom":"2026-01"}。
 * 生成时先取老师覆盖（未到生效月份或没配就用机构默认，再没有就用内置默认 100 元 / 课时）。
 *
 * 统计口径（都只统计该老师当月 status = FINISHED 的课次，即真正上完的课）：
 * - 课时数：该月已结束课次条数；
 * - 课消节数：上述课次里考勤为 PRESENT / LATE 的「学员 × 课次」去重对数，
 *   与结课扣课时口径一致（到课学员每课次消 1 节课时，请假不消课），
 *   因此按课消与按到课人次在 1 人 1 课次消 1 课时的口径下数值相同，
 *   后续若出现按倍数核销，以课时流水 DEDUCT 为准更准确；
 * - 到课人次：上述课次里考勤为 PRESENT + LATE 的条数（ABSENT / LEAVE 不计）。
 */
@Service
@RequiredArgsConstructor
public class PayrollService {

    public static final String RULE_LESSON = "LESSON";
    public static final String RULE_CONSUMED = "CONSUMED";
    public static final String RULE_ATTENDANCE = "ATTENDANCE";
    public static final List<String> RULE_TYPES = List.of(RULE_LESSON, RULE_CONSUMED, RULE_ATTENDANCE);

    /** 机构级默认规则 */
    public static final String KEY_ORG_RULE = "payroll_rule";
    /** 老师级覆盖规则前缀，完整 key = payroll_rule_teacher_{teacherId} */
    public static final String KEY_TEACHER_RULE_PREFIX = "payroll_rule_teacher_";

    public static final String STATUS_DRAFT = "DRAFT";
    public static final String STATUS_PENDING_REVIEW = "PENDING_REVIEW";
    public static final String STATUS_CONFIRMED = "CONFIRMED";
    public static final String STATUS_PAID = "PAID";
    public static final String STATUS_VOID = "VOID";
    public static final String STATUS_SUPERSEDED = "SUPERSEDED";
    public static final List<String> STATUSES = List.of(STATUS_DRAFT, STATUS_PENDING_REVIEW,
            STATUS_CONFIRMED, STATUS_PAID, STATUS_VOID, STATUS_SUPERSEDED);

    public static final String LESSON_CLASS = "CLASS";
    public static final String LESSON_ONE_ON_ONE = "ONE_ON_ONE";

    private static final BigDecimal DEFAULT_UNIT_PRICE = new BigDecimal("100");
    /** 1对1 未单独配置单价时的默认系数：1对1 人效成本高于班级课 */
    private static final BigDecimal DEFAULT_ONE_ON_ONE_COEFFICIENT = new BigDecimal("1.5");
    private static final BigDecimal MAX_UNIT_PRICE = new BigDecimal("100000");
    private static final BigDecimal MAX_AMOUNT = new BigDecimal("10000000");

    private final SettingService settingService;
    private final EduTeacherPayrollMapper payrollMapper;
    private final LessonMapper lessonMapper;
    private final AttendanceMapper attendanceMapper;
    private final SysUserMapper userMapper;
    private final EduMakeupLessonMapper makeupLessonMapper;
    private final ObjectMapper objectMapper;
    private final MonthCloseService monthCloseService;
    private final MessageService messageService;

    /** 规则内容：计费口径、单价、1对1 单价（可空）与生效月份（yyyy-MM） */
    public record Rule(String ruleType, BigDecimal unitPrice, BigDecimal oneOnOneUnitPrice,
                       String effectiveFrom) {
    }

    /**
     * 规则视图：机构默认规则 + 指定老师（可选）的覆盖规则
     */
    public Map<String, Object> rules(Long orgId, Long teacherId) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("teacherId", teacherId);
        result.put("org", ruleView(orgRule(orgId)));
        Rule override = teacherId == null ? null : teacherRule(orgId, teacherId);
        result.put("teacher", override == null ? null : ruleView(override));
        return result;
    }

    /**
     * 保存规则：teacherId 为空写机构默认，否则写老师覆盖
     */
    public Map<String, Object> saveRules(Long orgId, Long teacherId, Map<String, Object> body) {
        // 空对象不能当成「恢复默认」静默写入，避免误操作把计酬规则重置
        if (body == null || (!body.containsKey("ruleType") && !body.containsKey("unitPrice")
                && !body.containsKey("oneOnOneUnitPrice"))) {
            throw new BizException("请填写计酬口径或单价");
        }
        Rule rule = normalizeRule(body);        String key = teacherId == null ? KEY_ORG_RULE : KEY_TEACHER_RULE_PREFIX + teacherId;
        settingService.saveValue(orgId, key, toJson(rule));
        return rules(orgId, teacherId);
    }

    /**
     * 按月生成课酬表：同 teacher + month 唯一，重复生成覆盖 DRAFT，已 CONFIRMED 的跳过并返回原因
     */
    public Map<String, Object> generate(Long orgId, Long userId, String month) {
        YearMonth ym = parseMonth(month);
        String monthKey = ym.toString();
        // 月结后锁定月不能再生成 / 覆盖课酬，更正只能走冲正 + 补发
        monthCloseService.assertPayrollWritable(monthKey, "生成课酬");
        List<Lesson> lessons = lessonMapper.selectList(new LambdaQueryWrapper<Lesson>()
                .eq(Lesson::getOrgId, orgId)
                .eq(Lesson::getStatus, "FINISHED")
                .between(Lesson::getLessonDate, ym.atDay(1), ym.atEndOfMonth())
                .isNotNull(Lesson::getTeacherId));
        Map<Long, Lesson> lessonIndex = lessons.stream()
                .collect(Collectors.toMap(Lesson::getId, lesson -> lesson, (a, b) -> a));
        List<Attendance> attendances = lessons.isEmpty() ? List.of()
                : attendanceMapper.selectList(new LambdaQueryWrapper<Attendance>()
                .in(Attendance::getLessonId, lessons.stream().map(Lesson::getId).toList()));
        // 班级课与 1对1 分行计价：同一老师同月可能同时存在两条课酬
        Set<Long> makeupLessonIds = makeupLessonIdsOf(lessons);
        Map<String, List<Lesson>> grouped = lessons.stream()
                .collect(Collectors.groupingBy(lesson -> lesson.getTeacherId() + "#" + lessonType(lesson, makeupLessonIds)));
        Set<Long> teacherIds = lessons.stream().map(Lesson::getTeacherId).collect(Collectors.toSet());
        Map<Long, String> names = userNames(orgId, teacherIds);
        LocalDateTime now = LocalDateTime.now();
        int created = 0;
        int updated = 0;
        int superseded = 0;
        List<Map<String, Object>> skipped = new ArrayList<>();
        for (Map.Entry<String, List<Lesson>> entry : grouped.entrySet()) {
            String[] keyParts = entry.getKey().split("#");
            Long teacherId = Long.valueOf(keyParts[0]);
            String lessonType = keyParts[1];
            List<Lesson> groupLessons = entry.getValue();
            Set<Long> groupLessonIds = groupLessons.stream().map(Lesson::getId).collect(Collectors.toSet());
            int attendanceCount = 0;
            Set<String> consumedPairs = new HashSet<>();
            for (Attendance record : attendances) {
                if (!groupLessonIds.contains(record.getLessonId())) {
                    continue;
                }
                if (!"PRESENT".equals(record.getStatus()) && !"LATE".equals(record.getStatus())) {
                    continue;
                }
                attendanceCount++;
                consumedPairs.add(record.getLessonId() + "#" + record.getStudentId());
            }
            int lessonCount = groupLessons.size();
            int consumedCount = consumedPairs.size();
            Rule rule = effectiveRule(orgId, teacherId, ym, lessonType);
            int base = baseCount(rule.ruleType(), lessonCount, consumedCount, attendanceCount);
            BigDecimal amount = rule.unitPrice().multiply(BigDecimal.valueOf(base))
                    .setScale(2, RoundingMode.HALF_UP);

            EduTeacherPayroll latest = latestVersion(orgId, teacherId, monthKey, lessonType);
            if (latest != null && STATUS_PAID.equals(latest.getStatus())) {
                skipped.add(skipItem(teacherId, names, lessonType,
                        "该月已发放，不能覆盖重算；如需更正请走「冲正 + 补发」"));
                continue;
            }
            if (latest != null && STATUS_VOID.equals(latest.getStatus())) {
                // 已作废的版本是审计留痕，重算不能再覆盖成「已被替代」
                skipped.add(skipItem(teacherId, names, lessonType,
                        "该月课酬已作废，重算不覆盖作废记录；如需恢复请重新生成或走补发"));
                continue;
            }
            boolean createNewVersion = latest != null
                    && (STATUS_CONFIRMED.equals(latest.getStatus()) || STATUS_SUPERSEDED.equals(latest.getStatus()));
            if (createNewVersion) {
                // 已确认的版本不覆盖：生成新版本，旧版置 SUPERSEDED；
                // 已经是 SUPERSEDED 的历史版本金额与课时必须冻结，只链接新版本，不再改写
                EduTeacherPayroll version = new EduTeacherPayroll();
                version.setOrgId(orgId);
                version.setTeacherId(teacherId);
                version.setPayMonth(monthKey);
                version.setLessonType(lessonType);
                version.setVersion(maxVersion(orgId, teacherId, monthKey, lessonType) + 1);
                version.setParentId(latest.getParentId() == null ? latest.getId() : latest.getParentId());
                version.setStatus(STATUS_DRAFT);
                version.setCreatedAt(now);
                fillCalculation(version, rule, lessonCount, consumedCount, attendanceCount, amount, userId, now);
                payrollMapper.insert(version);
                if (!STATUS_SUPERSEDED.equals(latest.getStatus())) {
                    latest.setStatus(STATUS_SUPERSEDED);
                    latest.setSupersededById(version.getId());
                    latest.setUpdatedAt(now);
                    payrollMapper.updateById(latest);
                    superseded++;
                }
                created++;
                continue;
            }
            boolean insert = latest == null;
            EduTeacherPayroll record = insert ? new EduTeacherPayroll() : latest;
            if (insert) {
                record.setOrgId(orgId);
                record.setTeacherId(teacherId);
                record.setPayMonth(monthKey);
                record.setLessonType(lessonType);
                record.setVersion(Math.max(1, maxVersion(orgId, teacherId, monthKey, lessonType) + 1));
                record.setStatus(STATUS_DRAFT);
                record.setCreatedAt(now);
            }
            fillCalculation(record, rule, lessonCount, consumedCount, attendanceCount, amount, userId, now);
            if (insert) {
                payrollMapper.insert(record);
                record.setParentId(record.getId());
                payrollMapper.updateById(record);
                created++;
            } else {
                payrollMapper.updateById(record);
                updated++;
            }
        }
        Map<String, Object> result = view(orgId, monthKey);
        result.put("created", created);
        result.put("updated", updated);
        result.put("superseded", superseded);
        result.put("skipped", skipped);
        return result;
    }

    private void fillCalculation(EduTeacherPayroll record, Rule rule, int lessonCount, int consumedCount,
                                 int attendanceCount, BigDecimal amount, Long userId, LocalDateTime now) {
        record.setRuleType(rule.ruleType());
        record.setUnitPrice(rule.unitPrice());
        record.setLessonCount(lessonCount);
        record.setConsumedCount(consumedCount);
        record.setAttendanceCount(attendanceCount);
        record.setAmount(amount);
        record.setUpdatedBy(userId);
        record.setUpdatedAt(now);
    }

    /**
     * 补课单关联的课次 id：这些课次一律按班级课计价，不再按 1对1 溢价
     */
    private Set<Long> makeupLessonIdsOf(List<Lesson> lessons) {
        if (lessons.isEmpty()) {
            return Set.of();
        }
        List<EduMakeupLesson> makeups = makeupLessonMapper.selectList(
                new LambdaQueryWrapper<EduMakeupLesson>()
                        .eq(EduMakeupLesson::getOrgId, lessons.get(0).getOrgId())
                        .in(EduMakeupLesson::getLessonId,
                                lessons.stream().map(Lesson::getId).filter(Objects::nonNull).toList()));
        return makeups.stream().map(EduMakeupLesson::getLessonId)
                .filter(Objects::nonNull).collect(Collectors.toSet());
    }

    private EduTeacherPayroll latestVersion(Long orgId, Long teacherId, String monthKey, String lessonType) {
        return payrollMapper.selectOne(new LambdaQueryWrapper<EduTeacherPayroll>()
                .eq(EduTeacherPayroll::getOrgId, orgId)
                .eq(EduTeacherPayroll::getTeacherId, teacherId)
                .eq(EduTeacherPayroll::getPayMonth, monthKey)
                .eq(EduTeacherPayroll::getLessonType, lessonType)
                // 补发 / 冲正补发单不参与重算，重算只能滚动正常课酬版本
                .and(w -> w.eq(EduTeacherPayroll::getSupplement, 0).or().isNull(EduTeacherPayroll::getSupplement))
                .orderByDesc(EduTeacherPayroll::getVersion)
                .last("limit 1"));
    }

    /**
     * 该老师 + 月 + 课型的最大版本号（含补发单）：
     * 版本号是幂等键，生成正常版本与补发单都不能复用已占用的版本，避免出现两条同号记录
     */
    private int maxVersion(Long orgId, Long teacherId, String monthKey, String lessonType) {
        List<EduTeacherPayroll> rows = payrollMapper.selectList(new LambdaQueryWrapper<EduTeacherPayroll>()
                .eq(EduTeacherPayroll::getOrgId, orgId)
                .eq(EduTeacherPayroll::getTeacherId, teacherId)
                .eq(EduTeacherPayroll::getPayMonth, monthKey)
                .eq(EduTeacherPayroll::getLessonType, lessonType));
        return rows.stream().mapToInt(row -> nz(row.getVersion())).max().orElse(0);
    }

    private Map<String, Object> skipItem(Long teacherId, Map<Long, String> names, String lessonType, String reason) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("teacherId", teacherId);
        item.put("teacherName", names.getOrDefault(teacherId, ""));
        item.put("lessonType", lessonType);
        item.put("reason", reason);
        return item;
    }

    private String lessonType(Lesson lesson) {
        return lessonType(lesson, java.util.Set.of());
    }

    /**
     * 计价课型：只有「明确是 1对1 学员课」才按 1对1 单价，补课与试听不能吃到 1对1 溢价。
     * 班级课（classId 非空）、补课单关联课次、试听课次、没有绑定学员的课次都按班级课计价。
     */
    private String lessonType(Lesson lesson, java.util.Set<Long> makeupLessonIds) {
        if (lesson.getClassId() != null) {
            return LESSON_CLASS;
        }
        if (lesson.getId() != null && makeupLessonIds.contains(lesson.getId())) {
            return LESSON_CLASS;
        }
        String title = (lesson.getCourseName() == null ? "" : lesson.getCourseName())
                + (lesson.getUnitName() == null ? "" : lesson.getUnitName());
        if (title.contains("试听")) {
            return LESSON_CLASS;
        }
        return lesson.getStudentId() != null ? LESSON_ONE_ON_ONE : LESSON_CLASS;
    }

    /**
     * 月度课酬列表与合计
     */
    public Map<String, Object> view(Long orgId, String month) {
        YearMonth ym = parseMonth(month);
        String monthKey = ym.toString();
        List<EduTeacherPayroll> rows = payrollMapper.selectList(new LambdaQueryWrapper<EduTeacherPayroll>()
                .eq(EduTeacherPayroll::getOrgId, orgId)
                .eq(EduTeacherPayroll::getPayMonth, monthKey)
                .orderByAsc(EduTeacherPayroll::getTeacherId));
        Set<Long> userIds = new LinkedHashSet<>();
        for (EduTeacherPayroll row : rows) {
            if (row.getTeacherId() != null) {
                userIds.add(row.getTeacherId());
            }
            if (row.getUpdatedBy() != null) {
                userIds.add(row.getUpdatedBy());
            }
        }
        Map<Long, String> names = userNames(orgId, userIds);
        List<Map<String, Object>> items = new ArrayList<>();
        BigDecimal totalAmount = BigDecimal.ZERO;
        int totalLessons = 0;
        int totalConsumed = 0;
        int totalAttendance = 0;
        int confirmed = 0;
        int paid = 0;
        int pendingReview = 0;
        int draft = 0;
        for (EduTeacherPayroll row : rows) {
            items.add(rowView(row, names));
            // 作废 / 被替代版本不进入合计，冲正单（负数）正常参与合计
            if (STATUS_VOID.equals(row.getStatus()) || STATUS_SUPERSEDED.equals(row.getStatus())) {
                continue;
            }
            totalAmount = totalAmount.add(nz(row.getAmount()));
            totalLessons += nz(row.getLessonCount());
            totalConsumed += nz(row.getConsumedCount());
            totalAttendance += nz(row.getAttendanceCount());
            if (STATUS_CONFIRMED.equals(row.getStatus())) {
                confirmed++;
            } else if (STATUS_PAID.equals(row.getStatus())) {
                paid++;
            } else if (STATUS_PENDING_REVIEW.equals(row.getStatus())) {
                pendingReview++;
            } else if (STATUS_DRAFT.equals(row.getStatus())) {
                draft++;
            }
        }
        long teacherCount = rows.stream().map(EduTeacherPayroll::getTeacherId).filter(Objects::nonNull).distinct().count();
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("teacherCount", teacherCount);
        summary.put("recordCount", rows.size());
        summary.put("confirmedCount", confirmed + paid);
        summary.put("paidCount", paid);
        summary.put("pendingReviewCount", pendingReview);
        summary.put("draftCount", draft);
        summary.put("voidCount", rows.stream().filter(r -> STATUS_VOID.equals(r.getStatus())).count());
        summary.put("supersededCount", rows.stream().filter(r -> STATUS_SUPERSEDED.equals(r.getStatus())).count());
        summary.put("lessonCount", totalLessons);
        summary.put("consumedCount", totalConsumed);
        summary.put("attendanceCount", totalAttendance);
        summary.put("totalAmount", totalAmount.setScale(2, RoundingMode.HALF_UP));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("month", monthKey);
        result.put("summary", summary);
        result.put("items", items);
        return result;
    }

    /**
     * 单条课酬详情：深链、刷新与分享都能直接按 id 读取
     */
    public Map<String, Object> detail(Long orgId, Long id) {
        EduTeacherPayroll record = id == null ? null : payrollMapper.selectById(id);
        if (record == null || !Objects.equals(record.getOrgId(), orgId)) {
            throw new BizException(404, "课酬记录不存在");
        }
        Set<Long> userIds = new LinkedHashSet<>();
        if (record.getTeacherId() != null) {
            userIds.add(record.getTeacherId());
        }
        if (record.getUpdatedBy() != null) {
            userIds.add(record.getUpdatedBy());
        }
        return rowView(record, userNames(orgId, userIds));
    }

    /**
     * 删除误生成 / 测试用的课酬记录：已确认的记录必须先撤回，删除后重新生成即可
     */
    public Map<String, Object> delete(Long orgId, Long id) {
        EduTeacherPayroll record = id == null ? null : payrollMapper.selectById(id);
        if (record == null || !Objects.equals(record.getOrgId(), orgId)) {
            throw new BizException(404, "课酬记录不存在");
        }
        // 锁定月禁止删除：删除后重新生成会改变已锁定月的课酬口径
        monthCloseService.assertPayrollWritable(record.getPayMonth(), "删除课酬");
        if (!List.of(STATUS_DRAFT, STATUS_VOID).contains(record.getStatus())) {
            throw new BizException("只有待提交或已作废的课酬记录可以删除，已确认 / 已发放请先作废或冲正");
        }
        payrollMapper.deleteById(id);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("deleted", true);
        result.put("id", id);
        return result;
    }

    /**
     * 复核：改金额 / 备注 / 状态，记录操作人
     */
    public Map<String, Object> update(Long orgId, Long userId, Long id, Map<String, Object> body) {
        EduTeacherPayroll record = payrollMapper.selectById(id);
        if (record == null || !Objects.equals(record.getOrgId(), orgId)) {
            throw new BizException(404, "课酬记录不存在");
        }
        // 任何写操作都先过锁定月校验：金额 / 备注改动同样会改变财务口径
        monthCloseService.assertPayrollWritable(record.getPayMonth(), "修改课酬");
        Map<String, Object> data = body == null ? Map.of() : body;
        if (!List.of(STATUS_DRAFT, STATUS_PENDING_REVIEW).contains(record.getStatus())) {
            boolean amountChanged = data.containsKey("amount")
                    && requireMoney(data.get("amount")).compareTo(nz(record.getAmount())) != 0;
            String requestedRemark = data.containsKey("remark")
                    ? clip(text(data.get("remark")), 480) : null;
            boolean remarkChanged = data.containsKey("remark")
                    && !Objects.equals(requestedRemark, record.getRemark())
                    && !(text(record.getRemark()).isBlank() && text(requestedRemark).isBlank());
            if (amountChanged || remarkChanged) {
                throw new BizException("已确认 / 已发放 / 已作废的课酬不能直接修改金额或备注，请重算生成新版本");
            }
        }
        if (data.containsKey("amount")) {
            record.setAmount(requireMoney(data.get("amount")));
        }
        if (data.containsKey("remark")) {
            record.setRemark(clip(text(data.get("remark")), 480));
        }
        if (data.containsKey("status")) {
            String status = text(data.get("status")).toUpperCase();
            if (!STATUSES.contains(status)) {
                throw new BizException("状态不合法，可选：" + String.join(" / ", STATUSES));
            }
            // 锁定月禁止确认 / 发放 / 作废课酬
            if (List.of(STATUS_CONFIRMED, STATUS_PAID, STATUS_VOID).contains(status)) {
                monthCloseService.assertPayrollWritable(record.getPayMonth(), "确认课酬");
            }
            applyTransition(record, status);
        }
        record.setUpdatedBy(userId);
        record.setUpdatedAt(LocalDateTime.now());
        payrollMapper.updateById(record);
        Set<Long> userIds = new LinkedHashSet<>();
        if (record.getTeacherId() != null) {
            userIds.add(record.getTeacherId());
        }
        if (record.getUpdatedBy() != null) {
            userIds.add(record.getUpdatedBy());
        }
        return rowView(record, userNames(orgId, userIds));
    }

    /**
     * 状态机：DRAFT → PENDING_REVIEW → CONFIRMED → PAID；任一步可 VOID。
     * PAID 后不能回退，只能走冲正 + 补发。
     */
    private void applyTransition(EduTeacherPayroll record, String target) {
        String current = record.getStatus() == null ? STATUS_DRAFT : record.getStatus();
        if (STATUS_VOID.equals(target) || STATUS_SUPERSEDED.equals(target)) {
            if (STATUS_PAID.equals(current)) {
                throw new BizException("已发放的课酬只能走冲正 + 补发，不能直接作废");
            }
            record.setStatus(target);
            return;
        }
        boolean allowed = switch (current) {
            case STATUS_DRAFT -> STATUS_PENDING_REVIEW.equals(target);
            case STATUS_PENDING_REVIEW -> STATUS_CONFIRMED.equals(target) || STATUS_DRAFT.equals(target);
            case STATUS_CONFIRMED -> STATUS_PAID.equals(target);
            default -> false;
        };
        if (!allowed) {
            throw new BizException("课酬状态不能从 " + statusLabel(current) + " 直接变为 " + statusLabel(target));
        }
        record.setStatus(target);
        if (STATUS_CONFIRMED.equals(target)) {
            record.setConfirmedAt(LocalDateTime.now());
        }
        if (STATUS_PAID.equals(target)) {
            record.setPaidAt(LocalDateTime.now());
        }
    }

    /**
     * 撤回已确认课酬：按状态机作废（VOID），不覆盖历史版本；重新生成会产生新版本
     */
    @Transactional
    public Map<String, Object> reset(Long orgId, Long userId, Long id) {
        EduTeacherPayroll record = payrollMapper.selectById(id);
        if (record == null || !Objects.equals(record.getOrgId(), orgId)) {
            throw new BizException(404, "课酬记录不存在");
        }
        // 锁定月禁止撤回：撤回会把已锁定月课酬改成 VOID，导致快照与明细不一致
        monthCloseService.assertPayrollWritable(record.getPayMonth(), "撤回课酬");
        if (!STATUS_CONFIRMED.equals(record.getStatus())) {
            throw new BizException(400, "只有已确认的课酬可以撤回作废；已发放请走冲正 + 补发");
        }
        record.setStatus(STATUS_VOID);
        record.setRemark(clip((record.getRemark() == null ? "" : record.getRemark() + " ") + "撤回作废", 480));
        record.setUpdatedBy(userId);
        record.setUpdatedAt(LocalDateTime.now());
        payrollMapper.updateById(record);
        Set<Long> userIds = new LinkedHashSet<>();
        if (record.getTeacherId() != null) {
            userIds.add(record.getTeacherId());
        }
        userIds.add(userId);
        return rowView(record, userNames(orgId, userIds));
    }

    /**
     * 确认发放：CONFIRMED → PAID，记录发放时间
     */
    @Transactional
    public Map<String, Object> pay(Long orgId, Long userId, Long id) {
        EduTeacherPayroll record = requireRecord(orgId, id);
        monthCloseService.assertPayrollWritable(record.getPayMonth(), "发放课酬");
        if (!STATUS_CONFIRMED.equals(record.getStatus())) {
            throw new BizException("只有已确认的课酬可以发放");
        }
        record.setStatus(STATUS_PAID);
        record.setPaidAt(LocalDateTime.now());
        record.setUpdatedBy(userId);
        record.setUpdatedAt(LocalDateTime.now());
        payrollMapper.updateById(record);
        Map<String, String> vars = new LinkedHashMap<>();
        vars.put("month", record.getPayMonth() == null ? "" : record.getPayMonth());
        vars.put("amount", nz(record.getAmount()).setScale(2, java.math.RoundingMode.HALF_UP).toPlainString());
        vars.put("lessonCount", String.valueOf(record.getLessonCount() == null ? 0 : record.getLessonCount()));
        vars.put("teacherName", "");
        messageService.sendByBiz("PAYROLL_PAID", "PAYROLL", record.getId(), "STAFF",
                record.getTeacherId(), null, null, vars);
        return rowView(record, userNames(orgId, userIdsOf(record)));
    }

    /**
     * 已发放课酬冲正 + 补发：原单保持 PAID，新增负数冲正单与一张待确认补发单，
     * 金额可在补发单上调整为正确值后重新确认发放。
     */
    @Transactional
    public Map<String, Object> reverse(Long orgId, Long userId, Long id, String reason) {
        EduTeacherPayroll origin = requireRecord(orgId, id);
        if (!STATUS_PAID.equals(origin.getStatus())) {
            throw new BizException("只有已发放的课酬可以冲正");
        }
        // 同一张已发放课酬只能冲正一次：原单保持 PAID，重复提交如果不拦会撞
        // uk_payroll_version 唯一键抛数据库异常，这里先给明确提示
        Long reversed = payrollMapper.selectCount(new LambdaQueryWrapper<EduTeacherPayroll>()
                .eq(EduTeacherPayroll::getOrgId, orgId)
                .eq(EduTeacherPayroll::getReversalOfId, origin.getId())
                .eq(EduTeacherPayroll::getSupplement, 1)
                .lt(EduTeacherPayroll::getAmount, BigDecimal.ZERO));
        if (reversed != null && reversed > 0) {
            throw new BizException(400, "该课酬已冲正，不能重复冲正；如需再次调整请对补发单操作");
        }
        // 版本号取该老师 + 月 + 课型的链上最大值，补发单已经占用的版本不能复用
        int baseVersion = maxVersion(orgId, origin.getTeacherId(), origin.getPayMonth(), origin.getLessonType());
        LocalDateTime now = LocalDateTime.now();
        Long rootId = origin.getParentId() == null ? origin.getId() : origin.getParentId();

        EduTeacherPayroll reversal = copyOf(origin);
        reversal.setAmount(nz(origin.getAmount()).negate());
        reversal.setStatus(STATUS_PAID);
        reversal.setLessonType(origin.getLessonType());
        reversal.setVersion(baseVersion + 1);
        reversal.setParentId(rootId);
        reversal.setReversalOfId(origin.getId());
        reversal.setSourceMonth(origin.getPayMonth());
        reversal.setSupplement(1);
        reversal.setRemark(clip("冲正原课酬 #" + origin.getId() + (reason == null || reason.isBlank() ? "" : "：" + reason), 480));
        reversal.setCreatedAt(now);
        reversal.setUpdatedAt(now);
        reversal.setPaidAt(now);
        reversal.setUpdatedBy(userId);
        payrollMapper.insert(reversal);

        EduTeacherPayroll reissue = copyOf(origin);
        reissue.setAmount(nz(origin.getAmount()));
        reissue.setStatus(STATUS_DRAFT);
        reissue.setLessonType(origin.getLessonType());
        reissue.setVersion(baseVersion + 2);
        reissue.setParentId(rootId);
        reissue.setReversalOfId(origin.getId());
        reissue.setSourceMonth(origin.getPayMonth());
        reissue.setSupplement(1);
        reissue.setRemark(clip("补发原课酬 #" + origin.getId() + "，请核对金额后重新确认", 480));
        reissue.setCreatedAt(now);
        reissue.setUpdatedAt(now);
        reissue.setConfirmedAt(null);
        reissue.setPaidAt(null);
        reissue.setUpdatedBy(userId);
        payrollMapper.insert(reissue);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("reversal", rowView(reversal, userNames(orgId, userIdsOf(reversal))));
        result.put("reissue", rowView(reissue, userNames(orgId, userIdsOf(reissue))));
        return result;
    }

    /**
     * 跨月补发：在发现月生成补发单并引用原结算月份，金额为补发差额
     */
    @Transactional
    public Map<String, Object> supplement(Long orgId, Long userId, Long teacherId, String month,
                                          String sourceMonth, String lessonType, BigDecimal amount, String remark) {
        if (teacherId == null) {
            throw new BizException("请选择老师");
        }
        YearMonth ym = parseMonth(month);
        String source = sourceMonth == null || sourceMonth.isBlank() ? null : parseMonth(sourceMonth).toString();
        if (source != null && source.equals(ym.toString())) {
            throw new BizException("补发单必须引用其他月份");
        }
        String type = LESSON_ONE_ON_ONE.equalsIgnoreCase(lessonType) ? LESSON_ONE_ON_ONE : LESSON_CLASS;
        EduTeacherPayroll latest = latestVersion(orgId, teacherId, ym.toString(), type);
        LocalDateTime now = LocalDateTime.now();
        EduTeacherPayroll record = new EduTeacherPayroll();
        record.setOrgId(orgId);
        record.setTeacherId(teacherId);
        record.setPayMonth(ym.toString());
        record.setLessonType(type);
        record.setRuleType(latest == null ? RULE_LESSON : latest.getRuleType());
        record.setUnitPrice(latest == null ? DEFAULT_UNIT_PRICE : latest.getUnitPrice());
        record.setLessonCount(0);
        record.setConsumedCount(0);
        record.setAttendanceCount(0);
        record.setAmount(requireSignedMoney(amount));
        record.setStatus(STATUS_DRAFT);
        record.setVersion(maxVersion(orgId, teacherId, ym.toString(), type) + 1);
        record.setParentId(latest == null ? null : (latest.getParentId() == null ? latest.getId() : latest.getParentId()));
        record.setSourceMonth(source);
        record.setSupplement(1);
        record.setRemark(clip(remark == null || remark.isBlank() ? "跨月补发，引用原月 " + source : remark, 480));
        record.setCreatedAt(now);
        record.setUpdatedAt(now);
        record.setUpdatedBy(userId);
        payrollMapper.insert(record);
        if (record.getParentId() == null) {
            record.setParentId(record.getId());
            payrollMapper.updateById(record);
        }
        return rowView(record, userNames(orgId, userIdsOf(record)));
    }

    /**
     * 老师本人工资条：只返回自己的 CONFIRMED / PAID，家长与其他人不可见
     */
    public Map<String, Object> myPayslips(Long orgId, Long userId, String month) {
        LambdaQueryWrapper<EduTeacherPayroll> query = new LambdaQueryWrapper<EduTeacherPayroll>()
                .eq(EduTeacherPayroll::getOrgId, orgId)
                .eq(EduTeacherPayroll::getTeacherId, userId)
                .in(EduTeacherPayroll::getStatus, List.of(STATUS_CONFIRMED, STATUS_PAID))
                .orderByDesc(EduTeacherPayroll::getPayMonth);
        if (month != null && !month.isBlank()) {
            query.eq(EduTeacherPayroll::getPayMonth, parseMonth(month).toString());
        }
        List<EduTeacherPayroll> rows = payrollMapper.selectList(query);
        Map<Long, String> names = userNames(orgId, userIdsOf(rows));
        List<Map<String, Object>> items = rows.stream().map(row -> rowView(row, names)).toList();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", items);
        result.put("total", items.stream()
                .map(item -> (BigDecimal) item.get("amount"))
                .reduce(BigDecimal.ZERO, BigDecimal::add));
        return result;
    }

    private EduTeacherPayroll requireRecord(Long orgId, Long id) {
        EduTeacherPayroll record = id == null ? null : payrollMapper.selectById(id);
        if (record == null || !Objects.equals(record.getOrgId(), orgId)) {
            throw new BizException(404, "课酬记录不存在");
        }
        return record;
    }

    private Set<Long> userIdsOf(EduTeacherPayroll record) {
        Set<Long> ids = new LinkedHashSet<>();
        if (record.getTeacherId() != null) {
            ids.add(record.getTeacherId());
        }
        if (record.getUpdatedBy() != null) {
            ids.add(record.getUpdatedBy());
        }
        return ids;
    }

    private Set<Long> userIdsOf(Collection<EduTeacherPayroll> records) {
        Set<Long> ids = new LinkedHashSet<>();
        for (EduTeacherPayroll record : records) {
            ids.addAll(userIdsOf(record));
        }
        return ids;
    }

    private EduTeacherPayroll copyOf(EduTeacherPayroll origin) {
        EduTeacherPayroll copy = new EduTeacherPayroll();
        copy.setOrgId(origin.getOrgId());
        copy.setTeacherId(origin.getTeacherId());
        copy.setPayMonth(origin.getPayMonth());
        copy.setRuleType(origin.getRuleType());
        copy.setUnitPrice(origin.getUnitPrice());
        copy.setLessonCount(origin.getLessonCount());
        copy.setConsumedCount(origin.getConsumedCount());
        copy.setAttendanceCount(origin.getAttendanceCount());
        return copy;
    }

    /**
     * 导出 CSV（UTF-8 BOM，Excel 直接打开不乱码），含合计行
     */
    public byte[] exportCsv(Long orgId, String month) {
        Map<String, Object> data = view(orgId, month);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) data.get("items");
        @SuppressWarnings("unchecked")
        Map<String, Object> summary = (Map<String, Object>) data.get("summary");
        List<String> lines = new ArrayList<>();
        lines.add("月份,老师,课程类型,计费规则,单价(元),课时数,课消节数,到课人次,应发金额(元),状态,版本,备注,最后操作人,更新时间");
        for (Map<String, Object> row : items) {
            lines.add(String.join(",",
                    csv(row.get("month")),
                    csv(row.get("teacherName")),
                    csv(row.get("lessonTypeLabel")),
                    csv(row.get("ruleTypeLabel")),
                    csv(row.get("unitPrice")),
                    csv(row.get("lessonCount")),
                    csv(row.get("consumedCount")),
                    csv(row.get("attendanceCount")),
                    csv(row.get("amount")),
                    csv(row.get("statusLabel")),
                    csv(row.get("version")),
                    csv(row.get("remark")),
                    csv(row.get("updatedByName")),
                    csv(dateText(row.get("updatedAt")))));
        }
        // 合计行：老师、规则、单价、状态、备注等非数值列留空
        lines.add(String.join(",",
                csv("合计"),
                csv(""), csv(""), csv(""), csv(""), csv(""),
                csv(summary.get("lessonCount")),
                csv(summary.get("consumedCount")),
                csv(summary.get("attendanceCount")),
                csv(summary.get("totalAmount")),
                csv(""), csv(""), csv(""), csv(""), csv("")));
        String content = "\uFEFF" + String.join("\r\n", lines) + "\r\n";
        return content.getBytes(StandardCharsets.UTF_8);
    }

    /**
     * 规范化后的月份，供导出文件名使用
     */
    public String monthKey(String month) {
        return parseMonth(month).toString();
    }

    private Map<String, Object> rowView(EduTeacherPayroll row, Map<Long, String> names) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", row.getId());
        item.put("teacherId", row.getTeacherId());
        item.put("teacherName", row.getTeacherId() == null ? "" : names.getOrDefault(row.getTeacherId(), ""));
        item.put("month", row.getPayMonth());
        item.put("ruleType", row.getRuleType());
        item.put("ruleTypeLabel", ruleLabel(row.getRuleType()));
        item.put("unitPrice", row.getUnitPrice());
        item.put("lessonCount", nz(row.getLessonCount()));
        item.put("consumedCount", nz(row.getConsumedCount()));
        item.put("attendanceCount", nz(row.getAttendanceCount()));
        item.put("amount", row.getAmount());
        item.put("status", row.getStatus());
        item.put("statusLabel", statusLabel(row.getStatus()));
        item.put("lessonType", row.getLessonType());
        item.put("lessonTypeLabel", LESSON_ONE_ON_ONE.equals(row.getLessonType()) ? "1对1" : "班级课");
        item.put("version", nz(row.getVersion()));
        item.put("parentId", row.getParentId());
        item.put("supersededById", row.getSupersededById());
        item.put("reversalOfId", row.getReversalOfId());
        item.put("sourceMonth", row.getSourceMonth());
        item.put("supplement", nz(row.getSupplement()) == 1);
        item.put("confirmedAt", row.getConfirmedAt());
        item.put("paidAt", row.getPaidAt());
        item.put("remark", row.getRemark());
        item.put("updatedByName", row.getUpdatedBy() == null ? "" : names.getOrDefault(row.getUpdatedBy(), ""));
        item.put("updatedAt", row.getUpdatedAt());
        return item;
    }

    private String statusLabel(String status) {
        return switch (status == null ? "" : status) {
            case STATUS_DRAFT -> "待提交";
            case STATUS_PENDING_REVIEW -> "待复核";
            case STATUS_CONFIRMED -> "已确认";
            case STATUS_PAID -> "已发放";
            case STATUS_VOID -> "已作废";
            case STATUS_SUPERSEDED -> "已被新版本替代";
            default -> status;
        };
    }

    private Map<String, Object> ruleView(Rule rule) {
        // 未配置机构默认规则时展示内置默认值，避免设置页/课酬页因 null 规则报服务异常
        if (rule == null) {
            rule = new Rule(RULE_LESSON, DEFAULT_UNIT_PRICE, null, null);
        }
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("ruleType", rule.ruleType());
        item.put("ruleTypeLabel", ruleLabel(rule.ruleType()));
        item.put("unitPrice", rule.unitPrice());
        // 留空时前端提示按 1.5 倍换算，实际生效单价在生成课酬时落库
        item.put("oneOnOneUnitPrice", rule.oneOnOneUnitPrice());
        item.put("oneOnOneEffectivePrice", rule.oneOnOneUnitPrice() == null
                ? rule.unitPrice().multiply(DEFAULT_ONE_ON_ONE_COEFFICIENT).setScale(2, RoundingMode.HALF_UP)
                : rule.oneOnOneUnitPrice());
        item.put("oneOnOneCoefficient", DEFAULT_ONE_ON_ONE_COEFFICIENT);
        item.put("effectiveFrom", rule.effectiveFrom());
        return item;
    }

    private String ruleLabel(String ruleType) {
        if (RULE_CONSUMED.equals(ruleType)) {
            return "按课消";
        }
        if (RULE_ATTENDANCE.equals(ruleType)) {
            return "按到课人次";
        }
        return "按课时";
    }

    /**
     * 计费基数：按规则口径取对应的统计值
     */
    private int baseCount(String ruleType, int lessonCount, int consumedCount, int attendanceCount) {
        if (RULE_CONSUMED.equals(ruleType)) {
            return consumedCount;
        }
        if (RULE_ATTENDANCE.equals(ruleType)) {
            return attendanceCount;
        }
        return lessonCount;
    }

    /**
     * 生效规则：老师覆盖优先（需已到生效月份），其次机构默认，最后内置默认。
     * 1对1 与班级课分开定价：配置了 1对1 单价就用它，否则按默认系数换算。
     */
    private Rule effectiveRule(Long orgId, Long teacherId, YearMonth month, String lessonType) {
        Rule base = effectiveRule(orgId, teacherId, month);
        if (!LESSON_ONE_ON_ONE.equals(lessonType)) {
            return base;
        }
        BigDecimal oneOnOne = base.oneOnOneUnitPrice() != null
                ? base.oneOnOneUnitPrice()
                : base.unitPrice().multiply(DEFAULT_ONE_ON_ONE_COEFFICIENT);
        return new Rule(base.ruleType(), oneOnOne.setScale(2, RoundingMode.HALF_UP),
                base.oneOnOneUnitPrice(), base.effectiveFrom());
    }

    /**
     * 生效规则：老师覆盖优先（需已到生效月份），其次机构默认，最后内置默认
     */
    private Rule effectiveRule(Long orgId, Long teacherId, YearMonth month) {
        Rule override = teacherRule(orgId, teacherId);
        if (override != null && isEffective(override, month)) {
            return override;
        }
        Rule org = orgRule(orgId);
        if (org != null && isEffective(org, month)) {
            return org;
        }
        return new Rule(RULE_LESSON, DEFAULT_UNIT_PRICE, null, null);
    }

    private Rule orgRule(Long orgId) {
        return parseRule(settingService.get(orgId, KEY_ORG_RULE));
    }

    private Rule teacherRule(Long orgId, Long teacherId) {
        if (teacherId == null) {
            return null;
        }
        return parseRule(settingService.get(orgId, KEY_TEACHER_RULE_PREFIX + teacherId));
    }

    private boolean isEffective(Rule rule, YearMonth month) {
        // 老师覆盖可能配置了未来生效月份：此时视为尚未生效，继续回落机构默认，不能对 null 解引用
        if (rule == null) {
            return false;
        }
        String from = rule.effectiveFrom();
        if (from == null || from.isBlank()) {
            return true;
        }
        try {
            return !YearMonth.parse(from).isAfter(month);
        } catch (Exception e) {
            return true;
        }
    }

    private Rule parseRule(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> map = objectMapper.readValue(raw, Map.class);
            return normalizeRule(map);
        } catch (Exception e) {
            // 历史脏配置按未配置处理，回落到机构默认规则
            return null;
        }
    }

    private Rule normalizeRule(Map<String, Object> body) {
        String ruleType = text(body.get("ruleType")).toUpperCase();
        if (ruleType.isBlank()) {
            ruleType = RULE_LESSON;
        } else if (!RULE_TYPES.contains(ruleType)) {
            // 非法计酬口径不能静默回落成按课时，否则一次误传就把机构规则改掉
            throw new BizException("计酬口径不合法，可选：" + String.join(" / ", RULE_TYPES));
        }
        return new Rule(ruleType, parseUnitPrice(body.get("unitPrice")),
                parseOptionalUnitPrice(body.get("oneOnOneUnitPrice")),
                normalizeMonth(text(body.get("effectiveFrom"))));
    }

    /**
     * 1对1 单价可以留空：留空表示按默认系数换算，不能强制要求填写
     */
    private BigDecimal parseOptionalUnitPrice(Object raw) {
        if (raw == null || text(raw).isBlank()) {
            return null;
        }
        return parseUnitPrice(raw);
    }

    private BigDecimal parseUnitPrice(Object raw) {
        if (raw == null || text(raw).isBlank()) {
            return DEFAULT_UNIT_PRICE.setScale(2, RoundingMode.HALF_UP);
        }
        BigDecimal value;
        try {
            value = new BigDecimal(text(raw));
        } catch (NumberFormatException e) {
            throw new BizException("单价格式不正确，请填写元/单位的数字");
        }
        if (value.compareTo(BigDecimal.ZERO) < 0 || value.compareTo(MAX_UNIT_PRICE) > 0) {
            throw new BizException("单价需在 0 ~ 100000 元之间");
        }
        return value.setScale(2, RoundingMode.HALF_UP);
    }

    /**
     * 补发差额允许负数：跨月改课时既可能补发也可能冲减
     */
    private BigDecimal requireSignedMoney(BigDecimal value) {
        BigDecimal amount = value == null ? BigDecimal.ZERO : value;
        if (amount.abs().compareTo(MAX_AMOUNT) > 0) {
            throw new BizException("补发金额绝对值需在 0 ~ 10000000 元之间");
        }
        return amount.setScale(2, RoundingMode.HALF_UP);
    }

    private BigDecimal requireMoney(Object raw) {
        if (raw == null || text(raw).isBlank()) {
            throw new BizException("请填写金额");
        }
        BigDecimal value;
        try {
            value = new BigDecimal(text(raw));
        } catch (NumberFormatException e) {
            throw new BizException("金额格式不正确");
        }
        if (value.compareTo(BigDecimal.ZERO) < 0 || value.compareTo(MAX_AMOUNT) > 0) {
            throw new BizException("金额需在 0 ~ 10000000 元之间");
        }
        return value.setScale(2, RoundingMode.HALF_UP);
    }

    /**
     * 生效月份支持 yyyy-MM，也兼容前端直接传 yyyy-MM-dd
     */
    private String normalizeMonth(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String text = raw.trim();
        if (text.matches("\\d{4}-\\d{2}")) {
            return text;
        }
        if (text.matches("\\d{4}-\\d{2}-\\d{2}")) {
            return text.substring(0, 7);
        }
        throw new BizException("生效月份格式应为 yyyy-MM，例如 2026-01");
    }

    private YearMonth parseMonth(String month) {
        String text = month == null ? "" : month.trim();
        if (text.isEmpty()) {
            return YearMonth.now();
        }
        String normalized = normalizeMonth(text);
        try {
            return YearMonth.parse(normalized);
        } catch (Exception e) {
            throw new BizException("月份格式应为 yyyy-MM，例如 2026-01");
        }
    }

    private Map<Long, String> userNames(Long orgId, Collection<Long> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return Map.of();
        }
        return userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getOrgId, orgId)
                        .in(SysUser::getId, userIds)).stream()
                .collect(Collectors.toMap(SysUser::getId, user -> user.getName() == null ? "" : user.getName(), (a, b) -> a));
    }

    private String toJson(Rule rule) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("ruleType", rule.ruleType());
        map.put("unitPrice", rule.unitPrice());
        map.put("effectiveFrom", rule.effectiveFrom());
        try {
            return objectMapper.writeValueAsString(map);
        } catch (Exception e) {
            throw new BizException("课酬规则保存失败，请稍后重试");
        }
    }

    private String csv(Object value) {
        String text = value == null ? "" : String.valueOf(value);
        return text.matches("(?s).*[\",\\n\\r].*") ? "\"" + text.replace("\"", "\"\"") + "\"" : text;
    }

    /**
     * 时间列去掉 ISO 的 T，Excel 里更好读
     */
    private String dateText(Object value) {
        return value == null ? "" : String.valueOf(value).replace('T', ' ');
    }

    private String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private String clip(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    private int nz(Integer value) {
        return value == null ? 0 : value;
    }

    private BigDecimal nz(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }
}
