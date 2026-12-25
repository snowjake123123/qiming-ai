package com.qiming.ai.wecom;

import com.qiming.ai.common.BizException;
import com.qiming.ai.common.PageResult;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 企业微信「客户联系 / 群发」管理接口（校长 / 平台管理员）
 */
@RestController
@RequestMapping("/api/wecom/customer")
@RequiredArgsConstructor
public class WecomCustomerController {

    private final WecomCustomerService service;
    private final ScopeService scopeService;
    private final WecomAccessCenterService accessCenterService;

    @Value("${qiming.public-base-url:https://www.doudouteng.com/qiming}")
    private String publicBaseUrl;

    @GetMapping("/config")
    public Result<Map<String, Object>> config() {
        requireManager();
        return Result.ok(service.configView(UserContext.orgId(), callbackUrlFor(UserContext.orgId())));
    }

    @PutMapping("/config")
    public Result<Map<String, Object>> saveConfig(@RequestBody Map<String, Object> body) {
        requireManager();
        accessCenterService.assertLegacyCredentialWrite(UserContext.orgId(), body, "customer");
        String corpId = body == null ? "" : String.valueOf(body.getOrDefault("corpId", "")).trim();
        if (!corpId.isEmpty()) {
            accessCenterService.assertCorpIdUnique(UserContext.orgId(), corpId);
        }
        service.saveConfig(UserContext.orgId(), body);
        accessCenterService.recordAudit(UserContext.orgId(), "LEGACY_CONFIG_SAVE",
                "旧入口保存客户联系运营配置", "旧入口配置保存");
        return Result.ok(service.configView(UserContext.orgId(), callbackUrlFor(UserContext.orgId())));
    }

    @PostMapping("/config/test")
    public Result<Map<String, Object>> test() {
        requireManager();
        return Result.ok(service.test(UserContext.orgId()));
    }

    @GetMapping("/contacts")
    public Result<PageResult<Map<String, Object>>> contacts(@RequestParam(required = false) String keyword,
                                                            @RequestParam(required = false) Long staffId,
                                                            @RequestParam(required = false, defaultValue = "ACTIVE") String status,
                                                            @RequestParam(defaultValue = "1") long page,
                                                            @RequestParam(defaultValue = "20") long size) {
        requireAccess();
        return Result.ok(service.listContacts(UserContext.orgId(), keyword, staffId, status, page, size));
    }

    @PostMapping("/contacts/sync")
    public Result<Map<String, Object>> syncContacts() {
        requireAccess();
        Long orgId = UserContext.orgId();
        accessCenterService.assertCapabilityUsable(orgId, "CUSTOMER_CONTACT");
        try {
            Map<String, Object> result = service.syncContacts(orgId);
            accessCenterService.recordExternalSync(orgId, "CUSTOMER",
                    intValue(result.get("synced")), intValue(result.get("errors")), "", UserContext.userId());
            return Result.ok(result);
        } catch (RuntimeException e) {
            accessCenterService.recordExternalSync(orgId, "CUSTOMER", 0, 1, e.getMessage(), UserContext.userId());
            throw e;
        }
    }

    private int intValue(Object value) {
        return value instanceof Number number ? number.intValue() : 0;
    }

    @PostMapping("/contacts/{id}/welcome/resend")
    public Result<Map<String, Object>> resendWelcome(@PathVariable Long id) {
        requireAccess();
        accessCenterService.assertCapabilityUsable(UserContext.orgId(), "CUSTOMER_CONTACT");
        return Result.ok(service.resendWelcome(UserContext.orgId(), id, UserContext.userId()));
    }

    @PostMapping("/group-send/preview")
    public Result<Map<String, Object>> groupSendPreview(@RequestBody(required = false) Map<String, Object> body) {
        requireAccess();
        accessCenterService.assertCapabilityUsable(UserContext.orgId(), "CUSTOMER_CONTACT");
        return Result.ok(service.groupSendPreview(UserContext.orgId(), body == null ? Map.of() : body));
    }

    @PostMapping("/group-send")
    public Result<Map<String, Object>> groupSend(@RequestBody Map<String, Object> body) {
        requireAccess();
        accessCenterService.assertCapabilityUsable(UserContext.orgId(), "CUSTOMER_CONTACT");
        return Result.ok(service.createGroupSend(UserContext.orgId(), UserContext.userId(),
                body == null ? Map.of() : body));
    }

    @GetMapping("/group-send/tasks")
    public Result<List<Map<String, Object>>> tasks() {
        requireAccess();
        return Result.ok(service.listGroupSendTasks(UserContext.orgId()));
    }

    @GetMapping("/group-send/tasks/{id}")
    public Result<Map<String, Object>> taskDetail(@PathVariable Long id) {
        requireAccess();
        return Result.ok(service.groupSendTaskDetail(UserContext.orgId(), id));
    }

    @PostMapping("/group-send/tasks/{id}/sync")
    public Result<Map<String, Object>> syncTask(@PathVariable Long id) {
        requireAccess();
        return Result.ok(service.syncGroupSendTask(UserContext.orgId(), id));
    }

    @PostMapping("/group-send/tasks/sync")
    public Result<Map<String, Object>> syncTasks() {
        requireAccess();
        return Result.ok(service.syncAllGroupSendTasks(UserContext.orgId()));
    }

    @PostMapping("/group-send/tasks/{id}/remind")
    public Result<Map<String, Object>> remind(@PathVariable Long id) {
        requireAccess();
        return Result.ok(service.remindGroupSendTask(UserContext.orgId(), id));
    }

    private void requireAccess() {
        scopeService.requireNotTeacher();
    }

    private void requireManager() {
        if (!scopeService.canManageWecom()) {
            throw new BizException(403, "仅校长、平台管理员可维护客户联系配置");
        }
    }

    private String callbackUrlFor(Long orgId) {
        String base = publicBaseUrl == null ? "" : publicBaseUrl.trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        if ("PROVIDER".equals(service.accessMode(orgId))) {
            // 服务商代管：客户联系事件走现有服务商指令回调
            return base + "/api/wecom/provider/command-callback";
        }
        return base + "/api/wecom/customer-callback/" + orgId;
    }
}
