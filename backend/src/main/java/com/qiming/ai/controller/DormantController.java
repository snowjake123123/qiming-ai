package com.qiming.ai.controller;

import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.service.DormantLeadService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * 沉睡客户：识别、列表、唤醒与忽略
 */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class DormantController {

    private final DormantLeadService dormantLeadService;
    private final ScopeService scopeService;

    @GetMapping("/dormant/leads")
    public Result<Map<String, Object>> list(@RequestParam(required = false) String type,
                                            @RequestParam(required = false) Long ownerId,
                                            @RequestParam(required = false) String keyword,
                                            @RequestParam(defaultValue = "1") Integer page,
                                            @RequestParam(defaultValue = "20") Integer size) {
        return Result.ok(dormantLeadService.list(type, ownerId, keyword, page, size));
    }

    @GetMapping("/dormant/stats")
    public Result<Map<String, Object>> stats() {
        return Result.ok(dormantLeadService.stats());
    }

    /**
     * 影响面预览：按当前规则试算会命中多少沉睡客户、前 20 条名单，只读不写
     */
    @GetMapping("/dormant/preview")
    public Result<Map<String, Object>> preview() {
        return Result.ok(dormantLeadService.preview());
    }

    /**
     * 立即扫描：校长手动触发一次沉睡识别，不用等每日定时任务
     */
    @PostMapping("/dormant/scan")
    public Result<Map<String, Object>> scan() {
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin()) {
            throw new BizException(403, "仅校长或平台管理员可执行沉睡扫描");
        }
        return Result.ok(dormantLeadService.scan(UserContext.orgId()));
    }

    @PostMapping("/dormant/{id}/wake")
    public Result<Map<String, Object>> wake(@PathVariable Long id,
                                            @RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(dormantLeadService.wake(id, body));
    }

    @PostMapping("/dormant/{id}/dismiss")
    public Result<Map<String, Object>> dismiss(@PathVariable Long id) {
        return Result.ok(dormantLeadService.dismiss(id));
    }
}
