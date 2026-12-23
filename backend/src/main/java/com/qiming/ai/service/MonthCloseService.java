package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.RevenueMath;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.EduContract;
import com.qiming.ai.entity.EduMonthClose;
import com.qiming.ai.entity.EduMonthCloseLog;
import com.qiming.ai.entity.EduOrder;
import com.qiming.ai.entity.EduRefund;
import com.qiming.ai.entity.EduTeacherPayroll;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.EduContractMapper;
import com.qiming.ai.mapper.EduMonthCloseLogMapper;
import com.qiming.ai.mapper.EduMonthCloseMapper;
import com.qiming.ai.mapper.EduOrderMapper;
import com.qiming.ai.mapper.EduRefundMapper;
import com.qiming.ai.mapper.EduTeacherPayrollMapper;
import com.qiming.ai.mapper.SysUserMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 月结锁定：已结束自然月锁定后报表读快照，锁定月的退费改走调整期入账；
 * 锁定月禁止再生成 / 确认 / 发放课酬，禁止补录该月订单。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MonthCloseService {

    public static final String STATUS_LOCKED = "LOCKED";
    public static final String STATUS_OPEN = "OPEN";

    private final EduMonthCloseMapper closeMapper;
    private final EduMonthCloseLogMapper logMapper;
    private final EduOrderMapper orderMapper;
    private final EduRefundMapper refundMapper;
    private final EduTeacherPayrollMapper payrollMapper;
    private final EduContractMapper contractMapper;
    private final SysUserMapper userMapper;
    private final PermissionService permissionService;

    private String userName(Long userId) {
        if (userId == null || userId <= 0) {
            return "系统";
        }
        SysUser user = userMapper.selectById(userId);
        return user == null || user.getName() == null ? "未知用户" : user.getName();
    }

    public record RefundAttribution(String entryMonth, String sourceMonth, boolean adjustment) {
    }

    public static String monthOf(LocalDateTime time) {
        return YearMonth.from(time == null ? LocalDateTime.now() : time).toString();
    }

    public static String currentMonth() {
        return YearMonth.from(LocalDate.now()).toString();
    }

    public EduMonthClose find(Long orgId, String month) {
        return closeMapper.selectOne(new LambdaQueryWrapper<EduMonthClose>()
                .eq(EduMonthClose::getOrgId, orgId)
                .eq(EduMonthClose::getMonth, month)
                .last("limit 1"));
    }

    public boolean isLocked(Long orgId, String month) {
        if (orgId == null || month == null) {
            return false;
        }
        EduMonthClose close = find(orgId, month);
        return close != null && STATUS_LOCKED.equals(close.getStatus());
    }

    // ==================== 锁定 / 解锁 / 预检 ====================

    @Transactional
    public Map<String, Object> lock(String month, boolean force, String reason) {
        requireLockRight();
        String target = requireMonth(month);
        if (target.compareTo(currentMonth()) >= 0) {
            throw new BizException(400, "只能锁定已结束的月份");
        }
        Long orgId = UserContext.orgId();
        EduMonthClose existing = find(orgId, target);
        if (existing != null && STATUS_LOCKED.equals(existing.getStatus())) {
            throw new BizException(400, "该月已锁定，如需重算请先解锁");
        }
        Map<String, Object> precheck = precheck(target);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> warnings = (List<Map<String, Object>>) precheck.get("warnings");
        boolean blocking = warnings.stream().anyMatch(w -> "BLOCK".equals(w.get("level")));
        if (blocking) {
            throw new BizException(400, "快照计算失败，无法锁定：" + precheck.get("snapshotError"));
        }
        boolean hasWarning = warnings.stream().anyMatch(w -> "WARN".equals(w.get("level")));
        if (hasWarning && !force) {
            throw new BizException(400, "该月存在 " + warnings.size() + " 项预检提醒，确认锁定请强制锁定并填写原因");
        }
        if (force && (reason == null || reason.isBlank())) {
            throw new BizException(400, "强制锁定必须填写原因");
        }
        Map<String, Object> snapshot = snapshot(target);
        boolean relock = existing != null;
        EduMonthClose row = existing == null ? new EduMonthClose() : existing;
        row.setOrgId(orgId);
        row.setMonth(target);
        row.setStatus(STATUS_LOCKED);
        row.setGrossReceived(money(snapshot.get("grossReceived")));
        row.setRefunded(money(snapshot.get("refunded")));
        row.setNetReceived(money(snapshot.get("netReceived")));
        row.setOrderCount(((Number) snapshot.get("orderCount")).intValue());
        row.setSnapshotJson(toJson(snapshot));
        row.setLockedBy(UserContext.userId());
        row.setLockedAt(LocalDateTime.now());
        row.setUpdatedAt(LocalDateTime.now());
        if (relock) {
            row.setRelockCount((row.getRelockCount() == null ? 0 : row.getRelockCount()) + 1);
            closeMapper.updateById(row);
        } else {
            row.setRelockCount(0);
            row.setCreatedAt(LocalDateTime.now());
            closeMapper.insert(row);
        }
        writeLog(target, relock ? "RELOCK" : "LOCK", reason, row.getSnapshotJson());
        return view(row);
    }

    @Transactional
    public Map<String, Object> unlock(String month, String reason) {
        requireLockRight();
        String target = requireMonth(month);
        if (reason == null || reason.trim().length() < 10) {
            throw new BizException(400, "解锁原因不少于 10 个字");
        }
        EduMonthClose row = find(UserContext.orgId(), target);
        if (row == null || !STATUS_LOCKED.equals(row.getStatus())) {
            throw new BizException(400, "该月未锁定，无需解锁");
        }
        // 解锁不删历史快照：旧快照写入日志，行上保留金额供追溯
        writeLog(target, "UNLOCK", reason, row.getSnapshotJson());
        row.setStatus(STATUS_OPEN);
        row.setUnlockReason(reason.trim());
        row.setUnlockedBy(UserContext.userId());
        row.setUnlockedAt(LocalDateTime.now());
        row.setUpdatedAt(LocalDateTime.now());
        closeMapper.updateById(row);
        return view(row);
    }

    public Map<String, Object> precheck(String month) {
        requireViewRight();
        String target = requireMonth(month);
        Long orgId = UserContext.orgId();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("month", target);
        EduMonthClose close = find(orgId, target);
        result.put("status", close == null ? STATUS_OPEN : close.getStatus());
        List<Map<String, Object>> warnings = new ArrayList<>();
        long pendingRefund = countPendingRefund(orgId, target);
        if (pendingRefund > 0) {
            warnings.add(warning("PENDING_REFUND", "WARN", pendingRefund, "该月存在待审批退费单，锁定后只能在调整期入账"));
        }
        long payrollDraft = countPayrollPending(orgId, target);
        if (payrollDraft > 0) {
            warnings.add(warning("PAYROLL_PENDING", "WARN", payrollDraft, "该月存在待提交 / 待复核课酬，锁定后不能再生成或确认"));
        }
        long pendingPricing = countPendingPricingOrder(orgId, target);
        if (pendingPricing > 0) {
            warnings.add(warning("ORDER_PENDING_PRICING", "WARN", pendingPricing, "该月存在待补录订单，锁定后不能再补录"));
        }
        long pendingSign = countPendingSignContract(orgId, target);
        if (pendingSign > 0) {
            warnings.add(warning("CONTRACT_PENDING_SIGN", "INFO", pendingSign, "该月存在待签署合同，不影响财务"));
        }
        Map<String, Object> snapshot;
        try {
            snapshot = snapshot(target);
            result.put("snapshot", snapshot);
        } catch (Exception e) {
            snapshot = Map.of();
            result.put("snapshotError", e.getMessage());
            warnings.add(warning("SNAPSHOT_FAILED", "BLOCK", 1, "快照计算失败：" + e.getMessage()));
        }
        result.put("warnings", warnings);
        result.put("lockedSnapshot", close != null && STATUS_LOCKED.equals(close.getStatus()) ? view(close) : null);
        return result;
    }

    public List<Map<String, Object>> list(String year) {
        requireViewRight();
        LambdaQueryWrapper<EduMonthClose> query = new LambdaQueryWrapper<EduMonthClose>()
                .eq(EduMonthClose::getOrgId, UserContext.orgId())
                .orderByAsc(EduMonthClose::getMonth);
        if (year != null && !year.isBlank()) {
            query.likeRight(EduMonthClose::getMonth, year.trim() + "-");
        }
        List<Map<String, Object>> items = new ArrayList<>();
        for (EduMonthClose row : closeMapper.selectList(query)) {
            items.add(view(row));
        }
        return items;
    }

    public List<Map<String, Object>> logs(String month) {
        requireViewRight();
        String target = requireMonth(month);
        List<Map<String, Object>> items = new ArrayList<>();
        for (EduMonthCloseLog row : logMapper.selectList(new LambdaQueryWrapper<EduMonthCloseLog>()
                .eq(EduMonthCloseLog::getOrgId, UserContext.orgId())
                .eq(EduMonthCloseLog::getMonth, target)
                .orderByDesc(EduMonthCloseLog::getId))) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", row.getId());
            item.put("month", row.getMonth());
            item.put("action", row.getAction());
            item.put("operatorId", row.getOperatorId());
            // 日志给姓名，前端不再暴露用户 ID
            item.put("operatorName", userName(row.getOperatorId()));
            item.put("reason", row.getReason());
            item.put("snapshotJson", row.getSnapshotJson());
            item.put("createdAt", row.getCreatedAt());
            items.add(item);
        }
        return items;
    }

    // ==================== 退费归属期 ====================

    /**
     * 退费归属：业务归属月 = 订单创建月；该月已锁则入调整期（取最近未锁月）
     */
    public RefundAttribution resolveRefundAttribution(EduOrder order) {
        String sourceMonth = monthOf(order == null ? null : order.getCreatedAt());
        if (!isLocked(UserContext.orgId(), sourceMonth)) {
            return new RefundAttribution(sourceMonth, sourceMonth, false);
        }
        return new RefundAttribution(openEntryMonth(), sourceMonth, true);
    }

    /**
     * 调整期 = 当前月未锁则当前月，否则向前找最近未锁月；全部锁死直接报错
     */
    public String openEntryMonth() {
        YearMonth cursor = YearMonth.from(LocalDate.now());
        for (int i = 0; i < 36; i++) {
            String month = cursor.toString();
            if (!isLocked(UserContext.orgId(), month)) {
                return month;
            }
            cursor = cursor.minusMonths(1);
        }
        throw new BizException(400, "所有可入账月份均已锁定");
    }

    // ==================== 禁写校验 ====================

    public void assertOrderEditable(EduOrder order) {
        String month = monthOf(order == null ? null : order.getCreatedAt());
        if (isLocked(UserContext.orgId(), month)) {
            throw new BizException(400, "该订单归属月已锁定，请先解锁或由财务在调整期登记");
        }
    }

    /**
     * 收款前校验：锁定月订单不能再登记收款（线上 / 线下同一口径），
     * 避免锁定月实收被改动，导致快照与实时数据不一致。
     */
    public void assertCollectable(EduOrder order) {
        String month = monthOf(order == null ? null : order.getCreatedAt());
        if (isLocked(UserContext.orgId(), month)) {
            throw new BizException(400, "该订单归属月（" + month
                    + "）已锁定，不能再登记收款；如确需入账请先解锁或由财务在调整期登记");
        }
    }

    public void assertPayrollWritable(String payMonth, String action) {
        if (isLocked(UserContext.orgId(), payMonth)) {
            throw new BizException(400, "该月已锁定，请走冲正+补发");
        }
    }

    // ==================== 报表辅助 ====================

    /**
     * 指定月份区间的锁定快照（报表优先读快照）
     */
    public List<EduMonthClose> lockedBetween(String fromMonth, String toMonth) {
        return closeMapper.selectList(new LambdaQueryWrapper<EduMonthClose>()
                .eq(EduMonthClose::getOrgId, UserContext.orgId())
                .eq(EduMonthClose::getStatus, STATUS_LOCKED)
                .ge(EduMonthClose::getMonth, fromMonth)
                .le(EduMonthClose::getMonth, toMonth)
                .orderByAsc(EduMonthClose::getMonth));
    }

    public Map<String, Object> snapshotView(EduMonthClose row) {
        return view(row);
    }

    // ==================== 内部 ====================

    private Map<String, Object> snapshot(String month) {
        Long orgId = UserContext.orgId();
        YearMonth ym = YearMonth.parse(month);
        LocalDateTime start = ym.atDay(1).atStartOfDay();
        LocalDateTime end = ym.atEndOfMonth().atTime(23, 59, 59);
        List<EduOrder> orders = orderMapper.selectList(new LambdaQueryWrapper<EduOrder>()
                .eq(EduOrder::getOrgId, orgId)
                .ge(EduOrder::getCreatedAt, start)
                .le(EduOrder::getCreatedAt, end));
        Map<Long, BigDecimal> refunds = new LinkedHashMap<>();
        if (!orders.isEmpty()) {
            for (EduRefund refund : refundMapper.selectList(new LambdaQueryWrapper<EduRefund>()
                    .eq(EduRefund::getOrgId, orgId)
                    .eq(EduRefund::getStatus, "DONE")
                    .in(EduRefund::getOrderId, orders.stream().map(EduOrder::getId).toList()))) {
                // 调整期退费已经记在发生月，不能再重复计入原业务月快照
                if (refund.getIsAdjustment() != null && refund.getIsAdjustment() == 1) {
                    continue;
                }
                refunds.merge(refund.getOrderId(), nz(refund.getAmount()), BigDecimal::add);
            }
        }
        BigDecimal gross = BigDecimal.ZERO;
        BigDecimal refunded = BigDecimal.ZERO;
        int orderCount = 0;
        for (EduOrder order : orders) {
            if ("CANCELLED".equals(order.getStatus())) {
                continue;
            }
            BigDecimal orderRefunded = RevenueMath.refundedOf(order, refunds.get(order.getId()));
            gross = gross.add(nz(order.getPaid()));
            refunded = refunded.add(orderRefunded);
            if (!"REFUNDED".equals(order.getStatus())) {
                orderCount++;
            }
        }
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("month", month);
        snapshot.put("grossReceived", scale(gross));
        snapshot.put("refunded", scale(refunded));
        snapshot.put("netReceived", scale(gross.subtract(refunded)));
        snapshot.put("orderCount", orderCount);
        snapshot.put("generatedAt", LocalDateTime.now().toString());
        return snapshot;
    }

    private long countPendingRefund(Long orgId, String month) {
        YearMonth ym = YearMonth.parse(month);
        List<Long> orderIds = orderMapper.selectList(new LambdaQueryWrapper<EduOrder>()
                        .eq(EduOrder::getOrgId, orgId)
                        .ge(EduOrder::getCreatedAt, ym.atDay(1).atStartOfDay())
                        .le(EduOrder::getCreatedAt, ym.atEndOfMonth().atTime(23, 59, 59)))
                .stream().map(EduOrder::getId).toList();
        if (orderIds.isEmpty()) {
            return 0;
        }
        Long count = refundMapper.selectCount(new LambdaQueryWrapper<EduRefund>()
                .eq(EduRefund::getOrgId, orgId)
                .eq(EduRefund::getStatus, "PENDING")
                .in(EduRefund::getOrderId, orderIds));
        return count == null ? 0 : count;
    }

    private long countPayrollPending(Long orgId, String month) {
        Long count = payrollMapper.selectCount(new LambdaQueryWrapper<EduTeacherPayroll>()
                .eq(EduTeacherPayroll::getOrgId, orgId)
                .eq(EduTeacherPayroll::getPayMonth, month)
                .in(EduTeacherPayroll::getStatus, List.of("DRAFT", "PENDING_REVIEW")));
        return count == null ? 0 : count;
    }

    private long countPendingPricingOrder(Long orgId, String month) {
        YearMonth ym = YearMonth.parse(month);
        Long count = orderMapper.selectCount(new LambdaQueryWrapper<EduOrder>()
                .eq(EduOrder::getOrgId, orgId)
                .eq(EduOrder::getStatus, "PENDING_PRICING")
                .ge(EduOrder::getCreatedAt, ym.atDay(1).atStartOfDay())
                .le(EduOrder::getCreatedAt, ym.atEndOfMonth().atTime(23, 59, 59)));
        return count == null ? 0 : count;
    }

    private long countPendingSignContract(Long orgId, String month) {
        YearMonth ym = YearMonth.parse(month);
        List<Long> orderIds = orderMapper.selectList(new LambdaQueryWrapper<EduOrder>()
                        .eq(EduOrder::getOrgId, orgId)
                        .ge(EduOrder::getCreatedAt, ym.atDay(1).atStartOfDay())
                        .le(EduOrder::getCreatedAt, ym.atEndOfMonth().atTime(23, 59, 59)))
                .stream().map(EduOrder::getId).toList();
        if (orderIds.isEmpty()) {
            return 0;
        }
        Long count = contractMapper.selectCount(new LambdaQueryWrapper<EduContract>()
                .eq(EduContract::getOrgId, orgId)
                .eq(EduContract::getStatus, "PENDING_SIGN")
                .in(EduContract::getOrderId, orderIds));
        return count == null ? 0 : count;
    }

    private Map<String, Object> warning(String code, String level, long count, String message) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("code", code);
        item.put("level", level);
        item.put("count", count);
        item.put("message", message);
        return item;
    }

    private Map<String, Object> view(EduMonthClose row) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("month", row.getMonth());
        item.put("status", row.getStatus());
        item.put("grossReceived", row.getGrossReceived());
        item.put("refunded", row.getRefunded());
        item.put("netReceived", row.getNetReceived());
        item.put("orderCount", row.getOrderCount());
        item.put("lockedBy", row.getLockedBy());
        item.put("lockedAt", row.getLockedAt());
        item.put("unlockReason", row.getUnlockReason());
        item.put("unlockedBy", row.getUnlockedBy());
        item.put("unlockedAt", row.getUnlockedAt());
        item.put("relockCount", row.getRelockCount());
        item.put("snapshotJson", row.getSnapshotJson());
        return item;
    }

    private void writeLog(String month, String action, String reason, String snapshotJson) {
        EduMonthCloseLog logRow = new EduMonthCloseLog();
        logRow.setOrgId(UserContext.orgId());
        logRow.setMonth(month);
        logRow.setAction(action);
        logRow.setOperatorId(UserContext.userId());
        logRow.setReason(reason);
        logRow.setSnapshotJson(snapshotJson);
        logRow.setCreatedAt(LocalDateTime.now());
        logMapper.insert(logRow);
    }

    private void requireLockRight() {
        String role = UserContext.get().role();
        if (!List.of("BOSS", "PLATFORM_ADMIN").contains(role)) {
            throw new BizException(403, "仅校长或平台管理员可锁定 / 解锁月结");
        }
    }

    private void requireViewRight() {
        String role = UserContext.get().role();
        if (!List.of("BOSS", "PLATFORM_ADMIN").contains(role)
                && !permissionService.hasMenu(UserContext.orgId(), role, "/pc/month-close")) {
            throw new BizException(403, "当前角色未开通月结锁定菜单权限，请联系校长在「系统设置 · 角色与权限」中开启");
        }
    }

    private String requireMonth(String month) {
        if (month == null || !month.matches("\\d{4}-\\d{2}")) {
            throw new BizException(400, "月份格式应为 yyyy-MM");
        }
        try {
            YearMonth.parse(month);
        } catch (Exception e) {
            throw new BizException(400, "月份格式应为 yyyy-MM");
        }
        return month;
    }

    private static BigDecimal nz(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    private static BigDecimal scale(BigDecimal value) {
        return nz(value).setScale(2, RoundingMode.HALF_UP);
    }

    private static BigDecimal money(Object value) {
        if (value == null) {
            return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        }
        if (value instanceof BigDecimal decimal) {
            return decimal.setScale(2, RoundingMode.HALF_UP);
        }
        return new BigDecimal(String.valueOf(value)).setScale(2, RoundingMode.HALF_UP);
    }

    private String toJson(Map<String, Object> snapshot) {
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, Object> entry : snapshot.entrySet()) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append('"').append(entry.getKey()).append("\":");
            Object value = entry.getValue();
            if (value instanceof Number) {
                sb.append(value);
            } else {
                sb.append('"').append(String.valueOf(value).replace("\"", "\\\"")).append('"');
            }
        }
        return sb.append('}').toString();
    }

    /** 报表判定月份是否锁定 */
    public boolean lockedFor(Long orgId, String month) {
        return isLocked(orgId, month);
    }

    /** 订单创建月与给定月份是否一致 */
    public static boolean sameMonth(EduOrder order, String month) {
        return Objects.equals(monthOf(order == null ? null : order.getCreatedAt()), month);
    }
}
