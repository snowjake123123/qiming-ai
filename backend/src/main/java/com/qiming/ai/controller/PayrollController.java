package com.qiming.ai.controller;

import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.RequireAction;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.service.ActionPermissionService;
import com.qiming.ai.service.PayrollService;
import com.qiming.ai.service.PermissionService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * P1-11 教师课酬与工资结算：规则配置、月度生成、复核与导出
 */
@RestController
@RequestMapping("/api/payroll")
@RequiredArgsConstructor
public class PayrollController {

    private final PayrollService payrollService;
    private final ScopeService scopeService;
    private final ActionPermissionService actionPermissionService;
    private final PermissionService permissionService;

    /**
     * 月度课酬列表与合计
     */
    @GetMapping
    public Result<Map<String, Object>> list(@RequestParam(required = false) String month) {
        requireManager();
        return Result.ok(payrollService.view(UserContext.orgId(), month));
    }

    /**
     * 课酬规则：机构默认 + 老师覆盖（teacherId 为空时只返回机构默认）
     */
    @GetMapping("/rules")
    public Result<Map<String, Object>> rules(@RequestParam(required = false) Long teacherId) {
        requireManager();
        return Result.ok(payrollService.rules(UserContext.orgId(), teacherId));
    }

    @RequireAction("payroll.rule")
    @PutMapping("/rules")
    public Result<Map<String, Object>> saveRules(@RequestParam(required = false) Long teacherId,
                                                 @RequestBody Map<String, Object> body) {
        requireManager();
        return Result.ok(payrollService.saveRules(UserContext.orgId(), teacherId, body));
    }

    /**
     * 按月生成课酬表：重复生成覆盖待复核，已确认的跳过
     */
    @RequireAction("payroll.generate")
    @PostMapping("/generate")
    public Result<Map<String, Object>> generate(@RequestParam(required = false) String month) {
        requireManager();
        return Result.ok(payrollService.generate(UserContext.orgId(), UserContext.userId(), month));
    }

    /**
     * 单条课酬详情：支持深链、刷新与分享
     */
    @GetMapping("/{id}")
    public Result<Map<String, Object>> detail(@PathVariable Long id) {
        requireManager();
        return Result.ok(payrollService.detail(UserContext.orgId(), id));
    }

    /**
     * 撤回已确认课酬为待复核：独立接口，避免 PUT 同时承担确认与撤回两种状态迁移
     */
    @RequireAction("payroll.void")
    @PostMapping("/{id}/reset")
    public Result<Map<String, Object>> reset(@PathVariable Long id) {
        requireManager();
        return Result.ok(payrollService.reset(UserContext.orgId(), UserContext.userId(), id));
    }

    /**
     * 删除待复核的课酬记录（误生成 / 测试数据清理）
     */
    @RequireAction("payroll.void")
    @DeleteMapping("/{id}")
    public Result<Map<String, Object>> delete(@PathVariable Long id) {
        requireManager();
        return Result.ok(payrollService.delete(UserContext.orgId(), id));
    }

    /**
     * 复核：改金额 / 备注 / 确认状态
     */
    @RequireAction("payroll.confirm")
    @PutMapping("/{id}")
    public Result<Map<String, Object>> update(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        requireManager();
        return Result.ok(payrollService.update(UserContext.orgId(), UserContext.userId(), id, body));
    }

    /**
     * 教师本人工资条：只返回本人 CONFIRMED / PAID，家长调用直接拒绝
     */
    @GetMapping("/me")
    public Result<Map<String, Object>> me(@RequestParam(required = false) String month) {
        String role = UserContext.get().role();
        if ("PARENT".equals(role)) {
            throw new BizException(403, "家长不可查看工资条");
        }
        return Result.ok(payrollService.myPayslips(UserContext.orgId(), UserContext.userId(), month));
    }

    /**
     * 确认发放：CONFIRMED → PAID
     */
    @RequireAction("payroll.pay")
    @PostMapping("/{id}/pay")
    public Result<Map<String, Object>> pay(@PathVariable Long id,
                                           @RequestParam(required = false) String reason) {
        requireManager();
        actionPermissionService.requireBodyReason("payroll.pay", reason);
        return Result.ok(payrollService.pay(UserContext.orgId(), UserContext.userId(), id));
    }

    /**
     * 已发放课酬冲正 + 补发：生成负数冲正单和一张待确认补发单
     */
    @RequireAction("payroll.reverse")
    @PostMapping("/{id}/reverse")
    public Result<Map<String, Object>> reverse(@PathVariable Long id,
                                               @RequestBody(required = false) Map<String, Object> body,
                                               @RequestParam(required = false) String reason) {
        requireManager();
        String bodyReason = body == null || body.get("reason") == null ? null : String.valueOf(body.get("reason"));
        String finalReason = bodyReason != null && !bodyReason.isBlank() ? bodyReason : reason;
        actionPermissionService.requireBodyReason("payroll.reverse", finalReason);
        return Result.ok(payrollService.reverse(UserContext.orgId(), UserContext.userId(), id, finalReason));
    }

    /**
     * 跨月补发：在发现月生成补发单，sourceMonth 引用原结算月份
     */
    @RequireAction("payroll.supplement")
    @PostMapping("/supplement")
    public Result<Map<String, Object>> supplement(@RequestBody Map<String, Object> body) {
        requireManager();
        Long teacherId = body.get("teacherId") == null ? null : Long.valueOf(String.valueOf(body.get("teacherId")));
        java.math.BigDecimal amount = body.get("amount") == null ? null
                : new java.math.BigDecimal(String.valueOf(body.get("amount")));
        String lessonType = body.get("lessonType") == null ? null : String.valueOf(body.get("lessonType"));
        String remark = body.get("remark") == null ? null : String.valueOf(body.get("remark"));
        return Result.ok(payrollService.supplement(UserContext.orgId(), UserContext.userId(), teacherId,
                body.get("month") == null ? null : String.valueOf(body.get("month")),
                body.get("sourceMonth") == null ? null : String.valueOf(body.get("sourceMonth")),
                lessonType, amount, remark));
    }

    /**
     * 导出当月课酬 CSV：UTF-8 BOM + 中文表头 + 合计行，Excel 可直接打开
     */
    @GetMapping("/export")
    public ResponseEntity<byte[]> export(@RequestParam(required = false) String month) {
        requireManager();
        // 角色权限矩阵里 export=false 时禁止导出，返回 403 中文提示
        permissionService.requireExport(UserContext.orgId(), UserContext.get().role(), "教师课酬");
        byte[] content = payrollService.exportCsv(UserContext.orgId(), month);
        String fileName = "teacher-payroll-" + payrollService.monthKey(month) + ".csv";
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("text/csv;charset=UTF-8"))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + fileName + "\"")
                .body(content);
    }

    private void requireManager() {
        if (actionPermissionService.passThroughLegacy()) {
            return;
        }
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin()) {
            throw actionPermissionService.legacyDenied("查看教师课酬");
        }
    }
}
