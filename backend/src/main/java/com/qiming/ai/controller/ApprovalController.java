package com.qiming.ai.controller;

import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.service.ApprovalCenterService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * 审批中心：请假、退费、学员异动统一列表与统一审批入口
 */
@RestController
@RequestMapping("/api/approvals")
@RequiredArgsConstructor
public class ApprovalController {

    private final ApprovalCenterService approvalCenterService;
    private final ScopeService scopeService;
    private final com.qiming.ai.service.WorkbenchSummaryService summaryService;

    /**
     * status 为空或 PENDING 只查待审批；DONE 查已处理记录（最近 200 条）
     * type 为空返回三类，可取 LEAVE / REFUND / CHANGE
     */
    @GetMapping
    public Result<List<Map<String, Object>>> list(@RequestParam(required = false) String status,
                                                  @RequestParam(required = false) String type) {
        return Result.ok(approvalCenterService.list(status, type));
    }

    @GetMapping("/stats")
    public Result<Map<String, Object>> stats() {
        return Result.ok(approvalCenterService.stats());
    }

    /**
     * 审批结果；lessonId 仅请假使用：审批前给未绑定课次的请假补选来源课次。
     * 退费通过时可一并登记退款方式 / 流水号 / 实退金额与课时，缺省按线下现金登记。
     */
    public record ReviewRequest(Boolean approve, String remark, Long lessonId,
                                String refundMethod, String refundNo,
                                BigDecimal amount, Integer refundLessons) {
    }

    /**
     * 统一审批：type 为 LEAVE / REFUND / CHANGE，内部转调各自原有的审批业务
     */
    @PostMapping("/{type}/{id}/review")
    public Result<Map<String, Object>> review(@PathVariable String type, @PathVariable Long id,
                                              @RequestBody ReviewRequest request) {
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin()) {
            throw new BizException(403, "仅校长或平台管理员可审批");
        }
        if (request.approve() == null) {
            throw new BizException("请选择审批结果");
        }
        String kind = type == null ? "" : type.trim().toUpperCase();
        // 审批中心默认为线下退款：没选方式时按现金登记，避免「通过必 400」
        String refundMethod = request.refundMethod();
        if ("REFUND".equals(kind) && Boolean.TRUE.equals(request.approve())
                && (refundMethod == null || refundMethod.isBlank())) {
            refundMethod = "CASH";
        }
        Map<String, Object> result = approvalCenterService.review(kind, id, request.approve(), request.remark(),
                request.lessonId(), refundMethod, request.refundNo(),
                request.amount(), request.refundLessons());
        // 审批完成即对应待办关闭：让待办 badge / 工作台卡立即反映（下一次读取会同步关闭待办）
        summaryService.invalidate(com.qiming.ai.common.UserContext.orgId());
        return Result.ok(result);
    }
}
