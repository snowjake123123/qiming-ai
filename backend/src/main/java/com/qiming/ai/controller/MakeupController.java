package com.qiming.ai.controller;

import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.service.ActionPermissionService;
import com.qiming.ai.service.MakeupService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 补课单：请假审批通过自动建单，教务排课 / 结单 / 取消
 */
@RestController
@RequestMapping("/api/makeups")
@RequiredArgsConstructor
public class MakeupController {

    private final MakeupService makeupService;
    private final ScopeService scopeService;
    private final ActionPermissionService actionPermissionService;

    @GetMapping
    public Result<List<Map<String, Object>>> list(@RequestParam(required = false) String status,
                                                  @RequestParam(required = false) Long studentId) {
        return Result.ok(makeupService.list(status, studentId));
    }

    public record ManualRequest(Long studentId, String title, String makeupDate,
                                String startTime, String endTime, Long teacherId, Long lessonId) {
    }

    @PostMapping
    public Result<Map<String, Object>> create(@RequestBody ManualRequest request) {
        requireAcademicWrite();
        if (request.studentId() == null) {
            throw new BizException("请选择学员");
        }
        return Result.ok(makeupService.createManual(UserContext.orgId(), request.studentId(), request.title(),
                parseDate(request.makeupDate()), request.startTime(), request.endTime(), request.teacherId(),
                request.lessonId()));
    }

    /**
     * 手工建单的原课次候选：按学员所在班取近 30 天到未来 7 天的课次
     */
    @GetMapping("/lesson-options")
    public Result<List<Map<String, Object>>> lessonOptions(@RequestParam(required = false) Long studentId) {
        requireAcademicWrite();
        if (studentId == null) {
            return Result.ok(List.of());
        }
        return Result.ok(makeupService.lessonOptionsForStudent(studentId));
    }

    public record ScheduleRequest(String makeupDate, String startTime, String endTime, Long teacherId, Long roomId) {
    }

    @PutMapping("/{id}/schedule")
    public Result<Map<String, Object>> schedule(@PathVariable Long id, @RequestBody ScheduleRequest request) {
        requireAcademicWrite();
        return Result.ok(makeupService.schedule(id, parseDate(request.makeupDate()), request.startTime(),
                request.endTime(), request.teacherId(), request.roomId()));
    }

    @PostMapping("/{id}/done")
    public Result<Map<String, Object>> done(@PathVariable Long id) {
        requireAcademicWrite();
        return Result.ok(makeupService.done(id));
    }

    @PostMapping("/{id}/cancel")
    public Result<Map<String, Object>> cancel(@PathVariable Long id) {
        requireAcademicWrite();
        return Result.ok(makeupService.cancel(id));
    }

    /**
     * 补数据：已通过但没有补课单的请假记录补建一次（幂等，可重复调用）
     */
    @PostMapping("/backfill")
    public Result<Map<String, Object>> backfill() {
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin()) {
            throw new BizException(403, "仅校长或平台管理员可补齐补课单");
        }
        return Result.ok(makeupService.backfillApprovedLeaves());
    }

    /**
     * 补课是教务操作：招生顾问没有课表入口，直接按 id 调用也要拦住
     */
    private void requireAcademicWrite() {
        // DENY 模式下动作矩阵放行即通过；LOG 模式保持原角色判断
        if (actionPermissionService.passThroughLegacy()) {
            return;
        }
        if (scopeService.isSales()) {
            throw actionPermissionService.legacyDenied("维护补课单");
        }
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
