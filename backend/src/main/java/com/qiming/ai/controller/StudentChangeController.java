package com.qiming.ai.controller;

import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.service.ActionPermissionService;
import com.qiming.ai.service.StudentChangeService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 学员异动：老师 / 顾问提交转班、退班、休学、复学，校长审批后改学籍
 */
@RestController
@RequestMapping("/api/student-changes")
@RequiredArgsConstructor
public class StudentChangeController {

    private final StudentChangeService studentChangeService;
    private final ScopeService scopeService;
    private final ActionPermissionService actionPermissionService;

    @GetMapping
    public Result<List<Map<String, Object>>> list(@RequestParam(required = false) String status) {
        return Result.ok(studentChangeService.list(status));
    }

    public record ApplyRequest(Long studentId, String type, Long toClassId, String effectiveDate, String reason) {
    }

    @PostMapping
    public Result<Map<String, Object>> apply(@RequestBody ApplyRequest request) {
        String type = request.type() == null ? "" : request.type().trim().toUpperCase();
        // 转班 / 退班分别对应独立动作；休学、复学仍按原有角色判断
        String actionCode = switch (type) {
            case "TRANSFER" -> "student.transfer";
            case "QUIT" -> "student.leave";
            default -> null;
        };
        if (actionCode != null) {
            actionPermissionService.enforce(actionCode, request.reason(), "STUDENT", request.studentId(), type);
        }
        boolean legacyAllowed = scopeService.isBoss() || scopeService.isSales() || scopeService.isTeacher();
        if (!legacyAllowed && !actionPermissionService.passThroughLegacy()) {
            throw actionCode != null ? actionPermissionService.legacyDenied("提交学员异动")
                    : new BizException(403, "仅校长、招生顾问或老师可提交学员异动");
        }
        return Result.ok(studentChangeService.apply(request.studentId(), request.type(), request.toClassId(),
                parseDate(request.effectiveDate()), request.reason()));
    }

    public record ReviewRequest(Boolean approve, String remark) {
    }

    @PutMapping("/{id}/review")
    public Result<Map<String, Object>> review(@PathVariable Long id, @RequestBody ReviewRequest request) {
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin()) {
            throw new BizException(403, "仅校长或平台管理员可审批学员异动");
        }
        if (request.approve() == null) {
            throw new BizException("请选择审批结果");
        }
        return Result.ok(studentChangeService.review(id, request.approve(), request.remark()));
    }

    private LocalDate parseDate(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(text.trim());
        } catch (Exception e) {
            return null;
        }
    }
}
