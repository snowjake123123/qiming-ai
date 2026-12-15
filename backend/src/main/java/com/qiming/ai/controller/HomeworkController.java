package com.qiming.ai.controller;

import com.qiming.ai.common.Result;
import com.qiming.ai.service.HomeworkService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 作业拍照提交与批改：家长端提交，老师端复核
 */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class HomeworkController {

    private final HomeworkService homeworkService;

    @PostMapping("/parent/homeworks")
    public Result<Map<String, Object>> submit(@RequestBody HomeworkService.SubmitRequest request) {
        return Result.ok(homeworkService.submit(request));
    }

    @GetMapping("/parent/homeworks")
    public Result<List<Map<String, Object>>> mine() {
        return Result.ok(homeworkService.list("ALL", null));
    }

    @GetMapping("/parent/homeworks/{id}")
    public Result<Map<String, Object>> mineDetail(@PathVariable Long id) {
        return Result.ok(homeworkService.detail(id));
    }

    @GetMapping("/homeworks")
    public Result<List<Map<String, Object>>> list(@RequestParam(required = false) String status,
                                                  @RequestParam(required = false) Long classId) {
        return Result.ok(homeworkService.list(status, classId));
    }

    @GetMapping("/homeworks/{id}")
    public Result<Map<String, Object>> detail(@PathVariable Long id) {
        return Result.ok(homeworkService.detail(id));
    }

    @PutMapping("/homeworks/{id}/review")
    public Result<Map<String, Object>> review(@PathVariable Long id,
                                              @RequestBody HomeworkService.ReviewRequest request) {
        return Result.ok(homeworkService.review(id, request));
    }

    @PostMapping("/homeworks/{id}/ai-review")
    public Result<Map<String, Object>> aiReview(@PathVariable Long id) {
        return Result.ok(homeworkService.aiReviewAgain(id));
    }
}
