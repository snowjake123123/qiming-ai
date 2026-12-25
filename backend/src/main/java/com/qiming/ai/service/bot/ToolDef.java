package com.qiming.ai.service.bot;

import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

/**
 * 轻量工具实现：用 lambda 注册，避免为每个工具单独建类
 */
public class ToolDef implements BotTool {

    public interface PreviewFn {
        Map<String, Object> apply(BotContext ctx, Map<String, Object> args);
    }

    private final String name;
    private final String title;
    private final String description;
    private final String schema;
    private final boolean readOnly;
    private final String group;
    private final List<String> defaultRoles;
    private final BiFunction<BotContext, Map<String, Object>, Map<String, Object>> executor;
    private final PreviewFn previewer;

    public ToolDef(String name, String title, String description, String schema, boolean readOnly,
                   String group, List<String> defaultRoles,
                   BiFunction<BotContext, Map<String, Object>, Map<String, Object>> executor) {
        this(name, title, description, schema, readOnly, group, defaultRoles, executor, null);
    }

    public ToolDef(String name, String title, String description, String schema, boolean readOnly,
                   String group, List<String> defaultRoles,
                   BiFunction<BotContext, Map<String, Object>, Map<String, Object>> executor,
                   PreviewFn previewer) {
        this.name = name;
        this.title = title;
        this.description = description;
        this.schema = schema;
        this.readOnly = readOnly;
        this.group = group;
        this.defaultRoles = defaultRoles == null ? List.of() : defaultRoles;
        this.executor = executor;
        this.previewer = previewer;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public String title() {
        return title;
    }

    @Override
    public String description() {
        return description;
    }

    @Override
    public String inputSchemaJson() {
        return schema;
    }

    @Override
    public boolean readOnly() {
        return readOnly;
    }

    @Override
    public String group() {
        return group;
    }

    @Override
    public List<String> defaultRoles() {
        return defaultRoles;
    }

    @Override
    public Map<String, Object> preview(BotContext ctx, Map<String, Object> args) {
        if (previewer == null) {
            return BotTool.super.preview(ctx, args);
        }
        return previewer.apply(ctx, args);
    }

    @Override
    public Map<String, Object> execute(BotContext ctx, Map<String, Object> args) {
        return executor.apply(ctx, args);
    }
}
