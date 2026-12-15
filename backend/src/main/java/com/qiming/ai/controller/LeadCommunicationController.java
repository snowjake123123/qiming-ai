package com.qiming.ai.controller;

import com.qiming.ai.common.Result;
import com.qiming.ai.service.LeadCommunicationService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 线索沟通：绑定企微微信客户、同步聊天记录、手动补录、AI 回复建议与一键发送
 */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class LeadCommunicationController {

    private final LeadCommunicationService communicationService;

    @GetMapping("/leads/{id}/communications")
    public Result<Map<String, Object>> list(@PathVariable Long id) {
        return Result.ok(communicationService.list(id));
    }

    @PostMapping("/leads/{id}/communications")
    public Result<Map<String, Object>> create(@PathVariable Long id,
                                              @RequestBody Map<String, Object> body) {
        return Result.ok(communicationService.manual(id, body));
    }

    @DeleteMapping("/leads/{id}/communications/{commId}")
    public Result<Map<String, Object>> delete(@PathVariable Long id, @PathVariable Long commId) {
        return Result.ok(communicationService.delete(id, commId));
    }

    @PostMapping("/leads/{id}/communications/sync")
    public Result<Map<String, Object>> sync(@PathVariable Long id) {
        return Result.ok(communicationService.sync(id));
    }

    @GetMapping("/leads/{id}/wecom-candidates")
    public Result<List<Map<String, Object>>> candidates(@PathVariable Long id,
                                                        @RequestParam(required = false) String keyword) {
        return Result.ok(communicationService.candidates(keyword));
    }

    @PostMapping("/leads/{id}/wecom-bind")
    public Result<Map<String, Object>> bind(@PathVariable Long id,
                                            @RequestBody Map<String, Object> body) {
        return Result.ok(communicationService.bind(id, body.get("externalUserId") == null
                ? null : String.valueOf(body.get("externalUserId"))));
    }

    @DeleteMapping("/leads/{id}/wecom-bind")
    public Result<Map<String, Object>> unbind(@PathVariable Long id) {
        return Result.ok(communicationService.unbind(id));
    }

    @PostMapping("/leads/{id}/reply-suggestion")
    public Result<Map<String, Object>> suggestion(@PathVariable Long id) {
        return Result.ok(communicationService.suggestion(id));
    }

    @PostMapping("/leads/{id}/reply-send")
    public Result<Map<String, Object>> send(@PathVariable Long id,
                                            @RequestBody Map<String, Object> body) {
        return Result.ok(communicationService.sendReply(id,
                body.get("content") == null ? null : String.valueOf(body.get("content")),
                body.get("openKfId") == null ? null : String.valueOf(body.get("openKfId"))));
    }
}
