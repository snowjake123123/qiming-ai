package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.EduGiftLedger;
import com.qiming.ai.entity.EduGiftRevoke;
import com.qiming.ai.entity.EduOrder;
import com.qiming.ai.entity.EduRefund;
import com.qiming.ai.entity.HourPackage;
import com.qiming.ai.entity.Lesson;
import com.qiming.ai.entity.Student;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.EduGiftLedgerMapper;
import com.qiming.ai.mapper.EduGiftRevokeMapper;
import com.qiming.ai.mapper.EduOrderMapper;
import com.qiming.ai.mapper.EduRefundMapper;
import com.qiming.ai.mapper.HourPackageMapper;
import com.qiming.ai.mapper.LessonMapper;
import com.qiming.ai.mapper.StudentMapper;
import com.qiming.ai.mapper.SysUserMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 赠课撤销审批：独立于退费链路，不动订单 paid / refunded，不产生现金流出。
 * <p>
 * 事务锁序固定：edu_order（FOR UPDATE）→ edu_gift_revoke（条件更新）→ edu_gift_ledger（条件更新）→ 合同，
 * 避免与退费审批互相等待；任一环节失败整体回滚，撤销单保持 PENDING。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class GiftRevokeService {

    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_APPROVED = "APPROVED";
    public static final String STATUS_REJECTED = "REJECTED";
    public static final String TODO_APPROVAL = "GIFT_REVOKE_APPROVAL";
    public static final String TODO_SCHEDULE_OVERDUE = "GIFT_REVOKE_SCHEDULE_OVERDUE";

    private final EduGiftRevokeMapper revokeMapper;
    private final EduGiftLedgerMapper ledgerMapper;
    private final EduOrderMapper orderMapper;
    private final EduRefundMapper refundMapper;
    private final HourPackageMapper packageMapper;
    private final StudentMapper studentMapper;
    private final LessonMapper lessonMapper;
    private final SysUserMapper userMapper;
    private final EnrollmentService enrollmentService;
    private final ContractService contractService;
    private final TodoService todoService;

    // ==================== 发起 ====================

    @Transactional
    public Map<String, Object> apply(Long orderId, Integer lessonsInput, String reason) {
        EduOrder order = orderId == null ? null : orderMapper.selectById(orderId);
        if (order == null || !Objects.equals(order.getOrgId(), UserContext.orgId())) {
            throw new BizException(404, "订单不存在");
        }
        if (!"GIFT".equals(order.getPricingMode()) || !"PAID".equals(order.getStatus())) {
            throw new BizException(400, "仅已完成的赠课单可撤销");
        }
        EduGiftLedger ledger = ledgerMapper.selectOne(new LambdaQueryWrapper<EduGiftLedger>()
                .eq(EduGiftLedger::getOrgId, order.getOrgId())
                .eq(EduGiftLedger::getOrderId, order.getId())
                .last("limit 1"));
        if (ledger == null || ledger.getCostAmount() == null
                || ledger.getCostAmount().compareTo(BigDecimal.ZERO) <= 0) {
            throw new BizException(400, "赠课台账缺失或成本为 0，请先修正台账后再撤销");
        }
        Long pendingRefund = refundMapper.selectCount(new LambdaQueryWrapper<EduRefund>()
                .eq(EduRefund::getOrgId, order.getOrgId())
                .eq(EduRefund::getOrderId, order.getId())
                .eq(EduRefund::getStatus, "PENDING"));
        Long pendingRevoke = revokeMapper.selectCount(new LambdaQueryWrapper<EduGiftRevoke>()
                .eq(EduGiftRevoke::getOrgId, order.getOrgId())
                .eq(EduGiftRevoke::getOrderId, order.getId())
                .eq(EduGiftRevoke::getStatus, STATUS_PENDING));
        if ((pendingRefund != null && pendingRefund > 0) || (pendingRevoke != null && pendingRevoke > 0)) {
            throw new BizException(409, "该订单已有待审批的退费/撤销");
        }
        HourPackage pkg = latestPackage(order);
        int total = pkg == null ? nzInt(order.getLessons()) : nzInt(pkg.getTotalHours());
        int used = pkg == null ? 0 : nzInt(pkg.getUsedHours());
        int remaining = Math.max(0, total - used);
        if (remaining <= 0) {
            throw new BizException(400, "该赠课课时已全部消课，无可撤销课时");
        }
        int lessons = lessonsInput == null ? remaining : lessonsInput;
        if (lessons <= 0) {
            throw new BizException(400, "撤销课时必须大于 0");
        }
        if (lessons > remaining) {
            throw new BizException(400, "撤销课时不能超过剩余 " + remaining + " 课时");
        }
        String reasonText = reason == null ? "" : reason.trim();
        if (reasonText.isEmpty()) {
            throw new BizException(400, "请填写撤销原因");
        }
        if (reasonText.length() > 200) {
            throw new BizException(400, "撤销原因不超过 200 字");
        }
        BigDecimal price = nzMoney(ledger.getStandardUnitPrice());
        BigDecimal cost = price.multiply(BigDecimal.valueOf(lessons)).setScale(2, RoundingMode.HALF_UP);
        LocalDateTime now = LocalDateTime.now();
        EduGiftRevoke revoke = new EduGiftRevoke();
        revoke.setOrgId(order.getOrgId());
        revoke.setCampusId(order.getCampusId());
        revoke.setOrderId(order.getId());
        revoke.setStudentId(order.getStudentId());
        revoke.setLedgerId(ledger.getId());
        revoke.setLessons(lessons);
        revoke.setStandardUnitPrice(price);
        revoke.setCostAmount(cost);
        revoke.setReason(reasonText);
        revoke.setStatus(STATUS_PENDING);
        // pending_flag=1 参与唯一键：同一订单最多一张待审批撤销单，历史单为 NULL 不受限
        revoke.setPendingFlag(1);
        revoke.setLessonsBefore(remaining);
        revoke.setLessonsAfter(remaining - lessons);
        revoke.setAppliedBy(UserContext.userId());
        revoke.setAppliedAt(now);
        revoke.setCreatedAt(now);
        revoke.setUpdatedAt(now);
        try {
            revokeMapper.insert(revoke);
        } catch (DuplicateKeyException e) {
            throw new BizException(409, "该订单已有待审批的撤销申请");
        }
        Long assignee = bossId(order);
        todoService.createIfAbsent(order.getOrgId(), order.getCampusId(), TODO_APPROVAL,
                "赠课撤销待审批：" + order.getOrderNo(),
                "订单 " + order.getOrderNo() + " 申请撤销 " + lessons + " 课时（成本 "
                        + cost.toPlainString() + " 元），原因：" + reasonText,
                "ORDER", order.getId(), assignee, now.plusDays(2));
        order.setPricingNote(appendNote(order.getPricingNote(), "赠课撤销申请中：" + lessons + " 课时"));
        orderMapper.updateById(order);
        return view(revoke);
    }

    // ==================== 审批 ====================

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> review(Long id, boolean approved, String remark) {
        EduGiftRevoke revoke = id == null ? null : revokeMapper.selectById(id);
        if (revoke == null || !Objects.equals(revoke.getOrgId(), UserContext.orgId())) {
            throw new BizException(404, "撤销申请不存在");
        }
        // 1) 订单行锁：与退费审批共用同一把锁，双方都不会同时改课时 / 状态
        EduOrder order = orderMapper.selectOne(new LambdaQueryWrapper<EduOrder>()
                .eq(EduOrder::getId, revoke.getOrderId())
                .eq(EduOrder::getOrgId, UserContext.orgId())
                .last("for update"));
        if (order == null) {
            throw new BizException(404, "撤销申请对应的订单不存在");
        }
        LocalDateTime now = LocalDateTime.now();
        // 2) 撤销单条件更新：并发重复审批只有一个能成功
        int updated = revokeMapper.update(null, new LambdaUpdateWrapper<EduGiftRevoke>()
                .eq(EduGiftRevoke::getId, revoke.getId())
                .eq(EduGiftRevoke::getOrgId, UserContext.orgId())
                .eq(EduGiftRevoke::getStatus, STATUS_PENDING)
                .set(EduGiftRevoke::getStatus, approved ? STATUS_APPROVED : STATUS_REJECTED)
                .set(EduGiftRevoke::getPendingFlag, null)
                .set(EduGiftRevoke::getReviewedBy, UserContext.userId())
                .set(EduGiftRevoke::getReviewedAt, now)
                .set(EduGiftRevoke::getReviewRemark, clip(remark, 200))
                .set(EduGiftRevoke::getUpdatedAt, now));
        if (updated == 0) {
            throw new BizException(400, "该撤销申请已处理");
        }
        if (!approved) {
            todoService.closePendingByRef(UserContext.orgId(), TODO_APPROVAL, "ORDER", order.getId(),
                    UserContext.userId());
            order.setPricingNote(appendNote(order.getPricingNote(),
                    "赠课撤销申请被驳回" + (remark == null || remark.isBlank() ? "" : "：" + remark)));
            orderMapper.updateById(order);
            return view(revokeMapper.selectById(revoke.getId()));
        }
        if (!"PAID".equals(order.getStatus())) {
            throw new BizException(400, "订单已不是已完成状态，不能撤销赠课");
        }
        int lessons = nzInt(revoke.getLessons());
        BigDecimal cost = nzMoney(revoke.getCostAmount());
        // 3) 回收课时：负向流水 + 课包总量扣减，归零 EXHAUSTED
        enrollmentService.revokeGiftHours(order, lessons, revoke.getReason());
        // 4) 台账条件更新：累加冲销，超过原发放量直接拒绝，保证 0 <= revoked <= original
        int ledgerUpdated = ledgerMapper.update(null, new LambdaUpdateWrapper<EduGiftLedger>()
                .eq(EduGiftLedger::getId, revoke.getLedgerId())
                .eq(EduGiftLedger::getOrgId, UserContext.orgId())
                .setSql("revoked_lessons = COALESCE(revoked_lessons, 0) + " + lessons)
                .setSql("revoked_cost = COALESCE(revoked_cost, 0) + " + cost.toPlainString())
                .set(EduGiftLedger::getRevokedAt, now)
                .set(EduGiftLedger::getRevokedBy, UserContext.userId())
                .set(EduGiftLedger::getRevokeReason, revoke.getReason())
                .set(EduGiftLedger::getLastRevokeId, revoke.getId())
                .apply("COALESCE(revoked_lessons, 0) + {0} <= lessons", lessons)
                .apply("COALESCE(revoked_cost, 0) + {0} <= cost_amount", cost));
        if (ledgerUpdated == 0) {
            throw new BizException(400, "冲销金额超过台账成本");
        }
        int remaining = Math.max(0, nzInt(order.getLessons()) - lessons);
        // 5) 订单：撤销后无剩余课时才取消，否则保持 PAID 并递减课时；paid / refunded 一律不动
        order.setLessons(remaining);
        if (remaining == 0) {
            order.setStatus("CANCELLED");
        }
        order.setPricingNote(appendNote(order.getPricingNote(), "赠课撤销：" + lessons + " 课时，成本 "
                + cost.toPlainString() + " 元（审批人 " + UserContext.userId() + "，时间 " + now
                + "，原因 " + revoke.getReason() + "）"));
        orderMapper.updateById(order);
        // 6) 合同联动：整单 VOID（原因区分退费）/ 部分补充协议；草稿态生成待办
        Map<String, Object> contract = contractService.giftRevokeContract(order, remaining == 0,
                lessons, remaining);
        EduGiftRevoke patch = new EduGiftRevoke();
        patch.setId(revoke.getId());
        patch.setContractAction(String.valueOf(contract.getOrDefault("action", "NONE")));
        Object contractId = contract.get("contractId");
        patch.setContractId(contractId instanceof Number number ? number.longValue() : null);
        // 记录实际撤销前后的剩余课时，便于对账
        patch.setLessonsBefore(remaining + lessons);
        patch.setLessonsAfter(remaining);
        patch.setUpdatedAt(now);
        revokeMapper.updateById(patch);
        // 7) 关待办 + 排课超余额提示
        todoService.closePendingByRef(UserContext.orgId(), TODO_APPROVAL, "ORDER", order.getId(),
                UserContext.userId());
        createOverdueTodo(order, remaining);
        return view(revokeMapper.selectById(revoke.getId()));
    }

    // ==================== 查询 ====================

    public List<Map<String, Object>> list(String status, String from, String to, Long campusId) {
        LambdaQueryWrapper<EduGiftRevoke> query = new LambdaQueryWrapper<EduGiftRevoke>()
                .eq(EduGiftRevoke::getOrgId, UserContext.orgId());
        if (status != null && !status.isBlank() && !"ALL".equalsIgnoreCase(status)) {
            query.eq(EduGiftRevoke::getStatus, status.trim().toUpperCase());
        }
        if (campusId != null) {
            query.eq(EduGiftRevoke::getCampusId, campusId);
        }
        if (from != null && !from.isBlank()) {
            query.ge(EduGiftRevoke::getAppliedAt, LocalDate.parse(from).atStartOfDay());
        }
        if (to != null && !to.isBlank()) {
            query.le(EduGiftRevoke::getAppliedAt, LocalDate.parse(to).atTime(23, 59, 59));
        }
        query.orderByDesc(EduGiftRevoke::getId).last("limit 200");
        List<Map<String, Object>> items = new ArrayList<>();
        for (EduGiftRevoke row : revokeMapper.selectList(query)) {
            items.add(view(row));
        }
        return items;
    }

    public List<Map<String, Object>> byOrder(Long orderId) {
        EduOrder order = orderId == null ? null : orderMapper.selectById(orderId);
        if (order == null || !Objects.equals(order.getOrgId(), UserContext.orgId())) {
            throw new BizException(404, "订单不存在");
        }
        List<Map<String, Object>> items = new ArrayList<>();
        for (EduGiftRevoke row : revokeMapper.selectList(new LambdaQueryWrapper<EduGiftRevoke>()
                .eq(EduGiftRevoke::getOrgId, order.getOrgId())
                .eq(EduGiftRevoke::getOrderId, orderId)
                .orderByDesc(EduGiftRevoke::getId))) {
            items.add(view(row));
        }
        return items;
    }

    // ==================== 内部 ====================

    private void createOverdueTodo(EduOrder order, int remaining) {
        if (order.getStudentId() == null) {
            return;
        }
        Student student = studentMapper.selectById(order.getStudentId());
        List<Lesson> future = lessonMapper.selectList(new LambdaQueryWrapper<Lesson>()
                .eq(Lesson::getOrgId, order.getOrgId())
                .ge(Lesson::getLessonDate, LocalDate.now())
                .in(Lesson::getStatus, List.of("PLANNED", "ONGOING"))
                .and(w -> {
                    w.eq(Lesson::getStudentId, order.getStudentId());
                    if (student != null && student.getClassId() != null) {
                        w.or().eq(Lesson::getClassId, student.getClassId());
                    }
                })
                .orderByAsc(Lesson::getLessonDate)
                .orderByAsc(Lesson::getStartTime)
                .last("limit 5"));
        long total = 0;
        if (student != null) {
            Long count = lessonMapper.selectCount(new LambdaQueryWrapper<Lesson>()
                    .eq(Lesson::getOrgId, order.getOrgId())
                    .ge(Lesson::getLessonDate, LocalDate.now())
                    .in(Lesson::getStatus, List.of("PLANNED", "ONGOING"))
                    .and(w -> {
                        w.eq(Lesson::getStudentId, order.getStudentId());
                        if (student.getClassId() != null) {
                            w.or().eq(Lesson::getClassId, student.getClassId());
                        }
                    }));
            total = count == null ? 0 : count;
        }
        if (total <= remaining) {
            return;
        }
        StringBuilder content = new StringBuilder("撤销后剩余 " + remaining + " 课时，未来待上 " + total
                + " 节。请与家长确认调整排课（系统不会自动取消课次）。最近课次：");
        for (Lesson lesson : future) {
            content.append("\\n").append(lesson.getLessonDate()).append(" ").append(lesson.getStartTime())
                    .append("-").append(lesson.getEndTime()).append(" ")
                    .append(lesson.getCourseName() == null ? "" : lesson.getCourseName());
        }
        Long assignee = order.getSalesId() == null ? bossId(order) : order.getSalesId();
        todoService.createIfAbsent(order.getOrgId(), order.getCampusId(), TODO_SCHEDULE_OVERDUE,
                "赠课撤销后课次超余额：" + (student == null ? "学员" : student.getName())
                        + " 剩余 " + remaining + " 课时 / 待上 " + total + " 节",
                content.toString(), "ORDER", order.getId(), assignee, LocalDateTime.now().plusDays(3));
    }

    private HourPackage latestPackage(EduOrder order) {
        return packageMapper.selectOne(new LambdaQueryWrapper<HourPackage>()
                .eq(HourPackage::getOrgId, order.getOrgId())
                .eq(HourPackage::getOrderId, order.getId())
                .orderByDesc(HourPackage::getId).last("limit 1"));
    }

    private Long bossId(EduOrder order) {
        SysUser boss = userMapper.selectOne(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getOrgId, order.getOrgId())
                .eq(SysUser::getRole, "BOSS")
                .last("limit 1"));
        return boss == null ? UserContext.userId() : boss.getId();
    }

    private Map<String, Object> view(EduGiftRevoke row) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", row.getId());
        item.put("orderId", row.getOrderId());
        item.put("studentId", row.getStudentId());
        item.put("studentName", row.getStudentId() == null ? null : studentName(row.getStudentId()));
        item.put("lessons", row.getLessons());
        item.put("standardUnitPrice", row.getStandardUnitPrice());
        item.put("costAmount", row.getCostAmount());
        item.put("reason", row.getReason());
        item.put("status", row.getStatus());
        item.put("contractAction", row.getContractAction());
        item.put("contractId", row.getContractId());
        item.put("lessonsBefore", row.getLessonsBefore());
        item.put("lessonsAfter", row.getLessonsAfter());
        item.put("appliedBy", row.getAppliedBy());
        item.put("appliedByName", userName(row.getAppliedBy()));
        item.put("appliedAt", row.getAppliedAt());
        item.put("reviewedBy", row.getReviewedBy());
        item.put("reviewedByName", userName(row.getReviewedBy()));
        item.put("reviewedAt", row.getReviewedAt());
        item.put("reviewRemark", row.getReviewRemark());
        return item;
    }

    private String studentName(Long studentId) {
        Student student = studentMapper.selectById(studentId);
        return student == null ? "" : student.getName();
    }

    private String userName(Long userId) {
        if (userId == null || userId <= 0) {
            return "系统";
        }
        SysUser user = userMapper.selectById(userId);
        return user == null || user.getName() == null ? "未知用户" : user.getName();
    }

    private static int nzInt(Integer value) {
        return value == null ? 0 : value;
    }

    private static BigDecimal nzMoney(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    private static String clip(String text, int max) {
        if (text == null) {
            return null;
        }
        return text.length() <= max ? text : text.substring(0, max);
    }

    private static String appendNote(String origin, String line) {
        return origin == null || origin.isBlank() ? line : origin + " | " + line;
    }
}
