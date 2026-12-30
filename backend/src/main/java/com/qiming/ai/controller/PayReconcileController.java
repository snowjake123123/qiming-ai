package com.qiming.ai.controller;

import com.qiming.ai.common.BizException;
import com.qiming.ai.common.RequireAction;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.PayReconcileBatch;
import com.qiming.ai.mapper.PayReconcileBatchMapper;
import com.qiming.ai.service.PayReconcileService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ContentDisposition;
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

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 财务 → 支付对账（规格 1.8）：批次、差异、补单 / 冲正 / 忽略、关批与 CSV 导出。
 * 动作编码 pay.reconcile，默认 BOSS / FINANCE。
 */
@RestController
@RequestMapping("/api/pay/reconcile")
@RequireAction("pay.reconcile")
@RequiredArgsConstructor
public class PayReconcileController {

    private final PayReconcileService payReconcileService;
    private final PayReconcileBatchMapper batchMapper;
    private final ScopeService scopeService;

    public record RunRequest(String billDate, String billType, Long campusId) {
    }

    public record SupplementRequest(Long orderId, String remark) {
    }

    public record ReasonRequest(String reason) {
    }

    @GetMapping("/batches")
    public Result<List<Map<String, Object>>> batches(@RequestParam(required = false) Long campusId) {
        return Result.ok(payReconcileService.batches(UserContext.orgId(), campusId));
    }

    /**
     * 生成 / 重跑某个校区某个日期的对账批次（默认 T-1、总部校区）
     */
    @PostMapping("/run")
    public Result<Map<String, Object>> run(@RequestBody(required = false) RunRequest request) {
        RunRequest req = request == null ? new RunRequest(null, null, null) : request;
        LocalDate date;
        try {
            date = req.billDate() == null || req.billDate().isBlank()
                    ? LocalDate.now().minusDays(1) : LocalDate.parse(req.billDate().trim());
        } catch (Exception e) {
            throw new BizException(400, "账单日期格式应为 yyyy-MM-dd");
        }
        Long campusId = req.campusId() != null ? req.campusId()
                : com.qiming.ai.common.CampusContext.get();
        return Result.ok(payReconcileService.run(UserContext.orgId(), campusId, date, req.billType()));
    }

    @GetMapping("/diffs")
    public Result<List<Map<String, Object>>> diffs(@RequestParam(required = false) Long batchId,
                                                   @RequestParam(required = false) String status,
                                                   @RequestParam(required = false) Long campusId) {
        return Result.ok(payReconcileService.diffs(UserContext.orgId(), campusId, batchId, status));
    }

    /**
     * 补单：LONG 按账单创建支付单；ONE_SIDE 补推业务联动（幂等，不会重复发课时）
     */
    @PostMapping("/diffs/{id}/supplement")
    public Result<Map<String, Object>> supplement(@PathVariable Long id,
                                                  @RequestBody(required = false) SupplementRequest request) {
        SupplementRequest req = request == null ? new SupplementRequest(null, null) : request;
        return Result.ok(payReconcileService.supplement(id, req.orderId(), req.remark()));
    }

    /**
     * 冲正：仅 SHORT；必须填原因，仅 BOSS / FINANCE
     */
    @PostMapping("/diffs/{id}/reverse")
    public Result<Map<String, Object>> reverse(@PathVariable Long id,
                                               @RequestBody(required = false) ReasonRequest request) {
        requireFinance();
        return Result.ok(payReconcileService.reverse(id, request == null ? null : request.reason()));
    }

    /**
     * 忽略：仅 FEE 差异
     */
    @PostMapping("/diffs/{id}/ignore")
    public Result<Map<String, Object>> ignore(@PathVariable Long id,
                                              @RequestBody(required = false) ReasonRequest request) {
        return Result.ok(payReconcileService.ignore(id, request == null ? null : request.reason()));
    }

    /**
     * 人工核对确认：金额不符 / 退款差异核对后标记已处理（必须填原因）
     */
    @PostMapping("/diffs/{id}/resolve")
    public Result<Map<String, Object>> resolve(@PathVariable Long id,
                                               @RequestBody(required = false) ReasonRequest request) {
        requireFinance();
        return Result.ok(payReconcileService.resolve(id, request == null ? null : request.reason()));
    }

    /**
     * 对账补记退款成功：渠道账单已退款成功、本地退款单未成功时补记
     */
    @PostMapping("/diffs/{id}/confirm-refund")
    public Result<Map<String, Object>> confirmRefund(@PathVariable Long id,
                                                     @RequestBody(required = false) ReasonRequest request) {
        requireFinance();
        return Result.ok(payReconcileService.confirmRefund(id, request == null ? null : request.reason()));
    }

    /**
     * 重新对账：仅 PARSED / FAILED 批次
     */
    @PostMapping("/{batchId}/rerun")
    public Result<Map<String, Object>> rerun(@PathVariable Long batchId) {
        PayReconcileBatch batch = batchMapper.selectById(batchId);
        if (batch == null || !batch.getOrgId().equals(UserContext.orgId())) {
            throw new BizException(404, "对账批次不存在");
        }
        if (!List.of(PayReconcileService.STATUS_PARSED, PayReconcileService.STATUS_FAILED)
                .contains(batch.getStatus())) {
            throw new BizException(400, "只有已解析 / 失败的批次可以重新对账");
        }
        return Result.ok(payReconcileService.run(batch.getOrgId(), batch.getCampusId(),
                batch.getBillDate(), batch.getBillType()));
    }

    /**
     * 关批：差异清零才允许
     */
    @PostMapping("/{batchId}/close")
    public Result<Map<String, Object>> close(@PathVariable Long batchId) {
        return Result.ok(payReconcileService.close(batchId));
    }

    /**
     * 差异 CSV 导出
     */
    @GetMapping("/diffs/export")
    public ResponseEntity<byte[]> export(@RequestParam(required = false) Long batchId,
                                         @RequestParam(required = false) Long campusId) {
        String csv = payReconcileService.exportCsv(UserContext.orgId(), campusId, batchId);
        byte[] bytes = ("\uFEFF" + csv).getBytes(StandardCharsets.UTF_8);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename("pay-diffs.csv", StandardCharsets.UTF_8).build().toString())
                .contentType(MediaType.parseMediaType("text/csv;charset=UTF-8"))
                .body(bytes);
    }

    /**
     * 概览：未处理差异数（财务首页 / 待办卡片）
     */
    @GetMapping("/summary")
    public Result<Map<String, Object>> summary(@RequestParam(required = false) Long campusId) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("openDiffs", payReconcileService.openDiffCount(UserContext.orgId(), campusId));
        return Result.ok(view);
    }

    private void requireFinance() {
        if (!scopeService.isBoss() && !scopeService.isFinance() && !scopeService.isPlatformAdmin()) {
            throw new BizException(403, "仅校长或财务可冲正");
        }
    }
}
