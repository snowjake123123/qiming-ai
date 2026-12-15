package com.qiming.ai.controller;

import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.config.OperationLogInterceptor;
import com.qiming.ai.entity.Student;
import com.qiming.ai.mapper.StudentMapper;
import com.qiming.ai.service.PointsService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * P2-16 学员积分 / 会员体系：积分规则、学员积分查询与手动调整、积分礼品与兑换
 * 家长端走 /api/parent/points（家长账号只能访问家长端接口），只能看自己孩子。
 */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class PointsController {

    private final PointsService pointsService;
    private final ScopeService scopeService;
    private final StudentMapper studentMapper;

    public record AdjustRequest(Long studentId, Integer points, String reason) {
    }

    public record RedeemRequest(Long studentId, Long goodsId) {
    }

    // ---------------- 积分规则 ----------------

    @GetMapping("/points/rules")
    public Result<Map<String, Object>> rules() {
        requireManager();
        return Result.ok(pointsService.rules(UserContext.orgId()));
    }

    @PutMapping("/points/rules")
    public Result<Map<String, Object>> saveRules(@RequestBody Map<String, Object> body) {
        requireManager();
        return Result.ok(pointsService.saveRules(UserContext.orgId(), body));
    }

    // ---------------- 学员积分 ----------------

    /**
     * 学员积分：余额、累计获得 / 兑换与最近明细（默认最近 10 条）
     */
    @GetMapping("/points/students/{id}")
    public Result<Map<String, Object>> student(@PathVariable Long id,
                                               @RequestParam(required = false) Integer limit) {
        requireStaff();
        Student student = requireAccessibleStudent(id);
        return Result.ok(pointsService.studentView(UserContext.orgId(), student.getId(),
                limit == null ? 10 : limit));
    }

    /**
     * 手动加减积分：活动奖励等由老师 / 校长发放，必须填写原因
     */
    @PostMapping("/points/adjust")
    public Result<Map<String, Object>> adjust(@RequestBody AdjustRequest request, HttpServletRequest http) {
        requireTeacherOrManager();
        if (request == null || request.studentId() == null) {
            throw new BizException("请选择学员");
        }
        Student student = requireAccessibleStudent(request.studentId());
        Map<String, Object> view = pointsService.adjust(UserContext.orgId(), student.getId(),
                request.points(), request.reason(), UserContext.userId());
        // 审计详情写明「给谁加/减多少分、什么原因」，操作审计里可直接查到
        int points = request.points() == null ? 0 : request.points();
        http.setAttribute(OperationLogInterceptor.AUDIT_DETAIL_ATTR,
                "学员 " + student.getName() + " 积分 " + (points > 0 ? "+" : "") + points
                        + "，原因：" + request.reason());
        return Result.ok(view);
    }

    // ---------------- 积分礼品 ----------------

    /**
     * 礼品列表：默认只返回在售（家长 / 老师兑换用），all=true 时返回含已下架的全部（校长管理用）
     */
    @GetMapping("/points/goods")
    public Result<List<Map<String, Object>>> goods(@RequestParam(required = false) Boolean all) {
        requireStaff();
        boolean includeOff = Boolean.TRUE.equals(all) && canManageGoods();
        return Result.ok(pointsService.goods(UserContext.orgId(), includeOff));
    }

    @PostMapping("/points/goods")
    public Result<Map<String, Object>> createGoods(@RequestBody Map<String, Object> body) {
        requireManager();
        return Result.ok(pointsService.createGoods(UserContext.orgId(), body));
    }

    @GetMapping("/points/goods/{id}")
    public Result<Map<String, Object>> goodsDetail(@PathVariable Long id) {
        requireStaff();
        return Result.ok(pointsService.goodsDetail(UserContext.orgId(), id));
    }

    @PutMapping("/points/goods/{id}")
    public Result<Map<String, Object>> updateGoods(@PathVariable Long id,
                                                   @RequestBody Map<String, Object> body) {
        requireManager();
        return Result.ok(pointsService.updateGoods(UserContext.orgId(), id, body));
    }

    @DeleteMapping("/points/goods/{id}")
    public Result<Map<String, Object>> deleteGoods(@PathVariable Long id) {
        requireManager();
        return Result.ok(pointsService.deleteGoods(UserContext.orgId(), id));
    }

    /**
     * 老师 / 校长代学员兑换（家长端兑换见 /api/parent/points/redeem）
     */
    @PostMapping("/points/redeem")
    public Result<Map<String, Object>> redeem(@RequestBody RedeemRequest request) {
        requireTeacherOrManager();
        if (request == null || request.studentId() == null) {
            throw new BizException("请选择学员");
        }
        Student student = requireAccessibleStudent(request.studentId());
        return Result.ok(pointsService.redeem(UserContext.orgId(), student.getId(),
                request.goodsId(), UserContext.userId()));
    }

    // ---------------- 实物礼品履约 ----------------

    /** 兑换单：校长 / 老师查询自己可见学员的兑换记录，默认全部，status=PENDING 为待领取 */
    @GetMapping("/points/redemptions")
    public Result<List<Map<String, Object>>> redemptions(
            @RequestParam(required = false) String status) {
        requireTeacherOrManager();
        return Result.ok(pointsService.redemptions(UserContext.orgId(), status,
                scopeService.visibleStudentIds()));
    }

    /** 标记已领取；重复请求幂等，已取消的兑换不可履约 */
    @PostMapping("/points/redemptions/{id}/fulfill")
    public Result<Map<String, Object>> fulfill(@PathVariable Long id, HttpServletRequest http) {
        requireTeacherOrManager();
        Student student = requireAccessibleStudent(pointsService.redemptionStudentId(UserContext.orgId(), id));
        Map<String, Object> view = pointsService.fulfill(UserContext.orgId(), id, UserContext.userId());
        http.setAttribute(OperationLogInterceptor.AUDIT_DETAIL_ATTR,
                "学员 " + student.getName() + " 积分兑换礼品已标记领取，单号 " + id);
        return Result.ok(view);
    }

    /** 取消待领取实物单并退回积分；重复取消不重复退分 */
    @PostMapping("/points/redemptions/{id}/cancel")
    public Result<Map<String, Object>> cancel(@PathVariable Long id, HttpServletRequest http) {
        requireTeacherOrManager();
        Student student = requireAccessibleStudent(pointsService.redemptionStudentId(UserContext.orgId(), id));
        Map<String, Object> view = pointsService.cancel(UserContext.orgId(), id, UserContext.userId());
        http.setAttribute(OperationLogInterceptor.AUDIT_DETAIL_ATTR,
                "学员 " + student.getName() + " 积分兑换已取消并退分，单号 " + id);
        return Result.ok(view);
    }

    // ---------------- 家长端 ----------------

    /**
     * 我的积分：余额、最近明细与可兑换礼品
     */
    @GetMapping("/parent/points")
    public Result<Map<String, Object>> parentPoints() {
        Student student = parentStudent();
        Map<String, Object> view = new LinkedHashMap<>();
        view.putAll(pointsService.studentView(UserContext.orgId(), student.getId(), 10));
        view.put("goods", pointsService.goods(UserContext.orgId(), false));
        return Result.ok(view);
    }

    @PostMapping("/parent/points/redeem")
    public Result<Map<String, Object>> parentRedeem(@RequestBody Map<String, Object> body) {
        Student student = parentStudent();
        Object raw = body == null ? null : body.get("goodsId");
        Long goodsId;
        try {
            goodsId = raw == null ? null : Long.valueOf(String.valueOf(raw).trim());
        } catch (NumberFormatException e) {
            throw new BizException("请选择要兑换的礼品");
        }
        return Result.ok(pointsService.redeem(UserContext.orgId(), student.getId(),
                goodsId, UserContext.userId()));
    }

    // ---------------- 权限与范围 ----------------

    private boolean canManageGoods() {
        return scopeService.isBoss() || scopeService.isPlatformAdmin();
    }

    private void requireManager() {
        if (!canManageGoods()) {
            throw new BizException(403, "仅校长或平台管理员可维护积分规则与礼品");
        }
    }

    private void requireTeacherOrManager() {
        if (!scopeService.isTeacher() && !canManageGoods()) {
            throw new BizException(403, "仅老师、校长或平台管理员可发放积分");
        }
    }

    private void requireStaff() {
        if (scopeService.isParent()) {
            throw new BizException(403, "家长账号仅可访问家长端");
        }
    }

    private Student requireAccessibleStudent(Long studentId) {
        Student student = studentId == null ? null : studentMapper.selectById(studentId);
        if (student == null || !Objects.equals(student.getOrgId(), UserContext.orgId())) {
            throw new BizException("学员不存在");
        }
        if (!scopeService.canAccessStudent(student)) {
            throw new BizException(403, "该学员不在你负责的班级");
        }
        return student;
    }

    /**
     * 家长端：只认自己孩子（sys_user.student_id），未绑定直接拒绝
     */
    private Student parentStudent() {
        List<Long> bound = scopeService.visibleStudentIds();
        if (bound == null || bound.isEmpty()) {
            throw new BizException(403, "家长账号未绑定学员，请联系校区");
        }
        Student student = studentMapper.selectById(bound.get(0));
        if (student == null || !Objects.equals(student.getOrgId(), UserContext.orgId())) {
            throw new BizException(403, "学员不存在，请联系校区");
        }
        return student;
    }
}
