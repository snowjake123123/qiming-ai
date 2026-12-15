package com.qiming.ai.controller;

import com.qiming.ai.common.Result;
import com.qiming.ai.service.NotificationService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * 家长消息中心：反馈、作业批改、相册、问卷、家长会统一在这里查看
 */
@RestController
@RequestMapping("/api/parent/messages")
@RequiredArgsConstructor
public class ParentMessageController {

    private final NotificationService notificationService;

    @GetMapping
    public Result<Map<String, Object>> list(@RequestParam(required = false) Long studentId,
                                            @RequestParam(required = false) Integer page,
                                            @RequestParam(required = false) Integer size) {
        return Result.ok(notificationService.parentList(studentId, page, size));
    }

    @PutMapping("/{id}/read")
    public Result<Map<String, Object>> read(@PathVariable Long id) {
        notificationService.markRead(id);
        return Result.ok(Map.of("read", true));
    }

    @PutMapping("/read-all")
    public Result<Map<String, Object>> readAll() {
        return Result.ok(Map.of("updated", notificationService.markAllRead()));
    }
}
