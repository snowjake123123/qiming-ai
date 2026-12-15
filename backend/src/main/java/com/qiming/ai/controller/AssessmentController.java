package com.qiming.ai.controller;

import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.service.AssessmentService;
import com.qiming.ai.service.FeatureService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 课后动态测评：任务看板、提醒、手动布置与续费支撑报告
 */
@RestController
@RequestMapping("/api/assessments")
@RequiredArgsConstructor
public class AssessmentController {

    private final AssessmentService assessmentService;
    private final FeatureService featureService;
    private final ScopeService scopeService;

    @GetMapping
    public Result<List<Map<String, Object>>> list(@RequestParam(required = false) String status,
                                                  @RequestParam(required = false) Long classId,
                                                  @RequestParam(required = false) Long studentId) {
        requireUse();
        return Result.ok(assessmentService.list(status, classId, studentId));
    }

    @GetMapping("/stats")
    public Result<Map<String, Object>> stats() {
        requireUse();
        return Result.ok(assessmentService.stats());
    }

    public record RemindRequest(Long id) {
    }

    @PostMapping("/remind")
    public Result<Map<String, Object>> remind(@RequestBody(required = false) RemindRequest request) {
        requireUse();
        return Result.ok(assessmentService.remind(request == null ? null : request.id()));
    }

    @PostMapping("/generate")
    public Result<Map<String, Object>> generate(@RequestBody AssessmentService.ManualRequest request) {
        if (scopeService.isSales()) {
            throw new BizException(403, "招生顾问不能布置测评，请联系任课老师");
        }
        return Result.ok(assessmentService.generateManual(request));
    }

    public record RenewalRequest(Long studentId) {
    }

    public record BackfillRequest(Integer limit) {
    }

    /**
     * 补跑：已结束但没有测评的课次补生成一次（幂等，可重复调用）
     */
    @PostMapping("/backfill")
    public Result<Map<String, Object>> backfill(@RequestBody(required = false) BackfillRequest request) {
        if (scopeService.isSales()) {
            throw new BizException(403, "招生顾问不能布置测评，请联系任课老师");
        }
        return Result.ok(assessmentService.backfillFinishedLessons(request == null ? null : request.limit()));
    }

    @PostMapping("/renewal-support")
    public Result<Map<String, Object>> renewalSupport(@RequestBody RenewalRequest request) {
        if (scopeService.isTeacher()) {
            throw new BizException(403, "续费支撑报告由校长或招生顾问使用");
        }
        featureService.require(UserContext.orgId(), "renewal_support");
        return Result.ok(assessmentService.renewalSupport(request.studentId()));
    }

    private void requireUse() {
        featureService.require(UserContext.orgId(), "post_assessment");
    }
}
