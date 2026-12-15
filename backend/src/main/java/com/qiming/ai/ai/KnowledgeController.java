package com.qiming.ai.ai;

import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.KnowledgeItem;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/knowledge")
@RequiredArgsConstructor
public class KnowledgeController {

    private final KnowledgeService knowledgeService;
    private final ScopeService scopeService;

    @GetMapping
    public Result<List<KnowledgeItem>> list(@RequestParam(required = false) String keyword,
                                            @RequestParam(required = false) String category) {
        if (scopeService.isParent()) {
            throw new BizException(403, "家长账号不能查看机构知识库");
        }
        return Result.ok(knowledgeService.list(UserContext.orgId(), keyword, category));
    }

    @PostMapping
    public Result<KnowledgeItem> save(@RequestBody KnowledgeItem body) {
        requireManage();
        return Result.ok(knowledgeService.save(UserContext.orgId(), UserContext.userId(), body));
    }

    @PostMapping("/{id}/toggle")
    public Result<KnowledgeItem> toggle(@PathVariable Long id) {
        requireManage();
        return Result.ok(knowledgeService.toggle(UserContext.orgId(), id));
    }

    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable Long id) {
        requireManage();
        knowledgeService.delete(UserContext.orgId(), id);
        return Result.ok();
    }

    private void requireManage() {
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin()) {
            throw new BizException(403, "仅校长或平台管理员可以维护知识库");
        }
    }
}
