package com.qiming.ai.controller;

import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.service.OutreachService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 沉睡客户主动触达：策略配置、联系人分层/顾虑/黑名单、活动预览与创建、回执同步、回复标记与统计
 */
@RestController
@RequestMapping("/api/outreach")
@RequiredArgsConstructor
public class OutreachController {

    private final OutreachService outreachService;
    private final ScopeService scopeService;

    @GetMapping("/config")
    public Result<Map<String, Object>> config() {
        requireAccess();
        return Result.ok(outreachService.configView(UserContext.orgId()));
    }

    @PutMapping("/config")
    public Result<Map<String, Object>> saveConfig(@RequestBody Map<String, Object> body) {
        requireManager();
        return Result.ok(outreachService.saveConfig(UserContext.orgId(), body == null ? Map.of() : body));
    }

    @GetMapping("/contacts")
    public Result<List<Map<String, Object>>> contacts(@RequestParam(required = false) String keyword,
                                                      @RequestParam(required = false) String tier,
                                                      @RequestParam(required = false) Boolean blocked) {
        requireAccess();
        return Result.ok(outreachService.listContacts(UserContext.orgId(), keyword, tier, blocked));
    }

    @PutMapping("/contacts/{id}")
    public Result<Map<String, Object>> updateContact(@PathVariable Long id,
                                                     @RequestBody Map<String, Object> body) {
        requireAccess();
        return Result.ok(outreachService.updateContact(UserContext.orgId(), id, body == null ? Map.of() : body));
    }

    @PostMapping("/campaigns/preview")
    public Result<Map<String, Object>> preview(@RequestBody(required = false) Map<String, Object> body) {
        requireAccess();
        return Result.ok(outreachService.previewCampaign(UserContext.orgId(), body == null ? Map.of() : body));
    }

    @PostMapping("/campaigns")
    public Result<Map<String, Object>> create(@RequestBody Map<String, Object> body) {
        requireAccess();
        return Result.ok(outreachService.createCampaign(UserContext.orgId(), UserContext.userId(),
                body == null ? Map.of() : body));
    }

    @GetMapping("/campaigns")
    public Result<List<Map<String, Object>>> campaigns() {
        requireAccess();
        return Result.ok(outreachService.listCampaigns(UserContext.orgId()));
    }

    @GetMapping("/campaigns/{id}")
    public Result<Map<String, Object>> campaignDetail(@PathVariable Long id) {
        requireAccess();
        return Result.ok(outreachService.campaignDetail(UserContext.orgId(), id));
    }

    @PostMapping("/campaigns/{id}/sync")
    public Result<Map<String, Object>> syncCampaign(@PathVariable Long id) {
        requireAccess();
        return Result.ok(outreachService.syncCampaign(UserContext.orgId(), id));
    }

    @PostMapping("/attempts/{id}/reply")
    public Result<Map<String, Object>> markReply(@PathVariable Long id,
                                                 @RequestBody(required = false) Map<String, Object> body) {
        requireAccess();
        return Result.ok(outreachService.markReply(UserContext.orgId(), id, UserContext.userId(),
                body == null ? Map.of() : body));
    }

    @GetMapping("/stats")
    public Result<Map<String, Object>> stats() {
        requireAccess();
        return Result.ok(outreachService.stats(UserContext.orgId()));
    }

    private void requireAccess() {
        scopeService.requireNotTeacher();
    }

    private void requireManager() {
        if (!scopeService.canManageWecom()) {
            throw new BizException(403, "仅校长、平台管理员可维护主动触达策略");
        }
    }
}
