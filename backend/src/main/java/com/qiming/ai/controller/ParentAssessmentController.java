package com.qiming.ai.controller;

import com.qiming.ai.common.Result;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.service.AssessmentService;
import com.qiming.ai.service.FeatureService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 家长端课后测评与学习报告（续费沟通依据）
 */
@RestController
@RequestMapping("/api/parent")
@RequiredArgsConstructor
public class ParentAssessmentController {

    private final AssessmentService assessmentService;
    private final FeatureService featureService;

    @GetMapping("/assessments")
    public Result<List<Map<String, Object>>> assessments() {
        if (!featureService.flags(UserContext.orgId()).getOrDefault("post_assessment", true)) {
            return Result.ok(List.of());
        }
        return Result.ok(assessmentService.parentAssessments());
    }

    @GetMapping("/learning-report")
    public Result<Map<String, Object>> learningReport() {
        if (!featureService.flags(UserContext.orgId()).getOrDefault("post_assessment", true)) {
            return Result.ok(Map.of());
        }
        return Result.ok(assessmentService.parentReport());
    }
}
