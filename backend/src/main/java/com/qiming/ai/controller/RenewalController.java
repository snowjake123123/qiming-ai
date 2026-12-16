package com.qiming.ai.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.ai.AiService;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.PageSlice;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.EduOrder;
import com.qiming.ai.entity.Renewal;
import com.qiming.ai.entity.Student;
import com.qiming.ai.job.DailyMaintenanceJob;
import com.qiming.ai.mapper.EduOrderMapper;
import com.qiming.ai.mapper.RenewalMapper;
import com.qiming.ai.mapper.StudentMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class RenewalController {

    private final RenewalMapper renewalMapper;
    private final StudentMapper studentMapper;
    private final EduOrderMapper orderMapper;
    private final AiService aiService;
    private final ScopeService scopeService;
    private final DailyMaintenanceJob maintenanceJob;

    /**
     * 手动触发一次「按课时/到期日生成续费任务」，方便校长随时刷新
     */
    @PostMapping("/renewals/refresh")
    public Result<Map<String, Object>> refresh() {
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin()) {
            throw new BizException(403, "仅校长或平台管理员可刷新续费任务");
        }
        return Result.ok(maintenanceJob.run());
    }

    @GetMapping("/renewals")
    public Result<List<Map<String, Object>>> list(@RequestParam(required = false) String status,
                                                  @RequestParam(required = false) Integer page,
                                                  @RequestParam(required = false) Integer size) {
        PageSlice.validate(page, size, 200);
        LambdaQueryWrapper<Renewal> query = new LambdaQueryWrapper<Renewal>()
                .eq(Renewal::getOrgId, UserContext.orgId());
        // 状态过滤支持 TODO / CONTACTED / DONE / IGNORED（IGNORED 为手动关闭，页面接入后单独展示）
        if (status != null && !status.isBlank() && !"ALL".equals(status)) {
            query.eq(Renewal::getStatus, status.trim().toUpperCase());
        }
        query.orderByAsc(Renewal::getDueDate);
        List<Long> visible = scopedStudentIds();
        if (visible != null) {
            // 顾问没有任何可见学员时直接返回空列表，避免拼出 in () 的空条件
            if (visible.isEmpty()) {
                return Result.ok(List.of());
            }
            query.in(Renewal::getStudentId, visible);
        }
        List<Renewal> renewals = renewalMapper.selectList(query);
        // 只按命中的续费任务回查学员，不再把全机构学员读出来
        List<Long> studentIds = renewals.stream().map(Renewal::getStudentId)
                .filter(Objects::nonNull).distinct().toList();
        Map<Long, Student> students = studentIds.isEmpty() ? Map.of()
                : studentMapper.selectList(new LambdaQueryWrapper<Student>()
                        .eq(Student::getOrgId, UserContext.orgId())
                        .in(Student::getId, studentIds)).stream()
                .collect(Collectors.toMap(Student::getId, Function.identity()));
        List<Map<String, Object>> views = renewals.stream()
                .map(r -> view(r, students.get(r.getStudentId()))).toList();
        return Result.ok(PageSlice.slice(views, page, size));
    }

    @PutMapping("/renewals/{id}")
    public Result<Map<String, Object>> update(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        Renewal renewal = renewalMapper.selectById(id);
        if (renewal == null || !Objects.equals(renewal.getOrgId(), UserContext.orgId())) {
            throw new BizException("续费任务不存在");
        }
        // 写入前校验目标学员在当前账号的续费可见范围内
        requireVisibleStudent(renewal.getStudentId());
        if (body.get("status") != null) {
            String status = Objects.toString(body.get("status")).toUpperCase();
            // 手动关闭：IGNORED / CLOSED 同义，必须填写原因，便于审计与后续复盘
            if (List.of("IGNORED", "CLOSED").contains(status)) {
                String reason = body.get("reason") == null ? Objects.toString(body.get("suggestion"), "")
                        : Objects.toString(body.get("reason"), "");
                reason = reason == null ? "" : reason.trim();
                if (reason.isEmpty()) {
                    throw new BizException("请填写关闭续费任务的原因");
                }
                renewal.setStatus("IGNORED");
                renewal.setSuggestion("手动关闭：" + reason);
            } else {
                if (!List.of("TODO", "CONTACTED", "DONE").contains(status)) {
                    throw new BizException("状态不合法");
                }
                // 重新打开：清掉关闭原因，任务回到正常跟进队列
                if ("TODO".equals(status) && "IGNORED".equals(renewal.getStatus())) {
                    renewal.setSuggestion("手动重新打开，继续跟进");
                }
                renewal.setStatus(status);
            }
        }
        if (body.get("suggestion") != null) {
            renewal.setSuggestion(Objects.toString(body.get("suggestion")));
        }
        if (body.get("dueDate") != null) {
            renewal.setDueDate(LocalDate.parse(Objects.toString(body.get("dueDate"))));
        }
        Integer renewLessons = null;
        if (body.get("renewLessons") != null) {
            try {
                renewLessons = Integer.parseInt(String.valueOf(body.get("renewLessons")));
            } catch (NumberFormatException e) {
                throw new BizException("续报课时格式不正确");
            }
        }
        if ("DONE".equals(renewal.getStatus()) && renewal.getOrderId() == null) {
            throw new BizException("请在「续费开单」里填写课时与收款金额，收清后会自动完成续费");
        }
        if (renewLessons != null && renewal.getOrderId() == null) {
            throw new BizException("课时不能直接累加，请通过续费开单收款后自动发放");
        }
        renewalMapper.updateById(renewal);
        return Result.ok(view(renewal, studentMapper.selectById(renewal.getStudentId())));
    }

    public record IgnoreRequest(String reason) {
    }

    /**
     * 手动关闭续费任务：必须填写原因，状态置 IGNORED（不计入待跟进，每日任务也不会再把任务刷回来），
     * 原因同时写进任务备注与操作审计日志；列表按 status=IGNORED 即可看到被关闭的任务。
     */
    @PostMapping("/renewals/{id}/ignore")
    public Result<Map<String, Object>> ignore(@PathVariable Long id,
                                              @RequestBody(required = false) IgnoreRequest request,
                                              jakarta.servlet.http.HttpServletRequest http) {
        if (scopeService.isParent()) {
            throw new BizException(403, "家长账号不可操作续费任务");
        }
        Renewal renewal = renewalMapper.selectById(id);
        if (renewal == null || !Objects.equals(renewal.getOrgId(), UserContext.orgId())) {
            throw new BizException("续费任务不存在");
        }
        requireVisibleStudent(renewal.getStudentId());
        String reason = request == null || request.reason() == null ? "" : request.reason().trim();
        if (reason.isEmpty()) {
            throw new BizException("请填写关闭续费任务的原因");
        }
        if ("IGNORED".equals(renewal.getStatus())) {
            // 重复提交保持幂等，不再覆盖第一次填写的原因
            return Result.ok(view(renewal, studentMapper.selectById(renewal.getStudentId())));
        }
        if ("DONE".equals(renewal.getStatus())) {
            throw new BizException("已完成的续费任务无需关闭");
        }
        renewal.setStatus("IGNORED");
        renewal.setSuggestion("手动关闭：" + reason);
        renewalMapper.updateById(renewal);
        // 操作审计里带上原因：谁关的、为什么关都能追溯
        http.setAttribute(com.qiming.ai.config.OperationLogInterceptor.AUDIT_DETAIL_ATTR,
                "关闭续费任务 #" + renewal.getId() + "，原因：" + reason);
        return Result.ok(view(renewal, studentMapper.selectById(renewal.getStudentId())));
    }

    @PostMapping("/ai/renewal-plan")
    public Result<Map<String, Object>> plan(@RequestBody Map<String, Object> body) {
        Long renewalId = body.get("renewalId") == null ? null : Long.valueOf(body.get("renewalId").toString());
        if (renewalId == null) {
            throw new BizException("缺少续费任务");
        }
        Renewal renewal = renewalMapper.selectById(renewalId);
        if (renewal == null || !Objects.equals(renewal.getOrgId(), UserContext.orgId())) {
            throw new BizException("续费任务不存在");
        }
        // AI 续费方案会带出学员姓名、课时与风险原因，同样按续费可见范围校验
        requireVisibleStudent(renewal.getStudentId());
        return Result.ok(aiService.renewalPlan(renewalId));
    }

    /**
     * 续费数据的统一可见学员范围：与学员列表、收费订单同一口径（ScopeService.businessVisibleStudentIds）。
     * 返回 null 表示不限（校长、平台管理员），空列表表示当前账号一个可见学员都没有。
     */
    private List<Long> scopedStudentIds() {
        return scopeService.businessVisibleStudentIds();
    }

    /**
     * 校验目标学员在续费可见范围内，越权时返回 403
     */
    private void requireVisibleStudent(Long studentId) {
        List<Long> visible = scopedStudentIds();
        if (visible != null && !visible.contains(studentId)) {
            throw new BizException(403, "该学员不在你负责的范围内");
        }
    }

    private BigDecimal nz(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    private Map<String, Object> view(Renewal r, Student student) {
        // 续费任务里的课时 / 到期天数可能是生成时的快照，续报收款后不会回写；
        // 展示时以学员当前课时与有效期实时计算，避免课时账户与风险预警两套数据。
        int liveRemaining = r.getRemainingLessons() == null ? 0 : r.getRemainingLessons();
        long liveDays = r.getDaysLeft() == null ? 0 : r.getDaysLeft();
        String liveRisk = r.getRiskLevel();
        if (student != null) {
            int total = student.getTotalLessons() == null ? 0 : student.getTotalLessons();
            int used = student.getUsedLessons() == null ? 0 : student.getUsedLessons();
            liveRemaining = Math.max(0, total - used);
            if (student.getEnrollEndDate() != null) {
                liveDays = ChronoUnit.DAYS.between(LocalDate.now(), student.getEnrollEndDate());
            }
            liveRisk = liveDays <= 7 || liveRemaining <= 2 ? "HIGH"
                    : (liveDays <= 30 || liveRemaining <= 5 ? "FOCUS" : "NORMAL");
        }
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", r.getId());
        view.put("studentId", r.getStudentId());
        view.put("studentName", student == null ? "学员" : student.getName());
        view.put("avatarColor", student == null ? "#17524A" : student.getAvatarColor());
        view.put("className", null);
        view.put("riskLevel", liveRisk);
        view.put("remainingLessons", liveRemaining);
        view.put("daysLeft", liveDays);
        // 快照型原因按实时课时 / 天数重写，避免续报后仍显示旧值
        String reason = r.getReason();
        if (reason != null && reason.startsWith("剩余课时") && reason.contains("报名到期")) {
            reason = "剩余课时 " + liveRemaining + " 节，报名到期 " + liveDays + " 天";
        }
        view.put("reason", reason);
        view.put("suggestion", r.getSuggestion());
        view.put("status", r.getStatus());
        // 到期日与剩余天数同口径：都取学员当前报名有效期，任务里的旧快照只在学员缺失时兜底
        LocalDate dueDate = student != null && student.getEnrollEndDate() != null
                ? student.getEnrollEndDate() : r.getDueDate();
        view.put("dueDate", dueDate);
        view.put("enrollEndDate", student == null ? null : student.getEnrollEndDate());
        view.put("doneLessons", r.getDoneLessons());
        view.put("orderId", r.getOrderId());
        EduOrder order = r.getOrderId() == null ? null : orderMapper.selectById(r.getOrderId());
        view.put("orderNo", order == null ? null : order.getOrderNo());
        view.put("orderStatus", order == null ? null : order.getStatus());
        view.put("orderUnpaid", order == null ? BigDecimal.ZERO
                : nz(order.getAmount()).subtract(nz(order.getDiscount())).subtract(nz(order.getPaid())).max(BigDecimal.ZERO));
        view.put("parentPhone", student == null ? null : student.getParentPhone());
        view.put("continueSignDays", student == null ? 0 : student.getContinueSignDays());
        return view;
    }
}
