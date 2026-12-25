package com.qiming.ai.service.bot;

import java.util.List;
import java.util.Map;

/**
 * 企微 AI 助理工具定义：只读工具直接返回数据，写工具先 preview 生成确认卡参数，确认后再 execute 落库。
 */
public interface BotTool {

    String name();

    String title();

    String description();

    String inputSchemaJson();

    boolean readOnly();

    String group();

    /** 默认开放给哪些内置角色；空表示所有内部角色 */
    List<String> defaultRoles();

    /** 写工具：校验并生成确认卡摘要与规范化参数；返回 title / previewText / payload */
    default Map<String, Object> preview(BotContext ctx, Map<String, Object> args) {
        throw new UnsupportedOperationException("只读工具不需要确认卡");
    }

    Map<String, Object> execute(BotContext ctx, Map<String, Object> args);
}
