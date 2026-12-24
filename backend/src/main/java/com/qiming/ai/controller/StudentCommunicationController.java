package com.qiming.ai.controller;

import com.qiming.ai.common.Result;
import com.qiming.ai.service.StudentCommunicationService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * 学员沟通：学员家长绑定企微客户后自动同步聊天记录，支持手动补录与删除
 */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class StudentCommunicationController {

    private final StudentCommunicationService communicationService;

    @GetMapping("/students/{id}/communications")
    public Result<Map<String, Object>> list(@PathVariable Long id) {
        return Result.ok(communicationService.list(id));
    }

    @PostMapping("/students/{id}/communications")
    public Result<Map<String, Object>> create(@PathVariable Long id,
                                              @RequestBody Map<String, Object> body) {
        return Result.ok(communicationService.manual(id, body));
    }

    @DeleteMapping("/students/{id}/communications/{commId}")
    public Result<Map<String, Object>> delete(@PathVariable Long id, @PathVariable Long commId) {
        return Result.ok(communicationService.delete(id, commId));
    }

    @PostMapping("/students/{id}/communications/sync")
    public Result<Map<String, Object>> sync(@PathVariable Long id) {
        return Result.ok(communicationService.sync(id));
    }
}
