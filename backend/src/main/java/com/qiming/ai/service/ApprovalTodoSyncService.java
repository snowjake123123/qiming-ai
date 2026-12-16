package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.qiming.ai.entity.EduRefund;
import com.qiming.ai.entity.EduStudentChange;
import com.qiming.ai.entity.LeaveRequest;
import com.qiming.ai.entity.Student;
import com.qiming.ai.entity.SysTodo;
import com.qiming.ai.mapper.EduRefundMapper;
import com.qiming.ai.mapper.EduStudentChangeMapper;
import com.qiming.ai.mapper.LeaveRequestMapper;
import com.qiming.ai.mapper.StudentMapper;
import com.qiming.ai.mapper.SysTodoMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 审批并入待办：把「待审批」的请假 / 退费 / 学员异动同步成待办，让审批中心不再单独一套列表。
 *
 * <p>为什么这样做：
 * 1）审批天然是待办的一个子集（凡需审批必有待办），同步后「审批 Tab 计数 = 待办中 APPROVAL 数」，
 *    不再出现审批中心 3 条、待办 badge 2 条两套口径；
 * 2）历史 PENDING 单据不迁移表结构，首次读取时按业务主键自动补成待办；
 * 3）业务单审批完成 / 撤销后，同步时把对应待办关闭，避免待办悬挂。</p>
 *
 * <p>只在校长 / 平台管理员读取待办或工作台汇总时触发，2 秒节流，幂等（按 type + refType + refId 判重）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ApprovalTodoSyncService {

    public static final String TYPE_LEAVE = "LEAVE_APPROVAL";
    public static final String TYPE_REFUND = "REFUND_APPROVAL";
    public static final String TYPE_CHANGE = "STUDENT_CHANGE_APPROVAL";

    private static final List<String> APPROVAL_TODO_TYPES = List.of(TYPE_LEAVE, TYPE_REFUND, TYPE_CHANGE);
    private static final long THROTTLE_MS = 2000L;

    private final TodoService todoService;
    private final SysTodoMapper todoMapper;
    private final LeaveRequestMapper leaveMapper;
    private final EduRefundMapper refundMapper;
    private final EduStudentChangeMapper changeMapper;
    private final StudentMapper studentMapper;

    private final Map<Long, Long> lastRunAt = new ConcurrentHashMap<>();

    public void syncIfDue(Long orgId) {
        if (orgId == null) {
            return;
        }
        long now = System.currentTimeMillis();
        Long last = lastRunAt.get(orgId);
        if (last != null && now - last < THROTTLE_MS) {
            return;
        }
        lastRunAt.put(orgId, now);
        try {
            sync(orgId);
        } catch (Exception e) {
            // 同步失败不能影响待办列表本身，下一轮读取会重试
            log.warn("approval todo sync failed: {}", e.getMessage());
        }
    }

    private void sync(Long orgId) {
        Set<String> alive = new HashSet<>();
        Map<Long, String> studentNames = new LinkedHashMap<>();
        LocalDateTime dueAt = LocalDateTime.now().plusDays(2);

        List<LeaveRequest> leaves = leaveMapper.selectList(new LambdaQueryWrapper<LeaveRequest>()
                .eq(LeaveRequest::getOrgId, orgId)
                .eq(LeaveRequest::getStatus, "PENDING")
                .orderByDesc(LeaveRequest::getId)
                .last("limit 200"));
        List<EduRefund> refunds = refundMapper.selectList(new LambdaQueryWrapper<EduRefund>()
                .eq(EduRefund::getOrgId, orgId)
                .eq(EduRefund::getStatus, "PENDING")
                .orderByDesc(EduRefund::getId)
                .last("limit 200"));
        List<EduStudentChange> changes = changeMapper.selectList(new LambdaQueryWrapper<EduStudentChange>()
                .eq(EduStudentChange::getOrgId, orgId)
                .eq(EduStudentChange::getStatus, "PENDING")
                .orderByDesc(EduStudentChange::getId)
                .last("limit 200"));
        if (leaves.isEmpty() && refunds.isEmpty() && changes.isEmpty()) {
            closeStale(orgId, alive);
            return;
        }

        List<Long> studentIds = new ArrayList<>();
        leaves.forEach(item -> studentIds.add(item.getStudentId()));
        refunds.forEach(item -> studentIds.add(item.getStudentId()));
        changes.forEach(item -> studentIds.add(item.getStudentId()));
        studentIds.removeIf(java.util.Objects::isNull);
        if (!studentIds.isEmpty()) {
            studentMapper.selectBatchIds(studentIds).forEach(student ->
                    studentNames.put(student.getId(), student.getName()));
        }

        for (LeaveRequest leave : leaves) {
            String name = studentNames.getOrDefault(leave.getStudentId(), "学员");
            alive.add(TYPE_LEAVE + "#" + leave.getId());
            todoService.createIfAbsent(orgId, null, TYPE_LEAVE,
                    "请假待审批：" + name + " " + (leave.getLeaveDate() == null ? "" : leave.getLeaveDate()),
                    trim("家长提交请假，原因：" + nz(leave.getReason(), "未填写"), 200),
                    "LEAVE", leave.getId(), null, dueAt);
        }
        for (EduRefund refund : refunds) {
            String name = nz(refund.getStudentName(), studentNames.getOrDefault(refund.getStudentId(), "学员"));
            alive.add(TYPE_REFUND + "#" + refund.getId());
            todoService.createIfAbsent(orgId, null, TYPE_REFUND,
                    "退费待审批：" + name + " ￥" + (refund.getAmount() == null ? "0" : refund.getAmount()),
                    trim("申请退回 " + (refund.getLessons() == null ? 0 : refund.getLessons()) + " 课时，原因："
                            + nz(refund.getReason(), "未填写"), 200),
                    "REFUND", refund.getId(), null, dueAt);
        }
        for (EduStudentChange change : changes) {
            String name = studentNames.getOrDefault(change.getStudentId(), "学员");
            alive.add(TYPE_CHANGE + "#" + change.getId());
            todoService.createIfAbsent(orgId, null, TYPE_CHANGE,
                    "学员异动待审批：" + name + " " + changeLabel(change.getType()),
                    trim("生效日期 " + (change.getEffectiveDate() == null ? "未填写" : change.getEffectiveDate())
                            + "，原因：" + nz(change.getReason(), "未填写"), 200),
                    "STUDENT_CHANGE", change.getId(), null, dueAt);
        }
        closeStale(orgId, alive);
    }

    /** 业务单已处理（通过 / 驳回 / 撤销）时关闭对应待办，避免运营继续催一条已经结束的事 */
    private void closeStale(Long orgId, Set<String> alive) {
        List<SysTodo> pending = todoMapper.selectList(new LambdaQueryWrapper<SysTodo>()
                .eq(SysTodo::getOrgId, orgId)
                .eq(SysTodo::getStatus, "PENDING")
                .in(SysTodo::getType, APPROVAL_TODO_TYPES));
        for (SysTodo todo : pending) {
            if (alive.contains(todo.getType() + "#" + todo.getRefId())) {
                continue;
            }
            // 只关闭由本同步生成的审批待办（refType 必须是业务单类型），手工待办不受影响
            if (!APPROVAL_TODO_TYPES.contains(todo.getType())) {
                continue;
            }
            todoMapper.update(null, new LambdaUpdateWrapper<SysTodo>()
                    .eq(SysTodo::getId, todo.getId())
                    .eq(SysTodo::getStatus, "PENDING")
                    .set(SysTodo::getStatus, "DONE")
                    .set(SysTodo::getDoneAt, LocalDateTime.now()));
        }
    }

    private static String changeLabel(String type) {
        return switch (type == null ? "" : type) {
            case "TRANSFER" -> "转班";
            case "QUIT" -> "退班";
            case "SUSPEND" -> "休学";
            case "RESUME" -> "复学";
            default -> "异动";
        };
    }

    private static String nz(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private static String trim(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }
}
