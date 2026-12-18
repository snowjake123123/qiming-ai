package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qiming.ai.ai.AiGateway;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.SysScript;
import com.qiming.ai.mapper.SysScriptMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 销售话术库：按场景沉淀、AI 生成、使用计数与场景推荐
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ScriptService {

    public static final Map<String, String> CATEGORIES = new LinkedHashMap<>();
    static {
        CATEGORIES.put("OPENING", "开场破冰");
        CATEGORIES.put("PRICE", "价格异议");
        CATEGORIES.put("EFFECT", "效果顾虑");
        CATEGORIES.put("TIME", "时间顾虑");
        CATEGORIES.put("TRIAL", "试听邀约");
        CATEGORIES.put("RENEWAL", "续费提醒");
        CATEGORIES.put("OBJECTION", "通用异议");
        CATEGORIES.put("FOLLOW", "跟进回访");
    }

    /** 企微 AI 引用话术块：条数、单条长度与整块长度都要收住，避免挤占模型上下文 */
    private static final int AI_BLOCK_MAX_ITEMS = 6;
    private static final int AI_BLOCK_ITEM_CHARS = 120;
    private static final int AI_BLOCK_MAX_CHARS = 700;

    private final SysScriptMapper scriptMapper;
    private final AiGateway gateway;
    private final ObjectMapper objectMapper;

    /** 默认话术：新企业开通话术库后开箱可用，质检发现问题时也能直接推荐 */
    private static final List<String[]> DEFAULT_SCRIPTS = List.of(
            new String[]{"PRICE", "家长说太贵了", "理解您对费用的考虑。我们按孩子现在的水平排了两种课时包，一种轻量先跟上，一种完整覆盖下一阶段，我把两种方案的课时和单价算清楚发您，您对比一下哪种更合适？", "价格,方案对比"},
            new String[]{"PRICE", "家长拿别家比价", "您对比得很仔细，这是应该的。我们和别家最大的差别是每节课后的测评和纠音反馈，孩子哪里没掌握老师当天就会跟进。价格我先按同课时给您对齐，您看先约一次试听感受一下？", "价格,比价"},
            new String[]{"EFFECT", "家长觉得效果不明显", "您说的效果我特别理解。孩子这三次打卡的发音准确率从 72% 提到 86%，我把测评对比整理给您。接下来两周我们会重点补「{薄弱项}」，每周给您一次结果，您看这样是否更放心？", "效果,测评"},
            new String[]{"TIME", "家长说没时间", "理解您平时忙。我们把练习拆成每天 10 分钟，只练孩子最薄弱的两个点，我按周给您排好，您只需要提醒孩子打开就行，周末我再和您同步一次结果。", "时间,计划"},
            new String[]{"TRIAL", "邀约试听", "这周有一节和您孩子同水平的试听课，孩子可以先进班感受一下老师和节奏，不合适也没关系。您看周六上午还是周日下午方便？", "试听,邀约"},
            new String[]{"RENEWAL", "续费提醒", "孩子这个阶段进步很明显，剩下 {剩余课时} 节课我们重点把 {薄弱项} 补齐。续费方案我按原来的班型和老师给您留好了，您方便时我给您说一下衔接安排？", "续费,课时"},
            new String[]{"OBJECTION", "家长说要再考虑", "当然可以，选课是要慎重。我把孩子这阶段的测评结果和下一阶段计划整理成一页发您，您和家人商量时也有个依据，我周三再跟您确认一下？", "异议,考虑"},
            new String[]{"FOLLOW", "课堂后回访", "家长您好，今天孩子上课状态不错，{课堂表现}。课后测评我已经发到家长端了，您陪孩子完成一下，我明天看结果再给您具体建议。", "回访,反馈"},
            new String[]{"OPENING", "首次添加好友开场", "家长您好，我是启明教育的课程顾问，看到您给孩子咨询英语课程。先不推销，我想了解一下孩子现在几年级、学了多久，方便我给您更准确的建议。", "开场,破冰"}
    );

    private void ensureDefaults(Long orgId) {
        Long count = scriptMapper.selectCount(new LambdaQueryWrapper<SysScript>()
                .eq(SysScript::getOrgId, orgId));
        if (count != null && count > 0) {
            return;
        }
        for (String[] item : DEFAULT_SCRIPTS) {
            SysScript script = new SysScript();
            script.setOrgId(orgId);
            script.setCategory(item[0]);
            script.setTitle(item[1]);
            script.setContent(item[2]);
            script.setTags(item[3]);
            script.setUseCount(0);
            script.setEnabled(1);
            script.setCreatedBy(0L);
            script.setCreatedAt(LocalDateTime.now());
            script.setUpdatedAt(LocalDateTime.now());
            try {
                scriptMapper.insert(script);
            } catch (Exception e) {
                log.debug("script default init skipped: {}", e.getMessage());
            }
        }
    }

    public List<Map<String, Object>> list(String category, String keyword) {
        ensureDefaults(UserContext.orgId());
        LambdaQueryWrapper<SysScript> query = new LambdaQueryWrapper<SysScript>()
                .eq(SysScript::getOrgId, UserContext.orgId())
                .orderByDesc(SysScript::getUseCount)
                .orderByDesc(SysScript::getId);
        if (category != null && !category.isBlank()) {
            query.eq(SysScript::getCategory, category.toUpperCase());
        }
        List<SysScript> scripts = scriptMapper.selectList(query.last("limit 200"));
        String key = keyword == null ? "" : keyword.trim().toLowerCase();
        return scripts.stream()
                .filter(script -> key.isEmpty() || contains(script, key))
                .map(this::view)
                .toList();
    }

    private boolean contains(SysScript script, String key) {
        return lower(script.getTitle()).contains(key) || lower(script.getContent()).contains(key)
                || lower(script.getTags()).contains(key);
    }

    private String lower(String value) {
        return value == null ? "" : value.toLowerCase();
    }

    public Map<String, Object> save(Map<String, Object> body) {
        Long id = body.get("id") == null || String.valueOf(body.get("id")).isBlank()
                ? null : Long.valueOf(String.valueOf(body.get("id")));
        SysScript script;
        if (id == null) {
            script = new SysScript();
            script.setOrgId(UserContext.orgId());
            script.setUseCount(0);
            script.setEnabled(1);
            script.setCreatedBy(UserContext.userId());
            script.setCreatedAt(LocalDateTime.now());
        } else {
            script = require(id);
        }
        String title = text(body.get("title"));
        String content = text(body.get("content"));
        if (title.isBlank()) {
            throw new BizException("请填写话术标题");
        }
        if (content.isBlank()) {
            throw new BizException("请填写话术内容");
        }
        script.setTitle(title.length() > 120 ? title.substring(0, 120) : title);
        script.setContent(content);
        script.setCategory(normalizeCategory(text(body.get("category"))));
        script.setTags(text(body.get("tags")));
        script.setScene(text(body.get("scene")));
        if (body.get("enabled") != null) {
            script.setEnabled(Boolean.FALSE.equals(body.get("enabled"))
                    || "0".equals(String.valueOf(body.get("enabled"))) ? 0 : 1);
        }
        script.setUpdatedAt(LocalDateTime.now());
        if (id == null) {
            scriptMapper.insert(script);
        } else {
            scriptMapper.updateById(script);
        }
        return view(script);
    }

    public void delete(Long id) {
        scriptMapper.deleteById(require(id).getId());
    }

    public Map<String, Object> use(Long id) {
        SysScript script = require(id);
        script.setUseCount((script.getUseCount() == null ? 0 : script.getUseCount()) + 1);
        scriptMapper.updateById(script);
        return view(script);
    }

    /**
     * 场景推荐：按分类、关键词与使用次数排序，质检发现问题时可直接选话术跟进
     */
    public List<Map<String, Object>> recommend(String scene, String keyword, Integer limit) {
        ensureDefaults(UserContext.orgId());
        int size = limit == null ? 5 : Math.max(1, Math.min(limit, 20));
        String key = keyword == null ? "" : keyword.trim().toLowerCase();
        String category = normalizeCategory(scene == null ? "" : scene);
        List<SysScript> scripts = scriptMapper.selectList(new LambdaQueryWrapper<SysScript>()
                .eq(SysScript::getOrgId, UserContext.orgId())
                .eq(SysScript::getEnabled, 1)
                .last("limit 200"));
        List<SysScript> matched = new ArrayList<>(scripts.stream()
                .filter(script -> key.isEmpty() || contains(script, key))
                .toList());
        if (matched.isEmpty()) {
            // 风险词不一定出现在话术原文里，匹配不到时回退到同场景话术
            matched = new ArrayList<>(scripts);
        }
        matched.sort(Comparator
                .comparing((SysScript script) -> Objects.equals(script.getCategory(), category) ? 0 : 1)
                .thenComparing(script -> key.isEmpty() ? 0 : (contains(script, key) ? 0 : 1))
                .thenComparing(script -> -(script.getUseCount() == null ? 0 : script.getUseCount())));
        return matched.stream().limit(size).map(this::view).toList();
    }

    /**
     * 企微 AI 自动回复可引用的销售话术块：只取本机构启用话术，按使用热度排序。
     * <p>
     * 只输出场景、标题与话术正文，曝光次数 / 创建人等内部字段不进模型上下文；条数与长度都限额。
     */
    public String aiReplyBlock(Long orgId) {
        List<SysScript> scripts = aiReplyScripts(orgId);
        if (scripts.isEmpty()) {
            return "";
        }
        String header = "【销售话术参考】\n";
        StringBuilder sb = new StringBuilder(header);
        for (SysScript script : scripts) {
            String content = script.getContent() == null ? "" : script.getContent().trim();
            if (content.isEmpty()) {
                continue;
            }
            if (content.length() > AI_BLOCK_ITEM_CHARS) {
                content = content.substring(0, AI_BLOCK_ITEM_CHARS) + "…";
            }
            String title = script.getTitle() == null ? "" : script.getTitle().trim();
            if (title.length() > 40) {
                title = title.substring(0, 40);
            }
            String category = CATEGORIES.getOrDefault(script.getCategory(), "通用异议");
            String line = "- " + category + "｜" + title + "：" + content + "\n";
            if (sb.length() + line.length() > AI_BLOCK_MAX_CHARS) {
                break;
            }
            sb.append(line);
        }
        return sb.length() > header.length() ? sb.toString() : "";
    }

    /** 当前机构可用于 AI 引用的话术条数（启用状态），给配置页展示 */
    public long aiReplyCount(Long orgId) {
        Long count = scriptMapper.selectCount(new LambdaQueryWrapper<SysScript>()
                .eq(SysScript::getOrgId, orgId)
                .eq(SysScript::getEnabled, 1));
        return count == null ? 0 : count;
    }

    private List<SysScript> aiReplyScripts(Long orgId) {
        return scriptMapper.selectList(new LambdaQueryWrapper<SysScript>()
                .eq(SysScript::getOrgId, orgId)
                .eq(SysScript::getEnabled, 1)
                .orderByDesc(SysScript::getUseCount)
                .orderByDesc(SysScript::getId)
                .last("limit " + AI_BLOCK_MAX_ITEMS));
    }

    public Map<String, Object> aiGenerate(String category, String topic) {
        String cat = normalizeCategory(category);
        String label = CATEGORIES.getOrDefault(cat, "通用异议");
        String subject = topic == null || topic.isBlank() ? label : topic.trim();
        Map<String, Object> fallback = new LinkedHashMap<>();
        fallback.put("title", subject + " · 推荐话术");
        fallback.put("content", defaultContent(cat, subject));
        fallback.put("tags", label + ",AI生成");
        AiGateway.AiText ai = gateway.chat("script_generate",
                "你是少儿英语培训机构的金牌招生顾问。请针对家长场景写一条可直接发送的微信话术，"
                        + "只输出 JSON，不要代码块。字段：title(12字内标题)、content(120字内话术，口语化、有共情、"
                        + "给出具体下一步，不承诺提分不过度营销)、tags(逗号分隔的2-4个标签)。",
                "【场景】" + label + "\n【家长情况 / 沟通目标】" + subject,
                objectMapper.valueToTree(fallback).toString());
        Map<String, Object> result;
        try {
            result = objectMapper.readValue(ai.content(),
                    new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {
                    });
        } catch (Exception e) {
            result = fallback;
        }
        result.putIfAbsent("title", fallback.get("title"));
        result.putIfAbsent("content", fallback.get("content"));
        result.putIfAbsent("tags", fallback.get("tags"));
        result.put("category", cat);
        result.put("source", ai.source());
        return result;
    }

    private String defaultContent(String category, String subject) {
        return switch (category) {
            case "PRICE" -> "理解您对费用的考虑，我们这周有个更灵活的分期方案，我把两种方案算清楚发您，您对比一下哪种更合适？";
            case "EFFECT" -> "您关心的效果我们一直在记录，孩子最近三次打卡的发音准确率从 72% 提到了 86%，我把对比发给您看看。";
            case "TIME" -> "您平时忙的话，我们把练习拆成每天 10 分钟，我按孩子的薄弱点排一份周计划，您看周三晚上方便先试一次吗？";
            case "TRIAL" -> "这周我们有一节同水平的试听课，孩子可以先进班感受一下，不合适也没关系，您看周六上午还是周日下午方便？";
            case "RENEWAL" -> "孩子这个阶段进步很明显，剩下 4 节课我们会重点把薄弱发音补齐，续费方案我整理好了，您方便时我给您说一下？";
            case "OPENING" -> "家长您好，我是孩子的课程顾问，先跟您同步一下孩子这周的学习情况，也听听您的想法。";
            default -> "收到您的顾虑，我先记下来。关于「" + subject + "」，我这边整理一份具体的解决建议，今天晚些时候发您，您看可以吗？";
        };
    }

    public List<Map<String, Object>> categories() {
        return CATEGORIES.entrySet().stream().map(entry -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("code", entry.getKey());
            item.put("name", entry.getValue());
            return item;
        }).toList();
    }

    private Map<String, Object> view(SysScript script) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", script.getId());
        view.put("category", script.getCategory());
        view.put("categoryName", CATEGORIES.getOrDefault(script.getCategory(), "其他"));
        view.put("title", script.getTitle());
        view.put("content", script.getContent());
        view.put("tags", script.getTags());
        view.put("scene", script.getScene());
        view.put("useCount", script.getUseCount() == null ? 0 : script.getUseCount());
        view.put("enabled", script.getEnabled() == null || script.getEnabled() == 1);
        view.put("createdAt", script.getCreatedAt());
        view.put("updatedAt", script.getUpdatedAt());
        return view;
    }

    private SysScript require(Long id) {
        SysScript script = scriptMapper.selectById(id);
        if (script == null || !Objects.equals(script.getOrgId(), UserContext.orgId())) {
            throw new BizException("话术不存在");
        }
        return script;
    }

    private String normalizeCategory(String value) {
        String code = value == null ? "" : value.trim().toUpperCase();
        return CATEGORIES.containsKey(code) ? code : "OBJECTION";
    }

    private String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }
}
