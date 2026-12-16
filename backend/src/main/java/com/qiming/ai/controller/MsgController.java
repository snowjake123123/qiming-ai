package com.qiming.ai.controller;

import com.qiming.ai.common.BizException;
import com.qiming.ai.common.RequireAction;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.service.MessageService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 消息触达：渠道配置、模板、发送日志、重发、短信回执与站内信。
 *
 * <p>回执接口 /api/msg/receipt/sms 由阿里云状态报告回调，无登录态，只按 provider_msg_id 更新状态；
 * 配置接口只回显掩码，密钥字段只写不读。站内信所有角色都可读自己的记录。</p>
 */
@Slf4j
@RestController
@RequestMapping("/api/msg")
@RequiredArgsConstructor
public class MsgController {

    private final MessageService messageService;
    private final com.qiming.ai.service.WorkbenchSummaryService summaryService;

    @GetMapping("/config")
    public Result<Map<String, Object>> config() {
        requireManager();
        return Result.ok(messageService.configView(UserContext.orgId()));
    }

    @PutMapping("/config")
    @RequireAction("setting.edit")
    public Result<Map<String, Object>> saveConfig(@RequestBody Map<String, Object> body) {
        requireManager();
        return Result.ok(messageService.saveConfig(UserContext.orgId(), UserContext.userId(), body));
    }

    @GetMapping("/templates")
    public Result<List<Map<String, Object>>> templates() {
        requireManager();
        return Result.ok(messageService.templates(UserContext.orgId()));
    }

    @PutMapping("/templates/{id}")
    @RequireAction("setting.edit")
    public Result<Map<String, Object>> updateTemplate(@PathVariable Long id,
                                                      @RequestBody Map<String, Object> body) {
        requireManager();
        return Result.ok(messageService.updateTemplate(UserContext.orgId(), id, body));
    }

    /**
     * 发送记录：校长 / 财务 / 平台管理员看全机构；顾问、老师按数据范围只能看自己触发的记录
     * （前端对非管理员不展示该视图，接口层同样收窄，避免直接调接口越权）。
     */
    @GetMapping("/logs")
    public Result<Map<String, Object>> logs(@RequestParam(required = false) String templateCode,
                                            @RequestParam(required = false) String channel,
                                            @RequestParam(required = false) String status,
                                            @RequestParam(required = false) String from,
                                            @RequestParam(required = false) String to,
                                            @RequestParam(required = false) String keyword,
                                            @RequestParam(required = false) Integer page,
                                            @RequestParam(required = false) Integer size) {
        String role = UserContext.get().role();
        if ("PARENT".equals(role)) {
            throw new BizException(403, "家长账号不能查看发送记录");
        }
        Long senderId = isMessageManager(role) ? null : UserContext.userId();
        return Result.ok(messageService.logs(UserContext.orgId(), senderId, templateCode, channel, status,
                from, to, keyword, page, size));
    }

    /** 重发：新增记录，不覆盖原失败记录 */
    @PostMapping("/logs/{id}/resend")
    @RequireAction("permission.edit")
    public Result<Map<String, Object>> resend(@PathVariable Long id) {
        requireManager();
        return Result.ok(messageService.resend(UserContext.orgId(), id));
    }

    /** 内部 / 测试发送入口，业务代码请走 MessageService.sendByBiz */
    @PostMapping("/send")
    @RequireAction("permission.edit")
    public Result<Map<String, Object>> send(@RequestBody Map<String, Object> body) {
        requireManager();
        String code = body == null ? null : text(body.get("templateCode"));
        if (code == null || code.isBlank()) {
            throw new BizException(400, "请填写 templateCode");
        }
        MessageService.SendRequest request = new MessageService.SendRequest(
                UserContext.orgId(), code,
                body.get("receiverType") == null ? "PARENT" : text(body.get("receiverType")),
                longOf(body.get("receiverId")),
                text(body.get("phone")), text(body.get("openid")),
                body.get("refType") == null ? "TEST" : text(body.get("refType")),
                longOf(body.get("refId")),
                variables(body.get("variables")));
        return Result.ok(messageService.send(request, Boolean.TRUE.equals(body.get("force"))));
    }

    @GetMapping("/alerts")
    public Result<List<Map<String, Object>>> alerts() {
        requireManager();
        return Result.ok(messageService.alerts(UserContext.orgId()));
    }

    /**
     * 阿里云短信状态报告回调：无登录态，幂等更新 SENT → DELIVERED / FAILED
     */
    @PostMapping("/receipt/sms")
    public Map<String, Object> smsReceipt(@RequestBody(required = false) Map<String, Object> body) {
        try {
            Map<String, Object> result = messageService.smsReceipt(body);
            result.put("code", 0);
            result.put("message", "ok");
            return result;
        } catch (Exception e) {
            log.warn("sms receipt failed: {}", e.getMessage());
            return Map.of("code", 1, "message", "receipt failed");
        }
    }

    /** 站内信：家长按孩子、员工按本人；只读自己的记录 */
    @GetMapping("/inbox")
    public Result<Map<String, Object>> inbox(@RequestParam(required = false) Long studentId,
                                             @RequestParam(required = false) Integer page,
                                             @RequestParam(required = false) Integer size) {
        String role = UserContext.get().role();
        if ("PARENT".equals(role)) {
            return Result.ok(messageService.inbox(UserContext.orgId(), MessageService.RECEIVER_PARENT,
                    studentId, page, size));
        }
        return Result.ok(messageService.inbox(UserContext.orgId(), MessageService.RECEIVER_STAFF,
                UserContext.userId(), page, size));
    }

    @PutMapping("/inbox/{id}/read")
    public Result<Map<String, Object>> read(@PathVariable Long id) {
        messageService.markRead(UserContext.orgId(), UserContext.userId(), id);
        // 已读后立刻失效汇总缓存，消息 badge 与「我的通知」未读数同步减 1
        summaryService.invalidate(UserContext.orgId());
        return Result.ok(Map.of("read", true));
    }

    /** 家长通知开关：交易类不可关闭；未配置任何渠道时 visible=false，前端不展示开关 */
    @GetMapping("/inbox/setting")
    public Result<Map<String, Object>> setting(@RequestParam(required = false) Long studentId) {
        return Result.ok(messageService.parentSetting(UserContext.orgId(), studentId));
    }

    @PutMapping("/inbox/setting")
    public Result<Map<String, Object>> saveSetting(@RequestBody Map<String, Object> body) {
        Long studentId = longOf(body == null ? null : body.get("studentId"));
        boolean enabled = body != null && Boolean.TRUE.equals(body.get("marketingEnabled"));
        return Result.ok(messageService.saveParentSetting(UserContext.orgId(), studentId, enabled));
    }

    /** 手动触发顺延短信与失败重试（运维 / 测试），生产由每分钟任务执行 */
    @PostMapping("/admin/flush")
    public Result<Map<String, Object>> flush() {
        requireManager();
        messageService.flushDue();
        return Result.ok(Map.of("flushed", true));
    }

    private void requireManager() {
        if (!isMessageManager(UserContext.get() == null ? null : UserContext.get().role())) {
            throw new BizException(403, "仅校长、财务或平台管理员可维护消息配置");
        }
    }

    private static boolean isMessageManager(String role) {
        return "BOSS".equals(role) || "PLATFORM_ADMIN".equals(role) || "FINANCE".equals(role);
    }

    private Map<String, String> variables(Object value) {
        Map<String, String> vars = new LinkedHashMap<>();
        if (value instanceof Map<?, ?> map) {
            map.forEach((k, v) -> vars.put(String.valueOf(k), v == null ? "" : String.valueOf(v)));
        }
        return vars;
    }

    private static Long longOf(Object value) {
        if (value instanceof Number n) {
            return n.longValue();
        }
        try {
            return value == null ? null : Long.valueOf(String.valueOf(value).trim());
        } catch (Exception e) {
            return null;
        }
    }

    private static String text(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
