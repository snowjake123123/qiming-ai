package com.qiming.ai.controller;

import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.config.OperationLogInterceptor;
import com.qiming.ai.service.ShopSeatService;
import com.qiming.ai.service.ShopService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * P0-6 网报 / 在线商城（校方侧）：分享链接与上架配置。
 * <p>
 * 家长侧公开接口在 /api/public/shop/**，这里只负责校长 / 平台管理员维护
 * 「展示哪些课程与班级、展示文案、商城编号」，写 org_setting 的 shop_code 与 shop_courses。
 */
@RestController
@RequestMapping("/api/shop")
@RequiredArgsConstructor
public class ShopController {

    private final ShopService shopService;
    private final ShopSeatService shopSeatService;
    private final ScopeService scopeService;

    /**
     * 商城配置视图：商城编号 / 分享链接 / 展示文案 + 可选课程与班级（配置页勾选用）
     */
    @GetMapping("/config")
    public Result<Map<String, Object>> config() {
        requireManager();
        return Result.ok(shopService.adminView(UserContext.orgId()));
    }

    /**
     * 保存商城配置：课程 / 班级白名单、价格与展示文案，课程与班级必须属于本机构
     */
    @PutMapping("/config")
    public Result<Map<String, Object>> saveConfig(@RequestBody Map<String, Object> body, HttpServletRequest http) {
        requireManager();
        Map<String, Object> view = shopService.saveAdmin(UserContext.orgId(), body);
        http.setAttribute(OperationLogInterceptor.AUDIT_DETAIL_ATTR,
                "配置网报商城：商城编号「" + view.get("shopCode") + "」，上架课程 "
                        + (view.get("courses") instanceof java.util.List<?> list ? list.size() : 0) + " 门");
        return Result.ok(view);
    }

    private void requireManager() {
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin()) {
            throw new BizException(403, "仅校长或平台管理员可配置网报商城");
        }
    }

    // ==================== 选座配置（7 项） ====================

    /**
     * 选座与合同联动配置：选座开关、锁座时长、单笔座位数、自动生成合同、必须签署、
     * 允许超容、整单退费释放座位
     */
    @GetMapping("/seat-config")
    public Result<Map<String, Object>> seatConfig() {
        requireManager();
        return Result.ok(shopSeatService.configView(UserContext.orgId()));
    }

    @PutMapping("/seat-config")
    public Result<Map<String, Object>> saveSeatConfig(@RequestBody Map<String, Object> body, HttpServletRequest http) {
        requireManager();
        Map<String, Object> view = shopSeatService.saveConfig(UserContext.orgId(), body);
        http.setAttribute(OperationLogInterceptor.AUDIT_DETAIL_ATTR,
                "配置商城选座：选座 " + view.get("seatEnabled") + "，锁座 " + view.get("lockMinutes")
                        + " 分钟，自动合同 " + view.get("autoContract"));
        return Result.ok(view);
    }

    // ==================== 班期与座位管理 ====================

    @GetMapping("/sessions")
    public Result<List<Map<String, Object>>> sessions(@RequestParam(required = false) Long classId) {
        requireBusiness();
        return Result.ok(shopSeatService.sessions(UserContext.orgId(), classId));
    }

    @PostMapping("/sessions")
    public Result<Map<String, Object>> createSession(@RequestBody Map<String, Object> body, HttpServletRequest http) {
        requireManager();
        Map<String, Object> view = shopSeatService.createSession(UserContext.orgId(), body);
        http.setAttribute(OperationLogInterceptor.AUDIT_DETAIL_ATTR,
                "新建商城班期：" + view.get("name") + "，座位 " + view.get("capacity"));
        return Result.ok(view);
    }

    @PutMapping("/sessions/{id}")
    public Result<Map<String, Object>> updateSession(@PathVariable Long id, @RequestBody Map<String, Object> body,
                                                     HttpServletRequest http) {
        requireManager();
        Map<String, Object> view = shopSeatService.updateSession(UserContext.orgId(), id, body);
        http.setAttribute(OperationLogInterceptor.AUDIT_DETAIL_ATTR, "调整商城班期：" + view.get("name"));
        return Result.ok(view);
    }

    public record SeatStatusRequest(List<String> seatNos, Boolean disabled) {
    }

    /**
     * 座位停用 / 恢复：已售或锁定座位不会被停用，避免把已购家长挤掉
     */
    @PutMapping("/sessions/{id}/seats/status")
    public Result<Map<String, Object>> seatStatus(@PathVariable Long id, @RequestBody SeatStatusRequest request) {
        requireManager();
        return Result.ok(shopSeatService.setSeatsDisabled(UserContext.orgId(), id,
                request == null ? null : request.seatNos(), request != null && Boolean.TRUE.equals(request.disabled())));
    }

    // ==================== 报名列表与改期 ====================

    /**
     * 商城报名列表：座位 + 订单 + 合同派生状态，财务与校长可见
     */
    @GetMapping("/enrollments")
    public Result<Map<String, Object>> enrollments(@RequestParam(required = false) Long sessionId,
                                                   @RequestParam(required = false) String status,
                                                   @RequestParam(defaultValue = "1") int page,
                                                   @RequestParam(defaultValue = "20") int size) {
        requireBusiness();
        return Result.ok(shopSeatService.enrollments(UserContext.orgId(), sessionId, status, page, size));
    }

    public record ChangeSessionRequest(Long sessionId, List<String> seatNos, String reason) {
    }

    /**
     * 改期：先锁新座再放旧座，差额走补收单 / 差额退费申请，主合同重签
     */
    @PostMapping("/orders/{id}/change-session")
    public Result<Map<String, Object>> changeSession(@PathVariable Long id,
                                                     @RequestBody ChangeSessionRequest request,
                                                     HttpServletRequest http) {
        requireManager();
        Map<String, Object> view = shopSeatService.changeSession(id,
                request == null ? null : request.sessionId(),
                request == null ? null : request.seatNos(),
                request == null ? null : request.reason());
        http.setAttribute(OperationLogInterceptor.AUDIT_DETAIL_ATTR,
                "商城订单改期：订单 " + view.get("orderNo") + "，" + view.get("fromSessionName")
                        + " → " + view.get("toSessionName"));
        return Result.ok(view);
    }

    /** 报名列表与班期查看对财务开放；配置与写操作仍只给校长 / 平台管理员 */
    private void requireBusiness() {
        String role = UserContext.get() == null ? "" : UserContext.get().role();
        if (scopeService.isBoss() || scopeService.isPlatformAdmin() || "FINANCE".equalsIgnoreCase(role)) {
            return;
        }
        throw new BizException(403, "仅校长、平台管理员或财务可查看商城报名数据");
    }
}
