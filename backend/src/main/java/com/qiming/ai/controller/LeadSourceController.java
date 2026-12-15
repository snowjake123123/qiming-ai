package com.qiming.ai.controller;

import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.service.LeadIntakeService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 线索聚合配置：平台接入、Webhook 地址、字段映射与推送日志
 */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class LeadSourceController {

    private final LeadIntakeService intakeService;
    private final ScopeService scopeService;

    @GetMapping("/lead-sources")
    public Result<List<Map<String, Object>>> list() {
        scopeService.requireNotTeacher();
        return Result.ok(intakeService.list());
    }

    /**
     * 平台接入预设：新建接入时给出默认来源与字段映射
     */
    @GetMapping("/lead-sources/presets")
    public Result<List<Map<String, Object>>> presets() {
        scopeService.requireNotTeacher();
        return Result.ok(intakeService.presets());
    }

    @PostMapping("/lead-sources")
    public Result<Map<String, Object>> create(@RequestBody Map<String, Object> body) {
        requireManage();
        return Result.ok(intakeService.save(body));
    }

    @PutMapping("/lead-sources/{id}")
    public Result<Map<String, Object>> update(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        requireManage();
        body.put("id", id);
        return Result.ok(intakeService.save(body));
    }

    @DeleteMapping("/lead-sources/{id}")
    public Result<Map<String, Object>> delete(@PathVariable Long id) {
        requireManage();
        intakeService.delete(id);
        return Result.ok(Map.of("id", id));
    }

    @PostMapping("/lead-sources/{id}/rotate")
    public Result<Map<String, Object>> rotate(@PathVariable Long id) {
        requireManage();
        return Result.ok(intakeService.rotateToken(id));
    }

    @GetMapping("/lead-sources/{id}/logs")
    public Result<List<Map<String, Object>>> logs(@PathVariable Long id,
                                                  @RequestParam(required = false) Integer limit) {
        scopeService.requireNotTeacher();
        return Result.ok(intakeService.logs(id, limit));
    }

    /**
     * 原始登记列表：查看每条推送的落库状态，失败的可直接重放
     */
    @GetMapping("/lead-sources/{id}/raws")
    public Result<List<Map<String, Object>>> raws(@PathVariable Long id,
                                                  @RequestParam(required = false) Integer limit) {
        scopeService.requireNotTeacher();
        return Result.ok(intakeService.raws(id, limit == null ? 30 : limit));
    }

    @PostMapping("/lead-sources/raws/{rawId}/replay")
    public Result<Map<String, Object>> replay(@PathVariable Long rawId) {
        requireManage();
        return Result.ok(intakeService.replay(rawId));
    }

    private void requireManage() {
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin()) {
            throw new BizException(403, "仅校长或平台管理员可管理线索接入");
        }
    }
}
