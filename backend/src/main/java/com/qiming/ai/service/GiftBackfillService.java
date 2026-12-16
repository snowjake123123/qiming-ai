package com.qiming.ai.service;

import com.qiming.ai.common.BizException;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.EduGiftBackfillItem;
import com.qiming.ai.entity.EduGiftBackfillRun;
import com.qiming.ai.entity.HourPackage;
import com.qiming.ai.entity.Student;
import com.qiming.ai.mapper.EduGiftBackfillItemMapper;
import com.qiming.ai.mapper.EduGiftBackfillRunMapper;
import com.qiming.ai.mapper.HourPackageMapper;
import com.qiming.ai.mapper.StudentMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 历史 GIFT 补发课时（规格第三节）。
 *
 * <p>判定条件（全部满足才补）：台账存在且已审批、订单 GIFT + PAID、无待审批退费 / 撤销、
 * 台账未撤销过、缺口 &gt; 0。补发量 = 台账课时 − 已发放流水合计；流水写
 * {@code GIFT_BACKFILL} 且不新增台账行，避免赠课成本双计。</p>
 *
 * <p>三重幂等：{@code uk_backfill_ledger} 唯一键、执行前重算缺口、课包按预期值条件更新。
 * 每条单独立事务，失败不影响其他单，失败明细可用新批次重试。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class GiftBackfillService {

    /** 服务启动时刻：只处理在此之前已审批的历史台账，避免和正在审批的单竞争 */
    private static final LocalDateTime STARTED_AT = LocalDateTime.now();

    private static final DateTimeFormatter BATCH_TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    private static final String HOUR_LOG_TYPES =
            "'GRANT','ENROLL','RENEW','RETAIL','GIFT_BACKFILL','GIFT_REVOKE','REFUND','CANCEL'";

    private static final int MAX_BATCH = 200;

    private final JdbcTemplate jdbcTemplate;
    private final StudentMapper studentMapper;
    private final HourPackageMapper packageMapper;
    private final EduGiftBackfillRunMapper runMapper;
    private final EduGiftBackfillItemMapper itemMapper;
    private final EnrollmentService enrollmentService;
    private final PlatformTransactionManager transactionManager;

    // ==================== 查询 ====================

    /** 差异清单：台账有、课包缺的历史赠课单，含缺口与跳过原因 */
    public Map<String, Object> diff(Long orgId, int limit) {
        List<Map<String, Object>> rows = loadCandidates(orgId, null, limit);
        List<Map<String, Object>> items = new ArrayList<>();
        int ready = 0;
        int skipped = 0;
        int gapTotal = 0;
        for (Map<String, Object> row : rows) {
            Map<String, Object> item = evaluate(row);
            if ("READY".equals(item.get("status"))) {
                ready++;
                gapTotal += intOf(item.get("gap"));
            } else {
                skipped++;
            }
            items.add(item);
        }
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("count", items.size());
        summary.put("ready", ready);
        summary.put("skipped", skipped);
        summary.put("gapTotal", gapTotal);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("summary", summary);
        result.put("items", items);
        return result;
    }

    /** 预演：只出报告不写库（不消耗批次、不写明细） */
    public Map<String, Object> dryRun(Long orgId, int limit) {
        Map<String, Object> result = diff(orgId, limit);
        result.put("mode", "DRY");
        return result;
    }

    /** 执行记录：页面展示最近批次 */
    public List<Map<String, Object>> runs(Long orgId, int limit) {
        int size = Math.max(1, Math.min(limit, 100));
        return jdbcTemplate.query("SELECT id, batch_no, mode, total_count, success_count, skip_count, fail_count,"
                        + " operator_id, reason, created_at FROM edu_gift_backfill_run"
                        + (orgId == null ? "" : " WHERE org_id = ?")
                        + " ORDER BY id DESC LIMIT " + size,
                (rs, rowNum) -> {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("id", rs.getLong("id"));
                    item.put("batchNo", rs.getString("batch_no"));
                    item.put("mode", rs.getString("mode"));
                    item.put("totalCount", rs.getInt("total_count"));
                    item.put("successCount", rs.getInt("success_count"));
                    item.put("skipCount", rs.getInt("skip_count"));
                    item.put("failCount", rs.getInt("fail_count"));
                    item.put("operatorId", rs.getLong("operator_id"));
                    item.put("reason", rs.getString("reason"));
                    item.put("createdAt", rs.getObject("created_at"));
                    return item;
                }, orgId == null ? new Object[]{} : new Object[]{orgId});
    }

    // ==================== 执行 ====================

    /**
     * 批量执行：每条单独立事务；成功 / 跳过 / 失败分别计数，全部结束后写回批次统计
     */
    public Map<String, Object> execute(Long orgId, Long operatorId, String batchNo, String reason,
                                       List<Long> orderIds) {
        requireReason(reason);
        String batch = normalizeBatch(batchNo);
        Long exists = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM edu_gift_backfill_run WHERE batch_no = ?", Long.class, batch);
        if (exists != null && exists > 0) {
            throw new BizException(400, "批次号 " + batch + " 已存在，请换一个批次号后重试");
        }
        EduGiftBackfillRun run = new EduGiftBackfillRun();
        run.setOrgId(orgId);
        run.setBatchNo(batch);
        run.setMode("EXEC");
        run.setTotalCount(0);
        run.setSuccessCount(0);
        run.setSkipCount(0);
        run.setFailCount(0);
        run.setOperatorId(operatorId);
        run.setReason(clip(reason, 200));
        run.setCreatedAt(LocalDateTime.now());
        runMapper.insert(run);

        List<Map<String, Object>> candidates = loadCandidates(orgId, orderIds, MAX_BATCH);
        int success = 0;
        int skip = 0;
        int fail = 0;
        List<Map<String, Object>> details = new ArrayList<>();
        for (Map<String, Object> candidate : candidates) {
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("orderId", longOf(candidate.get("order_id")));
            detail.put("ledgerId", longOf(candidate.get("ledger_id")));
            try {
                ApplyResult result = applyInTransaction(run, candidate, reason, batch);
                detail.put("status", result.status());
                detail.put("lessons", result.lessons());
                detail.put("message", result.message());
                if ("SUCCESS".equals(result.status())) {
                    success++;
                } else {
                    skip++;
                }
            } catch (Exception e) {
                fail++;
                String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                detail.put("status", "FAIL");
                detail.put("lessons", 0);
                detail.put("message", clip(message, 200));
                recordItem(run.getId(), longOf(candidate.get("org_id")), longOf(candidate.get("order_id")),
                        longOf(candidate.get("ledger_id")), 0, "FAIL", message);
                log.warn("gift backfill failed for order {}: {}", candidate.get("order_id"), message);
            }
            details.add(detail);
        }
        run.setTotalCount(success + skip + fail);
        run.setSuccessCount(success);
        run.setSkipCount(skip);
        run.setFailCount(fail);
        runMapper.updateById(run);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("batchNo", batch);
        result.put("total", run.getTotalCount());
        result.put("success", success);
        result.put("skip", skip);
        result.put("fail", fail);
        result.put("items", details);
        return result;
    }

    /**
     * 单笔兜底：同一台账补过一次后返回 400「该台账已补发」
     */
    public Map<String, Object> single(Long orgId, Long operatorId, Long orderId, String reason) {
        requireReason(reason);
        Map<String, Object> row = jdbcTemplate.query(
                "SELECT id AS ledger_id, org_id, order_id, student_id, lessons, revoked_lessons, approved_by"
                        + " FROM edu_gift_ledger WHERE org_id = ? AND order_id = ? ORDER BY id DESC LIMIT 1",
                rs -> rs.next() ? rowMap(rs) : null, orgId, orderId);
        if (row == null) {
            throw new BizException(400, "该订单没有赠送台账，无法补发");
        }
        Long ledgerId = longOf(row.get("ledger_id"));
        EduGiftBackfillItem existing = itemMapper.selectOne(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<EduGiftBackfillItem>()
                        .eq(EduGiftBackfillItem::getLedgerId, ledgerId).last("limit 1"));
        if (existing != null && "SUCCESS".equals(existing.getStatus())) {
            throw new BizException(400, "该台账已补发");
        }
        String batch = "GB-S-" + LocalDateTime.now().format(BATCH_TIME) + "-" + ledgerId;
        EduGiftBackfillRun run = new EduGiftBackfillRun();
        run.setOrgId(orgId);
        run.setBatchNo(clip(batch, 32));
        run.setMode("EXEC");
        run.setTotalCount(1);
        run.setSuccessCount(0);
        run.setSkipCount(0);
        run.setFailCount(0);
        run.setOperatorId(operatorId);
        run.setReason(clip(reason, 200));
        run.setCreatedAt(LocalDateTime.now());
        runMapper.insert(run);
        ApplyResult result = applyInTransaction(run, row, reason, run.getBatchNo());
        run.setSuccessCount("SUCCESS".equals(result.status()) ? 1 : 0);
        run.setSkipCount("SUCCESS".equals(result.status()) ? 0 : 1);
        runMapper.updateById(run);
        if (!"SUCCESS".equals(result.status())) {
            throw new BizException(400, "该订单未补发：" + result.message());
        }
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("orderId", orderId);
        view.put("ledgerId", ledgerId);
        view.put("lessons", result.lessons());
        view.put("status", result.status());
        view.put("batchNo", run.getBatchNo());
        return view;
    }

    // ==================== 内部 ====================

    private ApplyResult applyInTransaction(EduGiftBackfillRun run, Map<String, Object> candidate,
                                           String reason, String batchNo) {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        return template.execute(status -> applyOne(run, candidate, reason, batchNo));
    }

    /**
     * 单条执行：事务内重新计算缺口（第二重幂等），课包按预期值条件更新（第三重幂等）
     */
    private ApplyResult applyOne(EduGiftBackfillRun run, Map<String, Object> candidate,
                                 String reason, String batchNo) {
        Long ledgerId = longOf(candidate.get("ledger_id"));
        EduGiftBackfillItem existing = itemMapper.selectOne(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<EduGiftBackfillItem>()
                        .eq(EduGiftBackfillItem::getLedgerId, ledgerId).last("limit 1"));
        if (existing != null && "SUCCESS".equals(existing.getStatus())) {
            return new ApplyResult("SKIP", 0, "该台账已补发");
        }
        // 执行前重算：状态 / 在途审批 / 缺口都可能在上一次预演后变化
        Map<String, Object> fresh = loadCandidate(ledgerId);
        if (fresh == null) {
            return new ApplyResult("SKIP", 0, "台账不存在");
        }
        Map<String, Object> evaluated = evaluate(fresh);
        if (!"READY".equals(evaluated.get("status"))) {
            int lessons = 0;
            recordItem(run.getId(), longOf(fresh.get("org_id")), longOf(fresh.get("order_id")), ledgerId,
                    lessons, "SKIP", String.valueOf(evaluated.get("message")));
            return new ApplyResult("SKIP", lessons, String.valueOf(evaluated.get("message")));
        }
        Long orgId = longOf(fresh.get("org_id"));
        Long orderId = longOf(fresh.get("order_id"));
        int gap = intOf(evaluated.get("gap"));
        Student student = studentMapper.selectById(longOf(fresh.get("student_id")));
        if (student == null) {
            throw new BizException("赠课学员不存在，无法补发课时");
        }
        HourPackage pkg = packageMapper.selectOne(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<HourPackage>()
                        .eq(HourPackage::getOrgId, orgId)
                        .eq(HourPackage::getOrderId, orderId)
                        .ne(HourPackage::getStatus, "REFUNDED")
                        .orderByDesc(HourPackage::getId)
                        .last("limit 1"));
        String remark = "历史赠课补发 " + gap + " 课时（批次 " + batchNo + "）";
        if (pkg == null) {
            HourPackage created = new HourPackage();
            created.setOrgId(orgId);
            created.setStudentId(student.getId());
            created.setCourseId(longOf(fresh.get("course_id")));
            String courseName = str(fresh.get("course_name"));
            created.setName((courseName == null || courseName.isBlank() ? "历史赠课" : courseName)
                    + " 课包 " + gap + " 课时（历史补发）");
            created.setTotalHours(gap);
            created.setUsedHours(0);
            created.setExpireDate(student.getEnrollEndDate());
            created.setStatus("ACTIVE");
            created.setOrderId(orderId);
            created.setCreatedAt(LocalDateTime.now());
            packageMapper.insert(created);
        } else {
            // 条件更新：课包总量必须是本次事务里读到的值，防止并发调整后被覆盖
            int expected = pkg.getTotalHours() == null ? 0 : pkg.getTotalHours();
            int updated = jdbcTemplate.update("UPDATE edu_hour_package SET total_hours = total_hours + ?,"
                            + " status = 'ACTIVE' WHERE id = ? AND total_hours = ?",
                    gap, pkg.getId(), expected);
            if (updated == 0) {
                throw new BizException("课包课时已被调整，请重新预演后重试");
            }
        }
        // 流水写 GIFT_BACKFILL：家长端课时流水可见，但不动台账、不重算成本
        enrollmentService.applyHours(student, orderId, gap, "GIFT_BACKFILL", remark, null,
                "GIFT_LEDGER", ledgerId);
        String note = " | 历史赠课补发 " + gap + " 课时（批次 " + batchNo + "）";
        // 订单课时对齐台账，而不是在订单已有课时上继续累加：避免执行后 5 → 10 的重复加课时
        int ledgerLessons = intOf(fresh.get("lessons"));
        jdbcTemplate.update("UPDATE edu_order SET lessons = GREATEST(COALESCE(lessons, 0), ?),"
                + " pricing_note = CONCAT(COALESCE(pricing_note, ''), ?) WHERE id = ?",
                ledgerLessons, note, orderId);
        recordItem(run.getId(), orgId, orderId, ledgerId, gap, "SUCCESS", remark + "；" + clip(reason, 100));
        return new ApplyResult("SUCCESS", gap, remark);
    }

    private List<Map<String, Object>> loadCandidates(Long orgId, List<Long> orderIds, int limit) {
        int size = Math.max(1, Math.min(limit <= 0 ? MAX_BATCH : limit, MAX_BATCH));
        StringBuilder sql = new StringBuilder(
                "SELECT g.id AS ledger_id, g.org_id, g.order_id, g.student_id, g.lessons, g.revoked_lessons,"
                        + " g.approved_by, o.order_no, o.status AS order_status, o.pricing_mode, o.course_id,"
                        + " o.course_name, o.lessons AS order_lessons, s.name AS student_name"
                        + " FROM edu_gift_ledger g JOIN edu_order o ON o.id = g.order_id"
                        + " LEFT JOIN edu_student s ON s.id = g.student_id"
                        + " WHERE g.approved_by IS NOT NULL AND g.created_at < ?");
        List<Object> args = new ArrayList<>();
        args.add(STARTED_AT);
        if (orgId != null) {
            sql.append(" AND g.org_id = ?");
            args.add(orgId);
        }
        if (orderIds != null && !orderIds.isEmpty()) {
            sql.append(" AND g.order_id IN (");
            sql.append(String.join(",", java.util.Collections.nCopies(orderIds.size(), "?")));
            sql.append(")");
            args.addAll(orderIds);
        }
        sql.append(" ORDER BY g.org_id, g.id LIMIT ").append(size);
        return jdbcTemplate.query(sql.toString(), (rs, rowNum) -> rowMap(rs), args.toArray());
    }

    private Map<String, Object> loadCandidate(Long ledgerId) {
        List<Map<String, Object>> rows = jdbcTemplate.query(
                "SELECT g.id AS ledger_id, g.org_id, g.order_id, g.student_id, g.lessons, g.revoked_lessons,"
                        + " g.approved_by, o.order_no, o.status AS order_status, o.pricing_mode, o.course_id,"
                        + " o.course_name, o.lessons AS order_lessons, s.name AS student_name"
                        + " FROM edu_gift_ledger g JOIN edu_order o ON o.id = g.order_id"
                        + " LEFT JOIN edu_student s ON s.id = g.student_id WHERE g.id = ?",
                (rs, rowNum) -> rowMap(rs), ledgerId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** 判定 6 条 + 缺口计算；READY 表示可补发 */
    private Map<String, Object> evaluate(Map<String, Object> row) {
        Long orgId = longOf(row.get("org_id"));
        Long orderId = longOf(row.get("order_id"));
        Long ledgerId = longOf(row.get("ledger_id"));
        int ledgerLessons = intOf(row.get("lessons"));
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("ledgerId", ledgerId);
        item.put("orgId", orgId);
        item.put("orderId", orderId);
        item.put("orderNo", str(row.get("order_no")));
        item.put("studentId", longOf(row.get("student_id")));
        item.put("studentName", str(row.get("student_name")));
        item.put("ledgerLessons", ledgerLessons);
        item.put("orderLessons", intOf(row.get("order_lessons")));
        item.put("revokedLessons", intOf(row.get("revoked_lessons")));

        String skipped = skipReason(row);
        if (skipped != null) {
            item.put("status", "SKIP");
            item.put("reasonCode", skipped.split("\\|", 2)[0]);
            item.put("message", skipped.split("\\|", 2)[1]);
            item.put("gap", 0);
            return item;
        }
        int flowLessons = grantedLessons(orgId, orderId);
        int packageHours = packageHours(orgId, orderId);
        // 已发放口径取三者最大值：订单课时、订单维度流水、课包 total；任意一项已体现即不重复补
        int orderLessons = intOf(row.get("order_lessons"));
        int granted = Math.max(flowLessons, Math.max(packageHours, orderLessons));
        int gap = ledgerLessons - Math.max(0, granted);
        item.put("grantedLessons", granted);
        item.put("flowLessons", flowLessons);
        item.put("packageHours", packageHours);
        item.put("orderLessons", orderLessons);
        if (gap <= 0) {
            item.put("status", "SKIP");
            item.put("reasonCode", "NO_GAP");
            item.put("message", "已发放 " + granted + " 课时，无缺口");
            item.put("gap", 0);
            return item;
        }
        item.put("gap", gap);
        item.put("status", "READY");
        item.put("reasonCode", null);
        item.put("message", "待补发 " + gap + " 课时");
        return item;
    }

    /** 跳过原因：返回 null 表示可以继续算缺口 */
    private String skipReason(Map<String, Object> row) {
        if (intOf(row.get("revoked_lessons")) > 0) {
            return "REVOKED|该台账已撤销过赠课";
        }
        if (!"PAID".equals(str(row.get("order_status"))) || !"GIFT".equals(str(row.get("pricing_mode")))) {
            return "STATUS_NOT_PAID|订单不是已支付的赠课单";
        }
        if (row.get("approved_by") == null) {
            return "NOT_APPROVED|台账未审批，不补发";
        }
        Long orgId = longOf(row.get("org_id"));
        Long orderId = longOf(row.get("order_id"));
        Long pendingRefund = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM edu_refund WHERE org_id = ? AND order_id = ? AND status = 'PENDING'",
                Long.class, orgId, orderId);
        Long pendingRevoke = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM edu_gift_revoke WHERE org_id = ? AND order_id = ? AND status = 'PENDING'",
                Long.class, orgId, orderId);
        if ((pendingRefund != null && pendingRefund > 0) || (pendingRevoke != null && pendingRevoke > 0)) {
            return "PENDING_APPROVAL|存在待审批退费 / 赠课撤销，稍后再补";
        }
        Long success = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM edu_gift_backfill_item WHERE ledger_id = ? AND status = 'SUCCESS'",
                Long.class, longOf(row.get("ledger_id")));
        if (success != null && success > 0) {
            return "ALREADY_BACKFILLED|该台账已补发";
        }
        return null;
    }

    /**
     * 已发放课时：优先取订单维度流水合计（含补发与退费扣回）；
     * 老数据没有订单关联流水时回落到课包总量，避免对已发过课时的单重复补。
     */
    private int grantedLessons(Long orgId, Long orderId) {
        Integer flow = jdbcTemplate.queryForObject("SELECT COALESCE(SUM(hours), 0) FROM edu_lesson_hour_log"
                        + " WHERE org_id = ? AND order_id = ? AND type IN (" + HOUR_LOG_TYPES + ")",
                Integer.class, orgId, orderId);
        int sum = flow == null ? 0 : flow;
        if (sum > 0) {
            return sum;
        }
        return packageHours(orgId, orderId);
    }

    private int packageHours(Long orgId, Long orderId) {
        Integer total = jdbcTemplate.queryForObject("SELECT COALESCE(SUM(total_hours), 0) FROM edu_hour_package"
                        + " WHERE org_id = ? AND order_id = ? AND status <> 'REFUNDED'",
                Integer.class, orgId, orderId);
        return total == null ? 0 : total;
    }

    /**
     * 明细幂等：一条台账只保留一行；已成功的不覆盖，失败 / 跳过可用新批次重试（更新原行）。
     */
    private void recordItem(Long runId, Long orgId, Long orderId, Long ledgerId, int lessons,
                            String status, String message) {
        EduGiftBackfillItem existing = itemMapper.selectOne(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<EduGiftBackfillItem>()
                        .eq(EduGiftBackfillItem::getLedgerId, ledgerId).last("limit 1"));
        if (existing == null) {
            EduGiftBackfillItem item = new EduGiftBackfillItem();
            item.setRunId(runId);
            item.setOrgId(orgId);
            item.setOrderId(orderId);
            item.setLedgerId(ledgerId);
            item.setLessons(lessons);
            item.setStatus(status);
            item.setMessage(clip(message, 200));
            item.setCreatedAt(LocalDateTime.now());
            itemMapper.insert(item);
            return;
        }
        if ("SUCCESS".equals(existing.getStatus())) {
            return;
        }
        existing.setRunId(runId);
        existing.setLessons(lessons);
        existing.setStatus(status);
        existing.setMessage(clip(message, 200));
        existing.setCreatedAt(LocalDateTime.now());
        itemMapper.updateById(existing);
    }

    private void requireReason(String reason) {
        if (reason == null || reason.trim().length() < 5) {
            throw new BizException(4001, "请填写操作原因（不少于 5 个字）");
        }
    }

    private String normalizeBatch(String batchNo) {
        String batch = batchNo == null ? "" : batchNo.trim();
        if (batch.isEmpty()) {
            batch = "GB-" + LocalDateTime.now().format(BATCH_TIME);
        }
        if (batch.length() > 32) {
            throw new BizException(400, "批次号不能超过 32 个字符");
        }
        return batch;
    }

    private Map<String, Object> rowMap(java.sql.ResultSet rs) throws java.sql.SQLException {
        Map<String, Object> row = new LinkedHashMap<>();
        java.sql.ResultSetMetaData meta = rs.getMetaData();
        for (int i = 1; i <= meta.getColumnCount(); i++) {
            row.put(meta.getColumnLabel(i).toLowerCase(), rs.getObject(i));
        }
        return row;
    }

    private Long longOf(Object value) {
        if (value instanceof Number n) {
            return n.longValue();
        }
        if (value instanceof String text && !text.isBlank()) {
            try {
                return Long.valueOf(text.trim());
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }

    private int intOf(Object value) {
        if (value instanceof Number n) {
            return n.intValue();
        }
        return 0;
    }

    private String str(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private String clip(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    private record ApplyResult(String status, int lessons, String message) {
    }

    /** 供控制器判断当前账号是否可执行：仅校长 / 平台管理员 */
    public void requireAdmin() {
        String role = UserContext.get() == null ? null : UserContext.get().role();
        if (!"BOSS".equals(role) && !"PLATFORM_ADMIN".equals(role)) {
            throw new BizException(403, "仅校长或平台管理员可执行赠课补发");
        }
    }

    /** 列表展示用：当前机构已补发课时合计（报表页脚说明） */
    public int backfilledLessons(Long orgId, LocalDateTime from, LocalDateTime to) {
        Integer total = jdbcTemplate.queryForObject("SELECT COALESCE(SUM(hours), 0) FROM edu_lesson_hour_log"
                        + " WHERE org_id = ? AND type = 'GIFT_BACKFILL' AND created_at >= ? AND created_at <= ?",
                Integer.class, orgId, from, to);
        return total == null ? 0 : total;
    }
}
