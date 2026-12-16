package com.qiming.ai.controller;

import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.RequireAction;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.entity.EduContract;
import com.qiming.ai.entity.EduOrder;
import com.qiming.ai.mapper.EduContractMapper;
import com.qiming.ai.mapper.EduOrderMapper;
import com.qiming.ai.service.ContractNumberService;
import com.qiming.ai.service.ContractService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.service.ActionPermissionService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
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
 * P0-4 电子合同：生成、查询与家长在线签署。
 * 家长账号只能看到并签署自己孩子的合同（服务层按学员数据权限校验）。
 */
@RestController
@RequestMapping("/api/contracts")
@RequiredArgsConstructor
public class ContractController {

    private final ContractService contractService;
    private final ContractNumberService contractNumberService;
    private final ScopeService scopeService;
    private final ActionPermissionService actionPermissionService;
    private final EduOrderMapper orderMapper;
    private final EduContractMapper contractMapper;
    private final com.fasterxml.jackson.databind.ObjectMapper objectMapper;

    /**
     * 按订单生成合同：已有未签合同会按最新模板刷新，已签的不能重新生成
     */
    @RequireAction("contract.generate")
    @PostMapping("/generate")
    public Result<Map<String, Object>> generate(@RequestParam Long orderId) {
        // 合同由校方生成，家长只负责查看与签署
        if (scopeService.isParent()) {
            throw new BizException(403, "合同由校区生成，家长无需操作");
        }
        requireOrderAccess(orderId);
        return Result.ok(contractService.generate(orderId));
    }

    /**
     * 订单下的合同列表；不带 orderId 时作为合同中心，支持按编号 / 族号 / 状态 / 时间筛选
     */
    @GetMapping
    public Result<List<Map<String, Object>>> list(@RequestParam(required = false) Long orderId,
                                                  @RequestParam(required = false) String contractNo,
                                                  @RequestParam(required = false) String familyNo,
                                                  @RequestParam(required = false) String status,
                                                  @RequestParam(required = false) String from,
                                                  @RequestParam(required = false) String to) {
        if (orderId != null) {
            requireOrderAccess(orderId);
            return Result.ok(contractService.listByOrder(orderId));
        }
        return Result.ok(contractService.search(contractNo, familyNo, status,
                parseTime(from), parseTime(to)));
    }

    /**
     * 合同操作时间线：作废 / 重签 / 补充协议的来龙去脉
     */
    @GetMapping("/{id}/events")
    public Result<List<Map<String, Object>>> events(@PathVariable Long id) {
        requireSchoolSide();
        requireContractAccess(id);
        return Result.ok(contractService.events(id));
    }

    /**
     * 导出留痕：前端打印 / 存 PDF 前调用，写一条 EXPORT 事件
     */
    @RequireAction("contract.export")
    @PostMapping("/{id}/export")
    public Result<Map<String, Object>> export(@PathVariable Long id) {
        requireSchoolSide();
        requireContractAccess(id);
        return Result.ok(contractService.exportRecord(id));
    }

    /**
     * 历史合同编号回填：先 dry-run 看数量与冲突，确认后再执行；可重复执行
     */
    @PostMapping("/backfill")
    public Result<Map<String, Object>> backfill(@RequestParam(defaultValue = "true") boolean dryRun) {
        requireSchoolSide();
        requirePlatformOrBoss("回填合同编号");
        return Result.ok(contractNumberService.backfill(dryRun));
    }

    /**
     * 合同详情：返回 HTML，前端直接内嵌展示或另存 PDF
     */
    @GetMapping("/{id}")
    public Result<Map<String, Object>> detail(@PathVariable Long id) {
        requireContractAccess(id);
        return Result.ok(contractService.detail(id));
    }

    public record SignRequest(String signerName, String reason) {
    }

    /**
     * 签署：家长账号签自己孩子的合同走原路径；内部角色调用同一路径时自动转成「校方代签」语义，
     * 校验 {@code contract.sign} 动作并要求原因（≥5 字），不再直接 403，兼容旧前端与旧脚本。
     */
    @PostMapping("/{id}/sign")
    public Result<Map<String, Object>> sign(@PathVariable Long id,
                                            @RequestBody(required = false) SignRequest request,
                                            HttpServletRequest servletRequest) {
        String signer = request == null || request.signerName() == null || request.signerName().isBlank()
                ? null : request.signerName().trim();
        if (!scopeService.isParent()) {
            // 旧签署入口转代签：与 /counter-sign 同一套动作权限与原因留痕
            requireSchoolSide();
            requireContractAccess(id);
            String reason = servletRequest.getParameter("reason");
            if ((reason == null || reason.isBlank()) && request != null) {
                reason = request.reason();
            }
            actionPermissionService.enforce("contract.sign", reason, "contract", id, "旧签署入口转校方代签");
            String schoolSigner = signer == null ? UserContext.get().name() : signer;
            return Result.ok(contractService.sign(id, schoolSigner, clientIp(servletRequest)));
        }
        requireContractAccess(id);
        return Result.ok(contractService.sign(id, signer, clientIp(servletRequest)));
    }

    public record CounterSignRequest(String signerName, String reason) {
    }

    /**
     * 校方代签 / 线下签署登记：必须走 contract.sign 动作权限，原因支持 query 或 JSON body
     */
    @RequireAction("contract.sign")
    @PostMapping("/{id}/counter-sign")
    public Result<Map<String, Object>> counterSign(@PathVariable Long id,
                                                   @RequestBody(required = false) CounterSignRequest request,
                                                   HttpServletRequest servletRequest) {
        requireSchoolSide();
        requireContractAccess(id);
        String reason = request != null && request.reason() != null && !request.reason().isBlank()
                ? request.reason() : servletRequest.getParameter("reason");
        actionPermissionService.requireBodyReason("contract.sign", reason);
        String signer = request == null || request.signerName() == null || request.signerName().isBlank()
                ? UserContext.get().name() : request.signerName().trim();
        return Result.ok(contractService.sign(id, signer, clientIp(servletRequest)));
    }

    /**
     * 提交签署：DRAFT → PENDING_SIGN
     */
    @RequireAction("contract.submit")
    @PostMapping("/{id}/submit")
    public Result<Map<String, Object>> submit(@PathVariable Long id) {
        requireContractManager("提交合同签署");
        requireContractAccess(id);
        return Result.ok(contractService.submit(id));
    }

    /**
     * 重签：旧版 VOID + 新版 v+1，parentContractId 串版本链
     */
    @RequireAction("contract.resign")
    @PostMapping("/{id}/resign")
    public Result<Map<String, Object>> resign(@PathVariable Long id,
                                              @RequestBody(required = false) Map<String, Object> body,
                                              HttpServletRequest servletRequest) {
        requireContractManager("重签合同");
        requireContractAccess(id);
        String bodyReason = body == null || body.get("reason") == null ? null : String.valueOf(body.get("reason"));
        String reason = bodyReason != null && !bodyReason.isBlank() ? bodyReason : servletRequest.getParameter("reason");
        actionPermissionService.requireBodyReason("contract.resign", reason);
        return Result.ok(contractService.resign(id, reason));
    }

    /**
     * 作废：保留合同与审计字段，不物理删除。
     * 原因优先取 query（前端动作权限拦截器也读 query 的 reason）；
     * 兼容历史调用仍以 JSON body 提交 reason 的情况，但不再声明 @RequestBody，
     * 避免 form-urlencoded / 空 body 被 Spring 当作必须解析的请求体而报错。
     */
    @RequireAction("contract.void")
    @PostMapping("/{id}/void")
    public Result<Map<String, Object>> voidPost(@PathVariable Long id,
                                                @RequestParam(required = false) String reason,
                                                HttpServletRequest request) {
        requireContractManager("作废合同");
        requireContractAccess(id);
        String text = reason != null && !reason.isBlank() ? reason : jsonReason(request);
        // contract.void 的原因校验从拦截器下放到这里：query 与 JSON body 两种形态统一校验
        if (text == null || text.trim().length() < 5) {
            throw new BizException(4001, "请填写操作原因（不少于 5 个字）");
        }
        return Result.ok(contractService.voidContract(id, text));
    }

    /** 历史调用兼容：仅当请求体是 JSON 时尝试读取 reason，读不到按未传处理 */
    private String jsonReason(HttpServletRequest request) {
        String contentType = request.getContentType() == null ? "" : request.getContentType().toLowerCase();
        if (!contentType.contains("application/json")) {
            return null;
        }
        try (java.io.InputStream in = request.getInputStream()) {
            Map<?, ?> body = objectMapper.readValue(in, Map.class);
            Object value = body == null ? null : body.get("reason");
            return value == null ? null : String.valueOf(value);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 生成补充协议：部分退费 / 转班 / 改课包时主合同保持不动
     */
    @RequireAction("contract.supplement")
    @PostMapping("/supplement")
    public Result<Map<String, Object>> supplement(@RequestParam Long orderId,
                                                  @RequestBody(required = false) Map<String, Object> body) {
        requireContractManager("生成补充协议");
        requireOrderAccess(orderId);
        String reason = body == null || body.get("reason") == null ? null : String.valueOf(body.get("reason"));
        String source = body == null || body.get("source") == null ? "MANUAL" : String.valueOf(body.get("source"));
        return Result.ok(contractService.createSupplement(orderId, reason, source));
    }

    /**
     * 物理删除：仅草稿允许；其它状态返回 403，请使用作废保留审计
     */
    @DeleteMapping("/{id}")
    public Result<Map<String, Object>> delete(@PathVariable Long id) {
        requireSchoolSide();
        requireContractAccess(id);
        return Result.ok(contractService.deleteDraft(id));
    }

    private void requireSchoolSide() {
        if (scopeService.isParent()) {
            throw new BizException(403, "合同由校区管理，家长只负责签署");
        }
    }

    /**
     * 作废 / 重签属于合同变更：只允许校长、平台管理员与财务角色操作，
     * 老师与招生顾问即使能看到学员也不能改合同
     */
    private void requireContractManager(String action) {
        if (actionPermissionService.passThroughLegacy()) {
            return;
        }
        String role = scopeService.role() == null ? "" : scopeService.role().toUpperCase();
        if (!java.util.List.of("BOSS", "PLATFORM_ADMIN", "FINANCE").contains(role)) {
            throw actionPermissionService.legacyDenied(action);
        }
    }

    private void requireOrderAccess(Long orderId) {
        EduOrder order = orderId == null ? null : orderMapper.selectById(orderId);
        if (order == null || !Objects.equals(order.getOrgId(), UserContext.orgId())) {
            throw new BizException("订单不存在");
        }
        requireStudentAccess(order.getStudentId(), "合同");
    }

    private void requireContractAccess(Long id) {
        EduContract contract = id == null ? null : contractMapper.selectById(id);
        if (contract == null || !Objects.equals(contract.getOrgId(), UserContext.orgId())) {
            throw new BizException("合同不存在");
        }
        Long studentId = contract.getStudentId();
        if (studentId == null && contract.getOrderId() != null) {
            EduOrder order = orderMapper.selectById(contract.getOrderId());
            studentId = order == null ? null : order.getStudentId();
        }
        requireStudentAccess(studentId, "合同");
    }

    private void requireStudentAccess(Long studentId, String document) {
        if (!scopeService.canAccessBusinessStudent(studentId)) {
            throw new BizException(403, "无权操作该学员的" + document);
        }
    }

    /**
     * 合同编号回填属于数据修复：只给校长与平台管理员
     */
    private void requirePlatformOrBoss(String action) {
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin()) {
            throw new BizException(403, "仅校长或平台管理员可" + action);
        }
    }

    private java.time.LocalDateTime parseTime(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            String text = value.trim();
            if (text.length() == 10) {
                return java.time.LocalDate.parse(text).atStartOfDay();
            }
            return java.time.LocalDateTime.parse(text.replace(' ', 'T'));
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 签署 IP：优先取代理头里的真实来源，便于纠纷时留痕
     */
    private String clientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        String realIp = request.getHeader("X-Real-IP");
        if (realIp != null && !realIp.isBlank()) {
            return realIp.trim();
        }
        return request.getRemoteAddr();
    }
}
