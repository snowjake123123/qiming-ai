package com.qiming.ai.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.service.bot.BotContext;
import com.qiming.ai.service.bot.BotReadTools;
import com.qiming.ai.service.bot.BotTool;
import com.qiming.ai.service.bot.BotWriteTools;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 工具注册表：统一提供工具定义、角色默认权限与执行入口
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WecomAiBotToolRegistry {

    private final BotReadTools readTools;
    private final BotWriteTools writeTools;
    private final PermissionService permissionService;
    private final ObjectMapper objectMapper;

    private volatile Map<String, BotTool> cache;

    private Map<String, BotTool> tools() {
        if (cache == null) {
            synchronized (this) {
                if (cache == null) {
                    Map<String, BotTool> map = new LinkedHashMap<>();
                    for (BotTool tool : readTools.tools()) {
                        map.put(tool.name(), tool);
                    }
                    for (BotTool tool : writeTools.tools()) {
                        map.put(tool.name(), tool);
                    }
                    cache = map;
                }
            }
        }
        return cache;
    }

    public List<BotTool> all() {
        return new ArrayList<>(tools().values());
    }

    public BotTool find(String name) {
        return name == null ? null : tools().get(name);
    }

    public boolean isWrite(String name) {
        BotTool tool = find(name);
        return tool != null && !tool.readOnly();
    }

    /** 管理端权限矩阵展示用：工具目录 + 默认角色 */
    public List<Map<String, Object>> catalog() {
        List<Map<String, Object>> list = new ArrayList<>();
        for (BotTool tool : tools().values()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", tool.name());
            item.put("title", tool.title());
            item.put("description", tool.description());
            item.put("readOnly", tool.readOnly());
            item.put("group", tool.group());
            item.put("defaultRoles", tool.defaultRoles());
            list.add(item);
        }
        return list;
    }

    /** 内置角色默认可用工具 */
    public List<String> defaultToolsForRole(Long orgId, String role) {
        if (role == null || role.isBlank()) {
            return List.of();
        }
        if ("BOSS".equals(role) || "PLATFORM_ADMIN".equals(role)) {
            return all().stream().map(BotTool::name).toList();
        }
        boolean builtin = List.of("SALES", "TEACHER", "FINANCE").contains(role);
        if (builtin) {
            return all().stream()
                    .filter(t -> t.defaultRoles().isEmpty() || t.defaultRoles().contains(role))
                    .map(BotTool::name)
                    .toList();
        }
        // 自定义角色：按菜单权限推导默认工具，管理员仍可在矩阵中逐项调整
        Set<String> names = new LinkedHashSet<>(List.of(
                "get_my_workbench", "search_knowledge", "office_assist", "create_todo"));
        if (permissionService.hasMenu(orgId, role, "/pc/leads")) {
            names.addAll(List.of("query_leads", "get_lead_detail", "add_lead_followup", "create_lead"));
        }
        if (permissionService.hasMenu(orgId, role, "/pc/students")) {
            names.addAll(List.of("query_students", "get_student_detail", "push_reminder"));
        }
        if (permissionService.hasMenu(orgId, role, "/pc/classes")) {
            names.add("get_schedule");
        }
        if (permissionService.hasMenu(orgId, role, "/pc/wecom")) {
            names.addAll(List.of("get_wecom_inbox", "get_conversation_summary"));
        }
        if (permissionService.hasMenu(orgId, role, "/pc/quality")) {
            names.addAll(List.of("get_quality_summary", "create_quality_todo"));
        }
        if (permissionService.hasMenu(orgId, role, "/pc/outreach")) {
            names.addAll(List.of("get_outreach_summary", "get_dormant_leads", "create_outreach_draft"));
        }
        if (permissionService.hasMenu(orgId, role, "/pc/reports")) {
            names.addAll(List.of("get_dashboard_overview", "get_report"));
        }
        if (permissionService.hasMenu(orgId, role, "/pc/trials")) {
            names.add("book_trial");
        }
        if (permissionService.hasMenu(orgId, role, "/pc/renewals")) {
            names.add("get_renewal_risks");
        }
        return names.stream().filter(n -> tools().containsKey(n)).toList();
    }

    /**
     * 当前角色最终可用工具：机构配置了矩阵就按矩阵，未配置用默认矩阵
     */
    public Set<String> allowedTools(Long orgId, String role, String toolPermissionsJson) {
        Map<String, Object> parsed = parseMap(toolPermissionsJson);
        Object rolesObj = parsed.get("roles");
        if (rolesObj instanceof Map<?, ?> roles && roles.get(role) instanceof List<?> list) {
            Set<String> allowed = new LinkedHashSet<>();
            for (Object item : list) {
                String name = String.valueOf(item);
                if (tools().containsKey(name)) {
                    allowed.add(name);
                }
            }
            return allowed;
        }
        return new LinkedHashSet<>(defaultToolsForRole(orgId, role));
    }

    public Map<String, Object> execute(String name, BotContext ctx, Map<String, Object> args) {
        BotTool tool = find(name);
        if (tool == null) {
            throw new BizException(400, "未知工具：" + name);
        }
        try {
            Map<String, Object> result = tool.execute(ctx, args == null ? Map.of() : args);
            return result == null ? new LinkedHashMap<>() : result;
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            log.warn("bot tool {} failed: {}", name, e.getMessage());
            throw new BizException(500, "工具执行失败：" + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
        }
    }

    public Map<String, Object> preview(String name, BotContext ctx, Map<String, Object> args) {
        BotTool tool = find(name);
        if (tool == null) {
            throw new BizException(400, "未知工具：" + name);
        }
        return tool.preview(ctx, args == null ? Map.of() : args);
    }

    private Map<String, Object> parseMap(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<Map<String, Object>>() {
            });
        } catch (Exception e) {
            return Map.of();
        }
    }
}
