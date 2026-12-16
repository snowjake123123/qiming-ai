package com.qiming.ai.controller;

import com.qiming.ai.common.BizException;
import com.qiming.ai.common.RequireAction;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.service.GiftBackfillService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 历史 GIFT 补发四个入口：差异清单、预演、批量执行、单笔补发。
 *
 * <p>全部动作只开放给 BOSS / PLATFORM_ADMIN，并复用 {@code permission.edit} 动作写动作日志；
 * 执行与单笔必须填原因（4001），批次号与台账唯一键保证重复执行不翻倍。</p>
 */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class GiftBackfillController {

    private final GiftBackfillService giftBackfillService;
    private final ScopeService scopeService;

    /** 差异清单：台账有、课包缺的历史赠课单 */
    @RequireAction("permission.edit")
    @GetMapping("/admin/gift-backfill/diff")
    public Result<Map<String, Object>> diff(@RequestParam(required = false) Long orgId,
                                            @RequestParam(defaultValue = "200") int limit) {
        return Result.ok(giftBackfillService.diff(readOrg(orgId), limit));
    }

    /** 预演：只出报告，不写库 */
    @RequireAction("permission.edit")
    @PostMapping("/admin/gift-backfill/dry-run")
    public Result<Map<String, Object>> dryRun(@RequestParam(required = false) Long orgId,
                                              @RequestParam(defaultValue = "200") int limit) {
        return Result.ok(giftBackfillService.dryRun(readOrg(orgId), limit));
    }

    /** 批量执行：必须带原因，可选 batchNo（不传按时间生成）与 orderIds */
    @RequireAction("permission.edit")
    @PostMapping("/admin/gift-backfill/execute")
    public Result<Map<String, Object>> execute(@RequestParam(required = false) String reason,
                                               @RequestBody(required = false) Map<String, Object> body) {
        Long orgId = writeOrg();
        String reasonText = reasonOf(reason, body);
        String batchNo = body == null || body.get("batchNo") == null ? null : String.valueOf(body.get("batchNo"));
        List<Long> orderIds = null;
        if (body != null && body.get("orderIds") instanceof List<?> raw) {
            orderIds = raw.stream().filter(Objects::nonNull).map(item -> {
                if (item instanceof Number number) {
                    return number.longValue();
                }
                try {
                    return Long.valueOf(String.valueOf(item).trim());
                } catch (NumberFormatException e) {
                    return null;
                }
            }).filter(Objects::nonNull).toList();
        }
        return Result.ok(giftBackfillService.execute(orgId, UserContext.userId(), batchNo, reasonText, orderIds));
    }

    /** 单笔兜底：同一台账补过一次后返回 400「该台账已补发」 */
    @RequireAction("permission.edit")
    @PostMapping("/orders/{id}/gift-backfill")
    public Result<Map<String, Object>> single(@PathVariable Long id,
                                              @RequestParam(required = false) String reason,
                                              @RequestBody(required = false) Map<String, Object> body) {
        Long orgId = writeOrg();
        return Result.ok(giftBackfillService.single(orgId, UserContext.userId(), id, reasonOf(reason, body)));
    }

    /** 执行记录 */
    @RequireAction("permission.edit")
    @GetMapping("/admin/gift-backfill/runs")
    public Result<List<Map<String, Object>>> runs(@RequestParam(required = false) Long orgId,
                                                  @RequestParam(defaultValue = "20") int limit) {
        return Result.ok(giftBackfillService.runs(readOrg(orgId), limit));
    }

    /**
     * 读入口：平台管理员可指定机构，其他角色只能看本机构
     */
    private Long readOrg(Long requested) {
        giftBackfillService.requireAdmin();
        Long current = UserContext.orgId();
        if (requested == null || Objects.equals(requested, current)) {
            return current;
        }
        if (!scopeService.isPlatformAdmin()) {
            throw new BizException(403, "无权查看其他机构的赠课数据");
        }
        return requested;
    }

    /**
     * 写入口：只允许在本机构上下文执行，避免跨租户写入动作日志与课时流水
     */
    private Long writeOrg() {
        giftBackfillService.requireAdmin();
        return UserContext.orgId();
    }

    private String reasonOf(String reason, Map<String, Object> body) {
        if (reason != null && !reason.isBlank()) {
            return reason;
        }
        return body == null || body.get("reason") == null ? null : String.valueOf(body.get("reason"));
    }
}
