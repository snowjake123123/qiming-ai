package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.entity.Attendance;
import com.qiming.ai.entity.EduTeacherPayroll;
import com.qiming.ai.entity.Lesson;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.AttendanceMapper;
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
    public static final String STATUS_CONFIRMED = "CONFIRMED";

    private static final BigDecimal DEFAULT_UNIT_PRICE = new BigDecimal("100");
    private static final BigDecimal MAX_UNIT_PRICE = new BigDecimal("100000");
    private static final BigDecimal MAX_AMOUNT = new BigDecimal("10000000");

    private final SettingService settingService;
    private final EduTeacherPayrollMapper payrollMapper;
    private final LessonMapper lessonMapper;
    private final AttendanceMapper attendanceMapper;
    private final SysUserMapper userMapper;
    private final ObjectMapper objectMapper;

    /** 规则内容：计费口径、单价与生效月份（yyyy-MM） */
    public record Rule(String ruleType, BigDecimal unitPrice, String effectiveFrom) {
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
        if (body == null || (!body.containsKey("ruleType") && !body.containsKey("unitPrice"))) {
            throw new BizException("请填写计酬口径或单价");
        }
        Rule rule = normalizeRule(body);
        String key = teacherId == null ? KEY_ORG_RULE : KEY_TEACHER_RULE_PREFIX + teacherId;
        settingService.saveValue(orgId, key, toJson(rule));
        return rules(orgId, teacherId);
    }

    /**
     * 按月生成课酬表：同 teacher + month 唯一，重复生成覆盖 DRAFT，已 CONFIRMED 的跳过并返回原因
     */
    public Map<String, Object> generate(Long orgId, Long userId, String month) {
        YearMonth ym = parseMonth(month);
        String monthKey = ym.toString();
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
        // 考勤只有 lesson_id，先按课次归到老师名下，避免逐条查课次
        Map<Long, List<Attendance>> attendanceByTeacher = new HashMap<>();
        for (Attendance record : attendances) {
            Lesson lesson = lessonIndex.get(record.getLessonId());
            if (lesson == null) {
                continue;
            }
            attendanceByTeacher.computeIfAbsent(lesson.getTeacherId(), key -> new ArrayList<>()).add(record);
        }
        Map<Long, Integer> lessonCountByTeacher = lessons.stream()
                .collect(Collectors.groupingBy(Lesson::getTeacherId, Collectors.summingInt(lesson -> 1)));

        Map<Long, String> names = userNames(orgId, lessonCountByTeacher.keySet());
        LocalDateTime now = LocalDateTime.now();
        int created = 0;
        int updated = 0;
        List<Map<String, Object>> skipped = new ArrayList<>();
        for (Map.Entry<Long, Integer> entry : lessonCountByTeacher.entrySet()) {
            Long teacherId = entry.getKey();
            int lessonCount = entry.getValue();
            int attendanceCount = 0;
            Set<String> consumedPairs = new HashSet<>();
            for (Attendance record : attendanceByTeacher.getOrDefault(teacherId, List.of())) {
                if (!"PRESENT".equals(record.getStatus()) && !"LATE".equals(record.getStatus())) {
                    continue;
                }
                attendanceCount++;
                consumedPairs.add(record.getLessonId() + "#" + record.getStudentId());
            }
            int consumedCount = consumedPairs.size();
            Rule rule = effectiveRule(orgId, teacherId, ym);
            int base = baseCount(rule.ruleType(), lessonCount, consumedCount, attendanceCount);
            BigDecimal amount = rule.unitPrice().multiply(BigDecimal.valueOf(base))
                    .setScale(2, RoundingMode.HALF_UP);

            EduTeacherPayroll record = payrollMapper.selectOne(new LambdaQueryWrapper<EduTeacherPayroll>()
                    .eq(EduTeacherPayroll::getOrgId, orgId)
                    .eq(EduTeacherPayroll::getTeacherId, teacherId)
                    .eq(EduTeacherPayroll::getPayMonth, monthKey)
                    .last("limit 1"));
            if (record != null && STATUS_CONFIRMED.equals(record.getStatus())) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("teacherId", teacherId);
                item.put("teacherName", names.getOrDefault(teacherId, ""));
                item.put("reason", "该月已确认，重复生成不覆盖（如需重算请先撤回为待复核）");
                skipped.add(item);
                continue;
            }
            boolean insert = record == null;
            if (insert) {
                record = new EduTeacherPayroll();
                record.setOrgId(orgId);
                record.setTeacherId(teacherId);
                record.setPayMonth(monthKey);
                record.setStatus(STATUS_DRAFT);
                record.setCreatedAt(now);
            }
            record.setRuleType(rule.ruleType());
            record.setUnitPrice(rule.unitPrice());
            record.setLessonCount(lessonCount);
            record.setConsumedCount(consumedCount);
            record.setAttendanceCount(attendanceCount);
            record.setAmount(amount);
            record.setUpdatedBy(userId);
            record.setUpdatedAt(now);
            if (insert) {
                payrollMapper.insert(record);
                created++;
            } else {
                payrollMapper.updateById(record);
                updated++;
            }
        }
        Map<String, Object> result = view(orgId, monthKey);
        result.put("created", created);
        result.put("updated", updated);
        result.put("skipped", skipped);
        return result;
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
        for (EduTeacherPayroll row : rows) {
            items.add(rowView(row, names));
            totalAmount = totalAmount.add(nz(row.getAmount()));
            totalLessons += nz(row.getLessonCount());
            totalConsumed += nz(row.getConsumedCount());
            totalAttendance += nz(row.getAttendanceCount());
            if (STATUS_CONFIRMED.equals(row.getStatus())) {
                confirmed++;
            }
        }
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("teacherCount", rows.size());
        summary.put("confirmedCount", confirmed);
        summary.put("draftCount", rows.size() - confirmed);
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
        if (STATUS_CONFIRMED.equals(record.getStatus())) {
            throw new BizException("已确认的课酬记录不能删除，请先撤回为待复核");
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
        Map<String, Object> data = body == null ? Map.of() : body;
        if (STATUS_CONFIRMED.equals(record.getStatus())) {
            boolean amountChanged = data.containsKey("amount")
                    && requireMoney(data.get("amount")).compareTo(nz(record.getAmount())) != 0;
            String requestedRemark = data.containsKey("remark")
                    ? clip(text(data.get("remark")), 480) : null;
            boolean remarkChanged = data.containsKey("remark")
                    && !Objects.equals(requestedRemark, record.getRemark())
                    && !(text(record.getRemark()).isBlank() && text(requestedRemark).isBlank());
            if (amountChanged || remarkChanged) {
                throw new BizException("已确认的课酬记录不能直接修改金额或备注，请先撤回为待复核状态");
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
            if (!STATUS_DRAFT.equals(status) && !STATUS_CONFIRMED.equals(status)) {
                throw new BizException("状态只能是 DRAFT（待复核）或 CONFIRMED（已确认）");
            }
            // 已确认 → 待复核只能走撤回接口，通用 PUT 不允许回退状态
            if (STATUS_CONFIRMED.equals(record.getStatus()) && STATUS_DRAFT.equals(status)) {
                throw new BizException("已确认的课酬请使用「撤回」操作回到待复核");
            }
            record.setStatus(status);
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
     * 撤回已确认课酬：状态回到待复核，金额与课时快照不动，重新生成时才会按最新数据覆盖
     */
    @Transactional
    public Map<String, Object> reset(Long orgId, Long userId, Long id) {
        EduTeacherPayroll record = payrollMapper.selectById(id);
        if (record == null || !Objects.equals(record.getOrgId(), orgId)) {
            throw new BizException(404, "课酬记录不存在");
        }
        if (!STATUS_CONFIRMED.equals(record.getStatus())) {
            throw new BizException(400, "只有已确认的课酬可以撤回");
        }
        record.setStatus(STATUS_DRAFT);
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
     * 导出 CSV（UTF-8 BOM，Excel 直接打开不乱码），含合计行
     */
    public byte[] exportCsv(Long orgId, String month) {
        Map<String, Object> data = view(orgId, month);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) data.get("items");
        @SuppressWarnings("unchecked")
        Map<String, Object> summary = (Map<String, Object>) data.get("summary");
        List<String> lines = new ArrayList<>();
        lines.add("月份,老师,计费规则,单价(元),课时数,课消节数,到课人次,应发金额(元),状态,备注,最后操作人,更新时间");
        for (Map<String, Object> row : items) {
            lines.add(String.join(",",
                    csv(row.get("month")),
                    csv(row.get("teacherName")),
                    csv(row.get("ruleTypeLabel")),
                    csv(row.get("unitPrice")),
                    csv(row.get("lessonCount")),
                    csv(row.get("consumedCount")),
                    csv(row.get("attendanceCount")),
                    csv(row.get("amount")),
                    csv(STATUS_CONFIRMED.equals(row.get("status")) ? "已确认" : "待复核"),
                    csv(row.get("remark")),
                    csv(row.get("updatedByName")),
                    csv(dateText(row.get("updatedAt")))));
        }
        // 合计行：老师、规则、单价、状态、备注等非数值列留空
        lines.add(String.join(",",
                csv("合计"),
                csv(""), csv(""), csv(""),
                csv(summary.get("lessonCount")),
                csv(summary.get("consumedCount")),
                csv(summary.get("attendanceCount")),
                csv(summary.get("totalAmount")),
                csv(""), csv(""), csv(""), csv("")));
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
        item.put("remark", row.getRemark());
        item.put("updatedByName", row.getUpdatedBy() == null ? "" : names.getOrDefault(row.getUpdatedBy(), ""));
        item.put("updatedAt", row.getUpdatedAt());
        return item;
    }

    private Map<String, Object> ruleView(Rule rule) {
        // 未配置机构默认规则时展示内置默认值，避免设置页/课酬页因 null 规则报服务异常
        if (rule == null) {
            rule = new Rule(RULE_LESSON, DEFAULT_UNIT_PRICE, null);
        }
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("ruleType", rule.ruleType());
        item.put("ruleTypeLabel", ruleLabel(rule.ruleType()));
        item.put("unitPrice", rule.unitPrice());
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
        return new Rule(RULE_LESSON, DEFAULT_UNIT_PRICE, null);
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
        return new Rule(ruleType, parseUnitPrice(body.get("unitPrice")), normalizeMonth(text(body.get("effectiveFrom"))));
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
