package com.qiming.ai.controller;

import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.RequireAction;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.EduOrder;
import com.qiming.ai.mapper.EduOrderMapper;
import com.qiming.ai.service.ActionPermissionService;
import com.qiming.ai.service.GiftRevokeService;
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
 * 赠课撤销：发起、审批、列表与订单维度记录。
 * 发起允许顾问（本人名下学员），审批与合同变更白名单一致（BOSS / PLATFORM_ADMIN / FINANCE）。
 */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class GiftRevokeController {

    private final GiftRevokeService giftRevokeService;
    private final EduOrderMapper orderMapper;
    private final ScopeService scopeService;
    private final ActionPermissionService actionPermissionService;

    public record ApplyRequest(Integer lessons, String reason) {
    }

    public record ReviewRequest(Boolean approved, String remark) {
    }

    @RequireAction("gift.revoke")
    @PostMapping("/orders/{orderId}/gift-revoke-apply")
    public Result<Map<String, Object>> apply(@PathVariable Long orderId,
                                             @RequestBody(required = false) ApplyRequest request) {
        requireApplyRight(orderId);
        ApplyRequest req = request == null ? new ApplyRequest(null, null) : request;
        actionPermissionService.requireBodyReason("gift.revoke", req.reason());
        return Result.ok(giftRevokeService.apply(orderId, req.lessons(), req.reason()));
    }

    @RequireAction("gift.revokeApprove")
    @PostMapping("/gift-revokes/{id}/review")
    public Result<Map<String, Object>> review(@PathVariable Long id,
                                              @RequestBody(required = false) ReviewRequest request) {
        requireReviewRight();
        if (request == null || request.approved() == null) {
            throw new BizException("请选择通过或驳回");
        }
        return Result.ok(giftRevokeService.review(id, request.approved(), request.remark()));
    }

    @GetMapping("/gift-revokes")
    public Result<List<Map<String, Object>>> list(@RequestParam(required = false) String status,
                                                  @RequestParam(required = false) String from,
                                                  @RequestParam(required = false) String to,
                                                  @RequestParam(required = false) Long campusId) {
        requireViewRight();
        return Result.ok(giftRevokeService.list(status, from, to, campusId));
    }

    @GetMapping("/orders/{orderId}/gift-revokes")
    public Result<List<Map<String, Object>>> byOrder(@PathVariable Long orderId) {
        requireViewRight();
        return Result.ok(giftRevokeService.byOrder(orderId));
    }

    private void requireApplyRight(Long orderId) {
        String role = UserContext.get().role();
        if (!List.of("BOSS", "PLATFORM_ADMIN", "FINANCE", "SALES").contains(role)) {
            throw new BizException(403, "老师 / 家长不能发起赠课撤销");
        }
        if ("SALES".equals(role)) {
            EduOrder order = orderMapper.selectById(orderId);
            if (order == null || !Objects.equals(order.getOrgId(), UserContext.orgId())) {
                throw new BizException(404, "订单不存在");
            }
            List<Long> visible = scopeService.businessVisibleStudentIds();
            if (visible != null && (order.getStudentId() == null || !visible.contains(order.getStudentId()))) {
                throw new BizException(403, "只能对本人名下学员发起赠课撤销");
            }
        }
    }

    private void requireReviewRight() {
        String role = UserContext.get().role();
        if (!List.of("BOSS", "PLATFORM_ADMIN", "FINANCE").contains(role)) {
            throw new BizException(403, "仅校长、平台管理员或财务可审批赠课撤销");
        }
    }

    private void requireViewRight() {
        String role = UserContext.get().role();
        if (!List.of("BOSS", "PLATFORM_ADMIN", "FINANCE", "SALES").contains(role)) {
            throw new BizException(403, "无权查看赠课撤销记录");
        }
    }
}
