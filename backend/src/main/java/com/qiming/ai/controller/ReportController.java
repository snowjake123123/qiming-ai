package com.qiming.ai.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.RevenueMath;
import com.qiming.ai.common.RequireAction;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.*;
import com.qiming.ai.mapper.*;
import com.qiming.ai.service.PermissionService;
import com.qiming.ai.service.ReportExportService;
import com.qiming.ai.service.report.ReportPdfExportService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 经营报表：多校区对比、渠道 ROI、教师绩效与满班率
 */
@RestController
@RequestMapping("/api/reports")
@RequiredArgsConstructor
public class ReportController {

    private final CampusMapper campusMapper;
    private final StudentMapper studentMapper;
    private final LeadMapper leadMapper;
    private final TrialMapper trialMapper;
    private final EduOrderMapper orderMapper;
    private final EduRefundMapper refundMapper;
    private final LessonMapper lessonMapper;
    private final AttendanceMapper attendanceMapper;
    private final RenewalMapper renewalMapper;
    private final CheckinMapper checkinMapper;
    private final FeedbackMapper feedbackMapper;
    private final EduClassMapper classMapper;
    private final SysUserMapper userMapper;
    private final MktChannelMapper channelMapper;
    private final MktChannelScanMapper scanMapper;
    private final ScopeService scopeService;
    private final ReportExportService reportExportService;
    private final PermissionService permissionService;
    private final EduGiftLedgerMapper giftLedgerMapper;
    private final com.qiming.ai.service.GiftBackfillService giftBackfillService;
    private final ReportPdfExportService reportPdfExportService;

    private record Range(LocalDate start, LocalDate end) {
    }

    /**
     * 多校区对比：招生、营收、出勤与续费一屏对比，总部校长看清哪个校区在拉后腿
     */
    @GetMapping("/campus-compare")
    public Result<Map<String, Object>> campusCompare(@RequestParam(required = false) String from,
                                                     @RequestParam(required = false) String to) {
        scopeService.requireReportView();
        Range range = range(from, to);
        Long orgId = UserContext.orgId();
        // 数据范围：无「跨校区看数」时只看本校区，多校区对比退化为单校区汇总
        Long campus = scopeService.reportCampusFilter(null);
        List<Campus> campuses = campusMapper.selectList(new LambdaQueryWrapper<Campus>()
                .eq(Campus::getOrgId, orgId)
                .eq(campus != null, Campus::getId, campus)
                .orderByAsc(Campus::getSortNo).orderByAsc(Campus::getId));
        Map<Long, String> campusNames = campuses.stream()
                .collect(Collectors.toMap(Campus::getId, Campus::getName, (a, b) -> a));

        List<Student> students = studentMapper.selectList(new LambdaQueryWrapper<Student>()
                .eq(Student::getOrgId, orgId)
                .eq(campus != null, Student::getCampusId, campus)
                .ne(Student::getStatus, "LOST"));
        Map<Long, Long> studentCount = students.stream()
                .filter(s -> s.getCampusId() != null)
                .collect(Collectors.groupingBy(Student::getCampusId, Collectors.counting()));
        Map<Long, Long> studentCampus = students.stream()
                .filter(s -> s.getCampusId() != null)
                .collect(Collectors.toMap(Student::getId, Student::getCampusId, (a, b) -> a));

        List<Lead> leads = leadMapper.selectList(new LambdaQueryWrapper<Lead>()
                .eq(Lead::getOrgId, orgId)
                .eq(campus != null, Lead::getCampusId, campus)
                .ge(Lead::getCreatedAt, range.start().atStartOfDay())
                .le(Lead::getCreatedAt, range.end().atTime(23, 59, 59)));
        Map<Long, Long> leadCount = leads.stream()
                .filter(l -> l.getCampusId() != null)
                .collect(Collectors.groupingBy(Lead::getCampusId, Collectors.counting()));

        List<Trial> trials = trialMapper.selectList(new LambdaQueryWrapper<Trial>()
                .eq(Trial::getOrgId, orgId)
                .eq(campus != null, Trial::getCampusId, campus)
                .between(Trial::getTrialDate, range.start(), range.end()));
        Map<Long, Long> trialCount = trials.stream()
                .filter(t -> t.getCampusId() != null)
                .collect(Collectors.groupingBy(Trial::getCampusId, Collectors.counting()));

        List<EduOrder> orders = orderMapper.selectList(new LambdaQueryWrapper<EduOrder>()
                .eq(EduOrder::getOrgId, orgId)
                .eq(campus != null, EduOrder::getCampusId, campus)
                .ge(EduOrder::getCreatedAt, range.start().atStartOfDay())
                .le(EduOrder::getCreatedAt, range.end().atTime(23, 59, 59)));
        List<Long> orderIds = orders.stream().map(EduOrder::getId).toList();
        // 退费按归属期（entry_month）归集：锁定月之后的退费进入调整期，不再回改历史月；
        // 这样移动端净营收与 PC 报表在跨月退费时也保持一致
        String fromMonth = java.time.YearMonth.from(range.start()).toString();
        String toMonth = java.time.YearMonth.from(range.end()).toString();
        List<EduRefund> doneRefunds = refundMapper.selectList(new LambdaQueryWrapper<EduRefund>()
                .eq(EduRefund::getOrgId, orgId)
                .eq(EduRefund::getStatus, "DONE")
                .ge(EduRefund::getEntryMonth, fromMonth)
                .le(EduRefund::getEntryMonth, toMonth));
        // 本校区范围：调整期退费只统计本校区订单，避免把其他校区的退费算进合计
        if (campus != null) {
            Set<Long> rangeOrderIds = orders.stream().map(EduOrder::getId).collect(Collectors.toSet());
            Set<Long> missing = doneRefunds.stream().map(EduRefund::getOrderId)
                    .filter(id -> id != null && !rangeOrderIds.contains(id)).collect(Collectors.toSet());
            Map<Long, Long> campusOfOrder = new HashMap<>();
            for (EduOrder order : orders) {
                campusOfOrder.put(order.getId(), order.getCampusId() != null ? order.getCampusId()
                        : studentCampus.get(order.getStudentId()));
            }
            if (!missing.isEmpty()) {
                orderMapper.selectBatchIds(missing).forEach(order -> campusOfOrder.put(order.getId(),
                        order.getCampusId() != null ? order.getCampusId() : studentCampus.get(order.getStudentId())));
            }
            doneRefunds = doneRefunds.stream()
                    .filter(refund -> Objects.equals(campusOfOrder.get(refund.getOrderId()), campus)).toList();
        }
        Map<Long, BigDecimal> refundByOrder = new HashMap<>();
        Map<Long, BigDecimal> adjustmentByOrder = new HashMap<>();
        BigDecimal adjustmentTotal = BigDecimal.ZERO;
        for (EduRefund refund : doneRefunds) {
            boolean adjustment = refund.getIsAdjustment() != null && refund.getIsAdjustment() == 1;
            if (adjustment) {
                adjustmentByOrder.merge(refund.getOrderId(), nz(refund.getAmount()), BigDecimal::add);
                adjustmentTotal = adjustmentTotal.add(nz(refund.getAmount()));
            } else {
                refundByOrder.merge(refund.getOrderId(), nz(refund.getAmount()), BigDecimal::add);
            }
        }
        // 调整期退费可能来自区间外的订单，需要补查订单拿校区
        Set<Long> missingOrderIds = adjustmentByOrder.keySet().stream()
                .filter(id -> orders.stream().noneMatch(o -> Objects.equals(o.getId(), id)))
                .collect(Collectors.toSet());
        Map<Long, Long> extraOrderCampus = new HashMap<>();
        if (!missingOrderIds.isEmpty()) {
            for (EduOrder extra : orderMapper.selectBatchIds(missingOrderIds)) {
                Long campusId = extra.getCampusId() != null ? extra.getCampusId()
                        : (extra.getStudentId() == null ? null : studentCampus.get(extra.getStudentId()));
                if (campusId != null) {
                    extraOrderCampus.put(extra.getId(), campusId);
                }
            }
        }
        Map<Long, BigDecimal> grossByCampus = new HashMap<>();
        Map<Long, BigDecimal> refundByCampus = new HashMap<>();
        Map<Long, Long> orderCountByCampus = new HashMap<>();
        long totalOrderCount = orders.size();
        for (EduOrder order : orders) {
            if ("CANCELLED".equals(order.getStatus())) {
                continue;
            }
            Long campusId = order.getCampusId();
            if (campusId == null) {
                campusId = order.getStudentId() == null ? null : studentCampus.get(order.getStudentId());
            }
            if (campusId == null) {
                continue;
            }
            BigDecimal recorded = refundByOrder.getOrDefault(order.getId(), BigDecimal.ZERO);
            BigDecimal refunded = RevenueMath.refundedOf(order, recorded);
            grossByCampus.merge(campusId, nz(order.getPaid()), BigDecimal::add);
            refundByCampus.merge(campusId, refunded, BigDecimal::add);
            // 有效订单与 PC 报表同口径：取消、整单退费都不算有效订单
            if (!"REFUNDED".equals(order.getStatus())) {
                orderCountByCampus.merge(campusId, 1L, Long::sum);
            }
        }
        // 调整期退费按 entry_month 计入本期，校区口径同步扣减
        for (Map.Entry<Long, BigDecimal> entry : adjustmentByOrder.entrySet()) {
            Long campusId = extraOrderCampus.get(entry.getKey());
            if (campusId == null) {
                campusId = orders.stream().filter(o -> Objects.equals(o.getId(), entry.getKey()))
                        .map(o -> o.getCampusId() != null ? o.getCampusId()
                                : (o.getStudentId() == null ? null : studentCampus.get(o.getStudentId())))
                        .filter(Objects::nonNull).findFirst().orElse(null);
            }
            if (campusId != null) {
                refundByCampus.merge(campusId, entry.getValue(), BigDecimal::add);
            }
        }

        List<Lesson> lessons = lessonMapper.selectList(new LambdaQueryWrapper<Lesson>()
                .eq(Lesson::getOrgId, orgId)
                .eq(campus != null, Lesson::getCampusId, campus)
                .between(Lesson::getLessonDate, range.start(), range.end()));
        Map<Long, Long> lessonCampus = lessons.stream()
                .filter(l -> l.getCampusId() != null)
                .collect(Collectors.toMap(Lesson::getId, Lesson::getCampusId, (a, b) -> a));
        List<Attendance> attendances = lessons.isEmpty() ? List.of()
                : attendanceMapper.selectList(new LambdaQueryWrapper<Attendance>()
                .in(Attendance::getLessonId, lessons.stream().map(Lesson::getId).toList()));
        Map<Long, int[]> attendanceByCampus = new HashMap<>();
        for (Attendance attendance : attendances) {
            Long campusId = lessonCampus.get(attendance.getLessonId());
            if (campusId == null || !Set.of("PRESENT", "ABSENT", "LEAVE").contains(attendance.getStatus())) {
                continue;
            }
            int[] stat = attendanceByCampus.computeIfAbsent(campusId, k -> new int[2]);
            stat[1]++;
            if ("PRESENT".equals(attendance.getStatus())) {
                stat[0]++;
            }
        }

        List<Renewal> renewals = renewalMapper.selectList(new LambdaQueryWrapper<Renewal>()
                .eq(Renewal::getOrgId, orgId)
                .ge(Renewal::getCreatedAt, range.start().atStartOfDay())
                .le(Renewal::getCreatedAt, range.end().atTime(23, 59, 59)));
        Map<Long, long[]> renewalByCampus = new HashMap<>();
        for (Renewal renewal : renewals) {
            Long campusId = renewal.getStudentId() == null ? null : studentCampus.get(renewal.getStudentId());
            if (campusId == null) {
                continue;
            }
            long[] stat = renewalByCampus.computeIfAbsent(campusId, k -> new long[2]);
            stat[1]++;
            if ("DONE".equals(renewal.getStatus())) {
                stat[0]++;
            }
        }

        List<Map<String, Object>> rows = new ArrayList<>();
        for (Campus item : campuses) {
            Long id = item.getId();
            int[] attendance = attendanceByCampus.getOrDefault(id, new int[2]);
            long[] renewal = renewalByCampus.getOrDefault(id, new long[2]);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("campusId", id);
            row.put("campusName", item.getName());
            row.put("students", studentCount.getOrDefault(id, 0L));
            row.put("newLeads", leadCount.getOrDefault(id, 0L));
            row.put("trials", trialCount.getOrDefault(id, 0L));
            row.put("orderCount", orderCountByCampus.getOrDefault(id, 0L));
            BigDecimal gross = grossByCampus.getOrDefault(id, BigDecimal.ZERO);
            BigDecimal refunded = refundByCampus.getOrDefault(id, BigDecimal.ZERO);
            row.put("grossReceived", money(gross));
            row.put("refunded", money(refunded));
            // 净营收 = 毛实收 − 退费，与 PC 报表的实收口径一致
            row.put("received", money(gross.subtract(refunded).max(BigDecimal.ZERO)));
            row.put("renewalTotal", renewal[1]);
            row.put("renewalDone", renewal[0]);
            row.put("renewalRate", renewal[1] == 0 ? 0 : Math.round(renewal[0] * 1000.0 / renewal[1]) / 10.0);
            row.put("attendanceRate", attendance[1] == 0 ? 0
                    : Math.round(attendance[0] * 1000.0 / attendance[1]) / 10.0);
            rows.add(row);
        }
        BigDecimal totalGross = BigDecimal.ZERO;
        BigDecimal totalRefund = BigDecimal.ZERO;
        BigDecimal totalReceived = BigDecimal.ZERO;
        long validOrderCount = 0;
        // 合计直接按订单口径算，不依赖「按校区分组」的结果：
        // 未绑定校区的订单也要计入总量，否则移动端净营收会和 PC 报表差出一截
        for (EduOrder order : orders) {
            if ("CANCELLED".equals(order.getStatus())) {
                continue;
            }
            BigDecimal recorded = refundByOrder.getOrDefault(order.getId(), BigDecimal.ZERO);
            BigDecimal refunded = RevenueMath.refundedOf(order, recorded);
            totalGross = totalGross.add(nz(order.getPaid()));
            totalRefund = totalRefund.add(refunded);
            totalReceived = totalReceived.add(RevenueMath.receivedOf(order, recorded));
            if (!"REFUNDED".equals(order.getStatus())) {
                validOrderCount++;
            }
        }
        // 调整期净额：本期业务净营收 − 调整退费，与教务报表「合计」一致
        totalRefund = totalRefund.add(adjustmentTotal);
        totalReceived = totalReceived.subtract(adjustmentTotal);
        long totalStudents = rows.stream().mapToLong(r -> ((Number) r.get("students")).longValue()).sum();
        long totalLeads = rows.stream().mapToLong(r -> ((Number) r.get("newLeads")).longValue()).sum();
        long totalTrials = rows.stream().mapToLong(r -> ((Number) r.get("trials")).longValue()).sum();
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("campusCount", campuses.size());
        summary.put("students", totalStudents);
        summary.put("newLeads", totalLeads);
        summary.put("trials", totalTrials);
        summary.put("received", money(totalReceived));
        summary.put("grossReceived", money(totalGross));
        summary.put("refunded", money(totalRefund));
        summary.put("adjustmentTotal", money(adjustmentTotal.negate()));
        summary.put("orderCount", validOrderCount);
        summary.put("totalOrderCount", totalOrderCount);
        summary.put("avgRevenuePerStudent", totalStudents == 0 ? BigDecimal.ZERO
                : totalReceived.divide(BigDecimal.valueOf(totalStudents), 2, RoundingMode.HALF_UP));
        // 历史赠课补发只加可消课时，不改营收与赠课成本；页脚把分母口径写清楚
        int backfilled = giftBackfillService.backfilledLessons(orgId,
                range.start().atStartOfDay(), range.end().atTime(23, 59, 59));
        summary.put("giftBackfillLessons", backfilled);
        summary.put("footerNote", backfilled > 0
                ? "含历史补发 " + backfilled + " 课时，课消率分母（可消课时）相应增加，赠课成本不变"
                : "课消率分母为可消课时，不含未发放课时");
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("from", range.start().toString());
        result.put("to", range.end().toString());
        result.put("summary", summary);
        result.put("items", rows);
        return Result.ok(result);
    }

    /**
     * 渠道 ROI：投入成本、线索、签约、回收营收与 ROI，看清楚哪个渠道值得继续投
     */
    @GetMapping("/channel-roi")
    public Result<Map<String, Object>> channelRoi(@RequestParam(required = false) String from,
                                                  @RequestParam(required = false) String to) {
        scopeService.requireReportView();
        Range range = range(from, to);
        Long orgId = UserContext.orgId();
        Long campus = scopeService.reportCampusFilter(null);
        List<MktChannel> channels = channelMapper.selectList(new LambdaQueryWrapper<MktChannel>()
                .eq(MktChannel::getOrgId, orgId)
                .eq(campus != null, MktChannel::getCampusId, campus)
                .orderByAsc(MktChannel::getId));
        List<Lead> leads = leadMapper.selectList(new LambdaQueryWrapper<Lead>()
                .eq(Lead::getOrgId, orgId)
                .eq(campus != null, Lead::getCampusId, campus)
                .ge(Lead::getCreatedAt, range.start().atStartOfDay())
                .le(Lead::getCreatedAt, range.end().atTime(23, 59, 59)));
        Map<String, List<Lead>> leadsByCode = leads.stream()
                .filter(l -> l.getChannelCode() != null && !l.getChannelCode().isBlank())
                .collect(Collectors.groupingBy(l -> l.getChannelCode().toUpperCase()));

        // 渠道 → 学员：历史线索里已转学员的也算这个渠道带来的
        Map<String, Set<Long>> studentsByCode = new HashMap<>();
        for (Lead lead : leadMapper.selectList(new LambdaQueryWrapper<Lead>()
                .eq(Lead::getOrgId, orgId)
                .eq(campus != null, Lead::getCampusId, campus)
                .isNotNull(Lead::getChannelCode)
                .isNotNull(Lead::getStudentId))) {
            studentsByCode.computeIfAbsent(lead.getChannelCode().toUpperCase(), k -> new HashSet<>())
                    .add(lead.getStudentId());
        }
        List<EduOrder> orders = orderMapper.selectList(new LambdaQueryWrapper<EduOrder>()
                .eq(EduOrder::getOrgId, orgId)
                .eq(campus != null, EduOrder::getCampusId, campus)
                .ge(EduOrder::getCreatedAt, range.start().atStartOfDay())
                .le(EduOrder::getCreatedAt, range.end().atTime(23, 59, 59)));
        Map<Long, EduOrder> orderById = orders.stream()
                .collect(Collectors.toMap(EduOrder::getId, Function.identity(), (a, b) -> a));

        List<Map<String, Object>> rows = new ArrayList<>();
        BigDecimal totalCost = BigDecimal.ZERO;
        BigDecimal totalRevenue = BigDecimal.ZERO;
        for (MktChannel channel : channels) {
            String code = channel.getCode() == null ? "" : channel.getCode().toUpperCase();
            List<Lead> related = leadsByCode.getOrDefault(code, List.of());
            long signed = related.stream().filter(l -> "SIGNED".equals(l.getStage())).count();
            Set<Long> students = studentsByCode.getOrDefault(code, Set.of());
            BigDecimal revenue = BigDecimal.ZERO;
            int orderCount = 0;
            for (EduOrder order : orderById.values()) {
                if (order.getStudentId() != null && students.contains(order.getStudentId())
                        && !"CANCELLED".equals(order.getStatus()) && !"REFUNDED".equals(order.getStatus())) {
                    revenue = revenue.add(nz(order.getPaid()));
                    orderCount++;
                }
            }
            BigDecimal cost = nz(channel.getCost());
            totalCost = totalCost.add(cost);
            totalRevenue = totalRevenue.add(revenue);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("channelId", channel.getId());
            row.put("name", channel.getName());
            row.put("code", channel.getCode());
            row.put("status", channel.getStatus());
            row.put("cost", money(cost));
            row.put("leads", related.size());
            row.put("signed", signed);
            row.put("signedRate", related.isEmpty() ? 0
                    : Math.round(signed * 1000.0 / related.size()) / 10.0);
            row.put("students", students.size());
            row.put("orderCount", orderCount);
            row.put("revenue", money(revenue));
            row.put("roi", cost.compareTo(BigDecimal.ZERO) <= 0 ? null
                    : revenue.divide(cost, 2, RoundingMode.HALF_UP));
            row.put("netGain", money(revenue.subtract(cost)));
            rows.add(row);
        }
        rows.sort((a, b) -> new BigDecimal(String.valueOf(b.get("revenue")))
                .compareTo(new BigDecimal(String.valueOf(a.get("revenue")))));
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("channelCount", channels.size());
        summary.put("totalCost", money(totalCost));
        summary.put("totalRevenue", money(totalRevenue));
        summary.put("roi", totalCost.compareTo(BigDecimal.ZERO) <= 0 ? null
                : totalRevenue.divide(totalCost, 2, RoundingMode.HALF_UP));
        summary.put("netGain", money(totalRevenue.subtract(totalCost)));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("from", range.start().toString());
        result.put("to", range.end().toString());
        result.put("summary", summary);
        result.put("items", rows);
        return Result.ok(result);
    }

    /**
     * 渠道触点独立报表：扫码量、去重触达、新线索和成交，一眼看清渠道前端到后端的漏斗
     */
    @GetMapping("/channel-touch")
    public Result<Map<String, Object>> channelTouch(@RequestParam(required = false) String from,
                                                    @RequestParam(required = false) String to) {
        scopeService.requireReportView();
        Range range = range(from, to);
        Long orgId = UserContext.orgId();
        Long campus = scopeService.reportCampusFilter(null);
        List<MktChannel> channels = channelMapper.selectList(new LambdaQueryWrapper<MktChannel>()
                .eq(MktChannel::getOrgId, orgId)
                .eq(campus != null, MktChannel::getCampusId, campus)
                .orderByAsc(MktChannel::getId));
        List<MktChannelScan> scans = scanMapper.selectList(new LambdaQueryWrapper<MktChannelScan>()
                .eq(MktChannelScan::getOrgId, orgId)
                .ge(MktChannelScan::getCreatedAt, range.start().atStartOfDay())
                .le(MktChannelScan::getCreatedAt, range.end().atTime(23, 59, 59)));
        Map<String, List<MktChannelScan>> scansByCode = scans.stream()
                .filter(s -> s.getCode() != null && !s.getCode().isBlank())
                .collect(Collectors.groupingBy(s -> s.getCode().toUpperCase()));
        List<Lead> leads = leadMapper.selectList(new LambdaQueryWrapper<Lead>()
                .eq(Lead::getOrgId, orgId)
                .eq(campus != null, Lead::getCampusId, campus)
                .isNotNull(Lead::getChannelCode)
                .ge(Lead::getCreatedAt, range.start().atStartOfDay())
                .le(Lead::getCreatedAt, range.end().atTime(23, 59, 59)));
        Map<String, List<Lead>> leadsByCode = leads.stream()
                .collect(Collectors.groupingBy(l -> l.getChannelCode().toUpperCase()));
        Map<String, Set<Long>> studentsByCode = new HashMap<>();
        for (Lead lead : leadMapper.selectList(new LambdaQueryWrapper<Lead>()
                .eq(Lead::getOrgId, orgId)
                .eq(campus != null, Lead::getCampusId, campus)
                .isNotNull(Lead::getChannelCode)
                .isNotNull(Lead::getStudentId))) {
            studentsByCode.computeIfAbsent(lead.getChannelCode().toUpperCase(), k -> new HashSet<>())
                    .add(lead.getStudentId());
        }

        List<Map<String, Object>> rows = new ArrayList<>();
        long totalScans = 0;
        long totalUnique = 0;
        long totalLeads = 0;
        long totalSigned = 0;
        for (MktChannel channel : channels) {
            String code = channel.getCode() == null ? "" : channel.getCode().toUpperCase();
            List<MktChannelScan> channelScans = scansByCode.getOrDefault(code, List.of());
            Set<String> visitors = new HashSet<>();
            for (MktChannelScan scan : channelScans) {
                if (scan.getIp() != null && !scan.getIp().isBlank()) {
                    visitors.add(scan.getIp());
                } else {
                    visitors.add("anonymous-" + scan.getId());
                }
            }
            List<Lead> related = leadsByCode.getOrDefault(code, List.of());
            long signed = related.stream().filter(l -> "SIGNED".equals(l.getStage())).count();
            Set<Long> students = studentsByCode.getOrDefault(code, Set.of());
            totalScans += channelScans.size();
            totalUnique += visitors.size();
            totalLeads += related.size();
            totalSigned += signed;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("channelId", channel.getId());
            row.put("name", channel.getName());
            row.put("code", channel.getCode());
            row.put("status", channel.getStatus());
            row.put("scans", channelScans.size());
            row.put("uniqueTouches", visitors.size());
            row.put("leads", related.size());
            row.put("leadsRate", visitors.isEmpty() ? 0
                    : Math.round(related.size() * 1000.0 / visitors.size()) / 10.0);
            row.put("signed", signed);
            row.put("signedRate", related.isEmpty() ? 0
                    : Math.round(signed * 1000.0 / related.size()) / 10.0);
            row.put("students", students.size());
            rows.add(row);
        }
        rows.sort((a, b) -> Long.compare(((Number) b.get("scans")).longValue(),
                ((Number) a.get("scans")).longValue()));
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("totalScans", totalScans);
        summary.put("totalUnique", totalUnique);
        summary.put("totalLeads", totalLeads);
        summary.put("totalSigned", totalSigned);
        summary.put("leadRate", totalUnique == 0 ? 0
                : Math.round(totalLeads * 1000.0 / totalUnique) / 10.0);
        summary.put("signedRate", totalLeads == 0 ? 0
                : Math.round(totalSigned * 1000.0 / totalLeads) / 10.0);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("from", range.start().toString());
        result.put("to", range.end().toString());
        result.put("summary", summary);
        result.put("items", rows);
        return Result.ok(result);
    }

    /**
     * 教师绩效：课次、课时、出勤、打卡均分与反馈量，续费与家长口碑一起看
     */
    @GetMapping("/teacher-performance")
    public Result<Map<String, Object>> teacherPerformance(@RequestParam(required = false) String from,
                                                          @RequestParam(required = false) String to) {
        scopeService.requireReportView();
        Range range = range(from, to);
        Long orgId = UserContext.orgId();
        Long campus = scopeService.reportCampusFilter(null);
        Map<Long, SysUser> users = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getOrgId, orgId)
                        .ne(SysUser::getRole, "PARENT")).stream()
                .collect(Collectors.toMap(SysUser::getId, Function.identity()));
        List<EduClass> classes = classMapper.selectList(new LambdaQueryWrapper<EduClass>()
                .eq(EduClass::getOrgId, orgId)
                .eq(campus != null, EduClass::getCampusId, campus));
        Map<Long, List<EduClass>> classesByTeacher = classes.stream()
                .filter(c -> c.getTeacherId() != null)
                .collect(Collectors.groupingBy(EduClass::getTeacherId));
        Map<Long, List<Student>> studentsByClass = studentMapper.selectList(new LambdaQueryWrapper<Student>()
                        .eq(Student::getOrgId, orgId)
                        .eq(campus != null, Student::getCampusId, campus)
                        .isNotNull(Student::getClassId))
                .stream().collect(Collectors.groupingBy(Student::getClassId));

        List<Lesson> lessons = lessonMapper.selectList(new LambdaQueryWrapper<Lesson>()
                .eq(Lesson::getOrgId, orgId)
                .eq(campus != null, Lesson::getCampusId, campus)
                .between(Lesson::getLessonDate, range.start(), range.end()));
        List<Attendance> attendances = lessons.isEmpty() ? List.of()
                : attendanceMapper.selectList(new LambdaQueryWrapper<Attendance>()
                .in(Attendance::getLessonId, lessons.stream().map(Lesson::getId).toList()));
        Map<Long, List<Attendance>> attendanceByLesson = attendances.stream()
                .collect(Collectors.groupingBy(Attendance::getLessonId));
        List<Checkin> checkins = checkinMapper.selectList(new LambdaQueryWrapper<Checkin>()
                .eq(Checkin::getOrgId, orgId)
                .between(Checkin::getCheckinDate, range.start(), range.end()));
        Map<Long, List<Checkin>> checkinsByStudent = checkins.stream()
                .collect(Collectors.groupingBy(Checkin::getStudentId));
        List<Feedback> feedbacks = feedbackMapper.selectList(new LambdaQueryWrapper<Feedback>()
                .eq(Feedback::getOrgId, orgId)
                .between(Feedback::getFeedbackDate, range.start(), range.end()));

        Set<Long> teacherIds = new LinkedHashSet<>(classesByTeacher.keySet());
        lessons.stream().map(Lesson::getTeacherId).filter(Objects::nonNull).forEach(teacherIds::add);

        List<Map<String, Object>> rows = new ArrayList<>();
        for (Long teacherId : teacherIds) {
            SysUser teacher = users.get(teacherId);
            if (teacher == null) {
                continue;
            }
            List<Lesson> own = lessons.stream()
                    .filter(l -> Objects.equals(l.getTeacherId(), teacherId)).toList();
            long finished = own.stream().filter(l -> "FINISHED".equals(l.getStatus())).count();
            int hours = own.stream().mapToInt(l -> minutes(l.getStartTime(), l.getEndTime())).sum() / 60;
            int[] attendance = new int[2];
            for (Lesson lesson : own) {
                for (Attendance item : attendanceByLesson.getOrDefault(lesson.getId(), List.of())) {
                    if (!Set.of("PRESENT", "ABSENT", "LEAVE").contains(item.getStatus())) {
                        continue;
                    }
                    attendance[1]++;
                    if ("PRESENT".equals(item.getStatus())) {
                        attendance[0]++;
                    }
                }
            }
            List<Student> myStudents = classesByTeacher.getOrDefault(teacherId, List.of()).stream()
                    .flatMap(c -> studentsByClass.getOrDefault(c.getId(), List.of()).stream()).toList();
            List<Checkin> myCheckins = myStudents.stream()
                    .flatMap(s -> checkinsByStudent.getOrDefault(s.getId(), List.of()).stream()).toList();
            double avgScore = myCheckins.stream().filter(c -> c.getScore() != null)
                    .mapToInt(Checkin::getScore).average().orElse(0);
            long feedbackCount = feedbacks.stream()
                    .filter(f -> Objects.equals(f.getTeacherId(), teacherId)).count();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("teacherId", teacherId);
            row.put("teacherName", teacher.getName());
            row.put("role", teacher.getRole());
            row.put("classes", classesByTeacher.getOrDefault(teacherId, List.of()).size());
            row.put("students", myStudents.size());
            row.put("plannedLessons", own.size());
            row.put("finishedLessons", finished);
            row.put("hours", hours);
            row.put("attendanceRate", attendance[1] == 0 ? 0
                    : Math.round(attendance[0] * 1000.0 / attendance[1]) / 10.0);
            row.put("checkinCount", myCheckins.size());
            row.put("avgCheckinScore", Math.round(avgScore * 10) / 10.0);
            row.put("feedbackCount", feedbackCount);
            rows.add(row);
        }
        rows.sort((a, b) -> Long.compare(((Number) b.get("finishedLessons")).longValue(),
                ((Number) a.get("finishedLessons")).longValue()));
        long totalFinished = rows.stream().mapToLong(r -> ((Number) r.get("finishedLessons")).longValue()).sum();
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("teacherCount", rows.size());
        summary.put("finishedLessons", totalFinished);
        summary.put("avgLessons", rows.isEmpty() ? 0 : Math.round(totalFinished * 10.0 / rows.size()) / 10.0);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("from", range.start().toString());
        result.put("to", range.end().toString());
        result.put("summary", summary);
        result.put("items", rows);
        return Result.ok(result);
    }

    /**
     * 满班率：班级在读人数 / 满班人数，帮校长决定该扩班还是该合并
     */
    @GetMapping("/fill-rate")
    public Result<Map<String, Object>> fillRate() {
        scopeService.requireReportView();
        Long orgId = UserContext.orgId();
        Long campus = scopeService.reportCampusFilter(null);
        List<EduClass> classes = classMapper.selectList(new LambdaQueryWrapper<EduClass>()
                .eq(EduClass::getOrgId, orgId)
                .eq(campus != null, EduClass::getCampusId, campus)
                .orderByAsc(EduClass::getId));
        Map<Long, Long> counts = studentMapper.selectList(new LambdaQueryWrapper<Student>()
                        .eq(Student::getOrgId, orgId)
                        .eq(campus != null, Student::getCampusId, campus)
                        .ne(Student::getStatus, "LOST")
                        .isNotNull(Student::getClassId))
                .stream().collect(Collectors.groupingBy(Student::getClassId, Collectors.counting()));
        Map<Long, String> teachers = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getOrgId, orgId)).stream()
                .collect(Collectors.toMap(SysUser::getId, SysUser::getName));
        Map<Long, String> campusNames = campusMapper.selectList(new LambdaQueryWrapper<Campus>()
                        .eq(Campus::getOrgId, orgId)).stream()
                .collect(Collectors.toMap(Campus::getId, Campus::getName));
        List<Map<String, Object>> rows = new ArrayList<>();
        int totalCapacity = 0;
        int totalStudents = 0;
        int fullClasses = 0;
        int lowClasses = 0;
        for (EduClass clazz : classes) {
            int capacity = clazz.getCapacity() == null || clazz.getCapacity() <= 0 ? 12 : clazz.getCapacity();
            long count = counts.getOrDefault(clazz.getId(), 0L);
            int rate = (int) Math.round(count * 100.0 / capacity);
            totalCapacity += capacity;
            totalStudents += (int) count;
            if (rate >= 100) {
                fullClasses++;
            }
            if (rate < 50) {
                lowClasses++;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("classId", clazz.getId());
            row.put("name", clazz.getName());
            row.put("campusName", campusNames.getOrDefault(clazz.getCampusId(), "总部"));
            row.put("teacherName", clazz.getTeacherId() == null ? "" : teachers.getOrDefault(clazz.getTeacherId(), ""));
            row.put("courseName", clazz.getCourseName());
            row.put("capacity", capacity);
            row.put("students", count);
            row.put("fillRate", rate);
            row.put("status", rate >= 100 ? "FULL" : rate >= 50 ? "NORMAL" : "LOW");
            rows.add(row);
        }
        rows.sort((a, b) -> Integer.compare(((Number) b.get("fillRate")).intValue(),
                ((Number) a.get("fillRate")).intValue()));
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("classCount", classes.size());
        summary.put("totalCapacity", totalCapacity);
        summary.put("totalStudents", totalStudents);
        summary.put("avgFillRate", totalCapacity == 0 ? 0 : Math.round(totalStudents * 1000.0 / totalCapacity) / 10.0);
        summary.put("fullClasses", fullClasses);
        summary.put("lowClasses", lowClasses);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("summary", summary);
        result.put("items", rows);
        return Result.ok(result);
    }

    /**
     * 报表导出：教务概览 / 校区对比 / 教师绩效 / 班级进度 / 渠道 ROI / 渠道触点，
     * 返回 UTF-8 BOM 的 CSV（中文表头 + 合计行），时间区间与校区维度都按参数生效
     */
    @RequireAction("report.export")
    @GetMapping("/export")
    public ResponseEntity<byte[]> export(@RequestParam(required = false) String type,
                                         @RequestParam(required = false) String from,
                                         @RequestParam(required = false) String to,
                                         @RequestParam(required = false) Long campusId) {
        scopeService.requireReportView();
        permissionService.requireExport(UserContext.orgId(), UserContext.get().role(), "报表");
        Range range = range(from, to);
        // 校区维度与页面、PDF 同一口径：无「跨校区看数」只能导出本校区，跨校区请求返回 4032
        Long effectiveCampus = scopeService.reportCampusFilter(campusId);
        ReportExportService.ExportFile file = reportExportService.export(
                UserContext.orgId(), type, range.start(), range.end(), effectiveCampus);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("text/csv;charset=UTF-8"))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + file.fileName() + "\"")
                .body(file.content());
    }

    /**
     * 赠课成本：原赠按发放月、已撤销按撤销月归集，净成本允许为负（跨月撤销往期赠课）
     */
    @GetMapping("/gift-cost")
    public Result<Map<String, Object>> giftCost(@RequestParam(required = false) String from,
                                                @RequestParam(required = false) String to,
                                                @RequestParam(required = false) Long campusId) {
        scopeService.requireReportView();
        Range range = range(from, to);
        Long orgId = UserContext.orgId();
        Long reportCampus = scopeService.reportCampusFilter(campusId);
        List<EduGiftLedger> rows = giftLedgerMapper.selectList(new LambdaQueryWrapper<EduGiftLedger>()
                .eq(EduGiftLedger::getOrgId, orgId)
                .eq(reportCampus != null, EduGiftLedger::getCampusId, reportCampus)
                .orderByDesc(EduGiftLedger::getId));
        BigDecimal originalCost = BigDecimal.ZERO;
        BigDecimal revokedCost = BigDecimal.ZERO;
        int originalLessons = 0;
        int revokedLessons = 0;
        List<Map<String, Object>> items = new ArrayList<>();
        for (EduGiftLedger row : rows) {
            boolean issuedInRange = row.getCreatedAt() != null
                    && !row.getCreatedAt().toLocalDate().isBefore(range.start())
                    && !row.getCreatedAt().toLocalDate().isAfter(range.end());
            boolean revokedInRange = row.getRevokedAt() != null
                    && !row.getRevokedAt().toLocalDate().isBefore(range.start())
                    && !row.getRevokedAt().toLocalDate().isAfter(range.end());
            if (!issuedInRange && !revokedInRange) {
                continue;
            }
            BigDecimal cost = row.getCostAmount() == null ? BigDecimal.ZERO : row.getCostAmount();
            BigDecimal revoked = row.getRevokedCost() == null ? BigDecimal.ZERO : row.getRevokedCost();
            int lessons = row.getLessons() == null ? 0 : row.getLessons();
            int revokedCount = row.getRevokedLessons() == null ? 0 : row.getRevokedLessons();
            if (issuedInRange) {
                originalCost = originalCost.add(cost);
                originalLessons += lessons;
            }
            if (revokedInRange) {
                revokedCost = revokedCost.add(revoked);
                revokedLessons += revokedCount;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("orderId", row.getOrderId());
            item.put("studentId", row.getStudentId());
            item.put("lessons", lessons);
            item.put("standardUnitPrice", row.getStandardUnitPrice());
            item.put("costAmount", money(cost));
            item.put("revokedLessons", revokedCount);
            item.put("revokedCost", money(revoked));
            item.put("netCost", money(cost.subtract(revoked)));
            item.put("revokedAt", row.getRevokedAt());
            item.put("revokeReason", row.getRevokeReason());
            items.add(item);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("from", range.start().toString());
        result.put("to", range.end().toString());
        result.put("originalCost", money(originalCost));
        result.put("revokedCost", money(revokedCost));
        result.put("netCost", money(originalCost.subtract(revokedCost)));
        result.put("originalLessons", originalLessons);
        result.put("revokedLessons", revokedLessons);
        result.put("netLessons", originalLessons - revokedLessons);
        result.put("items", items);
        return Result.ok(result);
    }

    /**
     * 报表 PDF 导出（规格第五节）：7 张报表统一版式，内嵌思源黑体子集。
     * 同步阈值 2000 行：不超过直接返回文件流；超过返回 202 + taskId 到下载中心取。
     */
    @RequireAction("report.export")
    @PostMapping("/{code}/export/pdf")
    public ResponseEntity<?> exportPdf(@PathVariable String code,
                                       @RequestBody(required = false) ReportPdfExportService.ExportRequest body,
                                       HttpServletRequest request) {
        ReportPdfExportService.ExportResponse result = reportPdfExportService.export(code, body, clientIp(request));
        if (result.async()) {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("taskId", result.taskId());
            data.put("status", "PENDING");
            data.put("rowCount", result.rowCount());
            data.put("fileName", result.fileName());
            return ResponseEntity.status(202).body(Result.ok(data));
        }
        String encoded = URLEncoder.encode(result.fileName(), StandardCharsets.UTF_8).replace("+", "%20");
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"report.pdf\"; filename*=UTF-8''" + encoded)
                .header("X-Report-Rows", String.valueOf(result.rowCount()))
                .body(result.content());
    }

    /** 下载中心：默认只看自己的任务；有「跨校区看数」时可看全机构 */
    @GetMapping("/export/tasks")
    public Result<List<Map<String, Object>>> exportTasks(@RequestParam(required = false) String mine,
                                                         @RequestParam(required = false, defaultValue = "50") int limit) {
        return Result.ok(reportPdfExportService.tasks(mine, limit));
    }

    @GetMapping("/export/tasks/{taskId}")
    public Result<Map<String, Object>> exportTask(@PathVariable String taskId) {
        return Result.ok(reportPdfExportService.task(taskId));
    }

    @GetMapping("/export/tasks/{taskId}/file")
    public ResponseEntity<byte[]> exportTaskFile(@PathVariable String taskId) {
        ReportPdfExportService.DownloadFile file = reportPdfExportService.download(taskId);
        String encoded = URLEncoder.encode(file.fileName(), StandardCharsets.UTF_8).replace("+", "%20");
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"report.pdf\"; filename*=UTF-8''" + encoded)
                .body(file.content());
    }

    private static String clientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            int comma = forwarded.indexOf(',');
            return comma > 0 ? forwarded.substring(0, comma).trim() : forwarded.trim();
        }
        return request.getRemoteAddr();
    }

    private Range range(String from, String to) {
        LocalDate start = parseDate(from, LocalDate.now().withDayOfMonth(1));
        LocalDate end = parseDate(to, LocalDate.now());
        if (end.isBefore(start)) {
            end = start;
        }
        return new Range(start, end);
    }

    private static LocalDate parseDate(String text, LocalDate fallback) {
        if (text == null || text.isBlank()) {
            return fallback;
        }
        try {
            return LocalDate.parse(text.trim());
        } catch (Exception e) {
            return fallback;
        }
    }

    private static BigDecimal nz(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    private static BigDecimal money(BigDecimal value) {
        return (value == null ? BigDecimal.ZERO : value).setScale(2, RoundingMode.HALF_UP);
    }

    private static int minutes(String start, String end) {
        try {
            String[] s = start.split(":");
            String[] e = end.split(":");
            int from = Integer.parseInt(s[0]) * 60 + Integer.parseInt(s[1]);
            int to = Integer.parseInt(e[0]) * 60 + Integer.parseInt(e[1]);
            return Math.max(0, to - from);
        } catch (Exception ex) {
            return 60;
        }
    }
}
