package com.qiming.ai.controller;

import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.service.FeatureService;
import com.qiming.ai.service.ScriptService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 销售话术库：场景话术沉淀、AI 生成、使用计数与质检联动推荐
 */
@RestController
@RequestMapping("/api/scripts")
@RequiredArgsConstructor
public class ScriptController {

    private final ScriptService scriptService;
    private final FeatureService featureService;
    private final ScopeService scopeService;

    @GetMapping
    public Result<List<Map<String, Object>>> list(@RequestParam(required = false) String category,
                                                  @RequestParam(required = false) String keyword) {
        requireUse();
        return Result.ok(scriptService.list(category, keyword));
    }

    @PostMapping
    public Result<Map<String, Object>> create(@RequestBody Map<String, Object> body) {
        requireManage();
        return Result.ok(scriptService.save(body));
    }

    @PutMapping("/{id}")
    public Result<Map<String, Object>> update(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        requireManage();
        body.put("id", id);
        return Result.ok(scriptService.save(body));
    }

    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable Long id) {
        requireManage();
        scriptService.delete(id);
        return Result.ok();
    }

    @PostMapping("/{id}/use")
    public Result<Map<String, Object>> use(@PathVariable Long id) {
        requireUse();
        return Result.ok(scriptService.use(id));
    }

    @GetMapping("/recommend")
    public Result<List<Map<String, Object>>> recommend(@RequestParam(required = false) String scene,
                                                       @RequestParam(required = false) String keyword,
                                                       @RequestParam(required = false) Integer limit) {
        requireUse();
        return Result.ok(scriptService.recommend(scene, keyword, limit));
    }

    public record GenerateRequest(String category, String topic) {
    }

    @PostMapping("/ai-generate")
    public Result<Map<String, Object>> generate(@RequestBody GenerateRequest request) {
        requireManage();
        return Result.ok(scriptService.aiGenerate(request.category(), request.topic()));
    }

    @GetMapping("/categories")
    public Result<List<Map<String, Object>>> categories() {
        requireUse();
        return Result.ok(scriptService.categories());
    }

    private void requireUse() {
        if (scopeService.isTeacher() || scopeService.isParent()) {
            throw new BizException(403, "老师与家长账号不使用销售话术库");
        }
        featureService.require(UserContext.orgId(), "script_library");
    }

    private void requireManage() {
        if (!scopeService.isBoss() && !scopeService.isSales() && !scopeService.isPlatformAdmin()) {
            throw new BizException(403, "仅校长、招生顾问或平台管理员可维护话术");
        }
        featureService.require(UserContext.orgId(), "script_library");
    }
}
