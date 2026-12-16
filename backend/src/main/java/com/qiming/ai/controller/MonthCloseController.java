package com.qiming.ai.controller;

import com.qiming.ai.common.Result;
import com.qiming.ai.common.RequireAction;
import com.qiming.ai.service.MonthCloseService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 月结锁定：查看状态 / 预检 / 锁定 / 解锁 / 日志。
 * 权限在 Service 内统一校验（锁定与解锁只允许 BOSS / PLATFORM_ADMIN）。
 */
@RestController
@RequestMapping("/api/month-close")
@RequiredArgsConstructor
public class MonthCloseController {

    private final MonthCloseService monthCloseService;

    public record LockRequest(Boolean force, String reason) {
    }

    public record UnlockRequest(String reason) {
    }

    @GetMapping
    public Result<List<Map<String, Object>>> list(@RequestParam(required = false) String year) {
        return Result.ok(monthCloseService.list(year));
    }

    @GetMapping("/{month}/precheck")
    public Result<Map<String, Object>> precheck(@PathVariable String month) {
        return Result.ok(monthCloseService.precheck(month));
    }

    @RequireAction("monthClose.lock")
    @PostMapping("/{month}/lock")
    public Result<Map<String, Object>> lock(@PathVariable String month,
                                            @RequestBody(required = false) LockRequest request) {
        LockRequest req = request == null ? new LockRequest(false, null) : request;
        return Result.ok(monthCloseService.lock(month, Boolean.TRUE.equals(req.force()), req.reason()));
    }

    @RequireAction("monthClose.unlock")
    @PostMapping("/{month}/unlock")
    public Result<Map<String, Object>> unlock(@PathVariable String month,
                                              @RequestBody(required = false) UnlockRequest request) {
        UnlockRequest req = request == null ? new UnlockRequest(null) : request;
        return Result.ok(monthCloseService.unlock(month, req.reason()));
    }

    @GetMapping("/{month}/logs")
    public Result<List<Map<String, Object>>> logs(@PathVariable String month) {
        return Result.ok(monthCloseService.logs(month));
    }
}
