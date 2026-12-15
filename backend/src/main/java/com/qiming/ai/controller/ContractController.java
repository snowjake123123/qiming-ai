package com.qiming.ai.controller;

import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.entity.EduContract;
import com.qiming.ai.entity.EduOrder;
import com.qiming.ai.mapper.EduContractMapper;
import com.qiming.ai.mapper.EduOrderMapper;
import com.qiming.ai.service.ContractService;
import com.qiming.ai.common.UserContext;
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
    private final ScopeService scopeService;
    private final EduOrderMapper orderMapper;
    private final EduContractMapper contractMapper;

    /**
     * 按订单生成合同：已有未签合同会按最新模板刷新，已签的不能重新生成
     */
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
     * 订单下的合同列表
     */
    @GetMapping
    public Result<List<Map<String, Object>>> list(@RequestParam(required = false) Long orderId) {
        if (orderId != null) {
            requireOrderAccess(orderId);
        }
        return Result.ok(contractService.listByOrder(orderId));
    }

    /**
     * 合同详情：返回 HTML，前端直接内嵌展示或另存 PDF
     */
    @GetMapping("/{id}")
    public Result<Map<String, Object>> detail(@PathVariable Long id) {
        requireContractAccess(id);
        return Result.ok(contractService.detail(id));
    }

    public record SignRequest(String signerName) {
    }

    /**
     * 家长签署：记录签署人、时间与 IP，已签署不可重复签
     */
    @PostMapping("/{id}/sign")
    public Result<Map<String, Object>> sign(@PathVariable Long id,
                                            @RequestBody(required = false) SignRequest request,
                                            HttpServletRequest servletRequest) {
        requireContractAccess(id);
        String signer = request == null ? null : request.signerName();
        return Result.ok(contractService.sign(id, signer, clientIp(servletRequest)));
    }

    /**
     * 作废合同：未签署合同可手动作废；已签署合同禁止删除，
     * 只能通过整单退费或重签由系统自动作废，保留版本与审计痕迹（P0）。
     */
    @DeleteMapping("/{id}")
    public Result<Map<String, Object>> voidContract(@PathVariable Long id) {
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin()) {
            throw new BizException(403, "仅校长或平台管理员可作废合同");
        }
        requireContractAccess(id);
        EduContract contract = contractMapper.selectById(id);
        if (contract != null && ContractService.STATUS_SIGNED.equals(contract.getStatus())) {
            throw new BizException(403, "已签署合同不能删除，请通过退费或重签自动作废");
        }
        return Result.ok(contractService.voidContract(id));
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
