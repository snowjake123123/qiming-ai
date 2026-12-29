package com.qiming.ai.courseware;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qiming.ai.ai.AiGateway;
import com.qiming.ai.common.BizException;
import com.qiming.ai.entity.Courseware;
import com.qiming.ai.entity.CoursewareVersion;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * AI 结构化生成：按知识点生成新页、按难度生成互动练习页、生成讲授备注，以及一键美化。
 * 未配置模型时全部走可用的模板兜底，不阻塞老师使用。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CoursewareAiService {

    private static final List<String> THEMES = List.of("classroom", "forest", "ocean", "sunrise", "ink", "night");

    private final CoursewareService coursewareService;
    private final CoursewareSceneService sceneService;
    private final AiGateway aiGateway;
    private final ObjectMapper objectMapper;

    public Map<String, Object> generate(Long versionId, Map<String, Object> body) {
        CoursewareVersion version = coursewareService.requireEditableVersion(versionId);
        Courseware courseware = coursewareService.requireCourseware(version.getCoursewareId());
        String kind = body == null || body.get("kind") == null ? "page" : String.valueOf(body.get("kind")).trim().toLowerCase();
        int pageNo = intVal(body == null ? null : body.get("pageNo"), 1);
        pageNo = Math.max(1, Math.min(Math.max(1, version.getPageCount() == null ? 1 : version.getPageCount()), pageNo));
        String topic = body == null || body.get("topic") == null ? "" : String.valueOf(body.get("topic")).trim();
        if (topic.length() > 80) {
            topic = topic.substring(0, 80);
        }
        if (topic.isBlank()) {
            topic = courseware.getSubject() == null || courseware.getSubject().isBlank()
                    ? courseware.getTitle() : courseware.getSubject();
        }
        String difficulty = body == null || body.get("difficulty") == null ? "基础" : String.valueOf(body.get("difficulty")).trim();
        String subject = courseware.getSubject() == null ? "" : courseware.getSubject();
        String stage = courseware.getStage() == null ? "" : courseware.getStage();

        return switch (kind) {
            case "exercise" -> generateExercise(version, courseware, pageNo, topic, difficulty, subject, stage);
            case "notes" -> generateNotes(version, courseware, pageNo, topic, subject);
            default -> generatePage(version, courseware, pageNo, topic, difficulty, subject, stage);
        };
    }

    private Map<String, Object> generatePage(CoursewareVersion version, Courseware courseware, int afterPage,
                                             String topic, String difficulty, String subject, String stage) {
        String fallback = "{\"title\":\"" + esc(topic) + " · 知识点梳理\",\"bullets\":["
                + "\"核心概念：用自己的话解释" + esc(topic) + "的关键要点\","
                + "\"课堂示例：结合生活情境或旧知举例说明\","
                + "\"易错提醒：标出学生最容易混淆的一处\","
                + "\"随堂检测：请学生复述并完成一道口头练习\"]}";
        String system = "你是教培机构教研老师，负责根据课件主题生成一页可直接授课的结构化知识点页面。"
                + "只输出 JSON 对象，不要 markdown。结构：{\"title\":\"页面标题（20字内）\",\"bullets\":[\"要点1\",\"要点2\",\"要点3\",\"要点4\"]}。"
                + "要求 3~6 条要点，每条 12~40 字，循序渐进：概念—示例—易错点—练习；不得编造具体教材页码或学生评价。";
        String user = "课件：" + courseware.getTitle() + "\n学科：" + subject + "\n阶段：" + stage
                + "\n主题：" + topic + "\n难度：" + difficulty + "\n请生成一页知识点梳理。";
        AiGateway.AiText text = aiGateway.chat("courseware_generate_page", system, user, fallback, 1200);
        JsonNode root = parseJson(text.content());
        String title = root == null ? "" : root.path("title").asText("").trim();
        List<String> bullets = new ArrayList<>();
        if (root != null && root.path("bullets").isArray()) {
            for (JsonNode n : root.path("bullets")) {
                String b = n.asText("").trim();
                if (!b.isBlank() && bullets.size() < 6) {
                    bullets.add(b.length() > 80 ? b.substring(0, 80) : b);
                }
            }
        }
        if (title.isBlank()) {
            title = topic + " · 知识点梳理";
        }
        if (title.length() > 40) {
            title = title.substring(0, 40);
        }
        if (bullets.isEmpty()) {
            bullets = List.of("核心概念：用自己的话解释" + topic + "的关键要点",
                    "课堂示例：结合生活情境或旧知举例说明",
                    "易错提醒：标出学生最容易混淆的一处",
                    "随堂检测：请学生复述并完成一道口头练习");
        }
        String pageTitle = title;
        CoursewareScene.Page custom = sceneService.nativeTextPage(pageTitle, bullets, pickTheme(courseware));
        Map<String, Object> edit = coursewareService.insertStructuredPage(version.getId(), afterPage, pageTitle, bullets, custom);
        Map<String, Object> out = new LinkedHashMap<>(edit);
        out.put("kind", "page");
        out.put("source", text.source());
        out.put("title", pageTitle);
        out.put("insertedPageNo", afterPage + 1);
        return out;
    }

    private Map<String, Object> generateExercise(CoursewareVersion version, Courseware courseware, int afterPage,
                                                 String topic, String difficulty, String subject, String stage) {
        String fallback = "{\"title\":\"随堂练习 · " + esc(topic) + "\",\"questions\":["
                + "{\"question\":\"关于" + esc(topic) + "，下面哪一项说法最准确？\","
                + "\"options\":[\"用自己的话复述核心要点\",\"只记住关键词即可\",\"与生活情境完全无关\",\"不需要练习巩固\"],\"answer\":0,\"explain\":\"能用自己的话复述并举例，才说明真正理解。\"},"
                + "{\"question\":\"遇到" + esc(topic) + "的易错点时，最好的做法是？\","
                + "\"options\":[\"跳过不管\",\"标记出来并针对性练习\",\"只抄答案\",\"等考试前再看\"],\"answer\":1,\"explain\":\"定位易错点并针对性练习，比重复抄写更有效。\"}]}";
        String system = "你是教培机构教研老师，负责生成课堂互动练习页。只输出 JSON 对象，不要 markdown。"
                + "结构：{\"title\":\"练习页标题（20字内）\",\"questions\":[{\"question\":\"题干（40字内）\",\"options\":[\"选项A\",\"选项B\",\"选项C\",\"选项D\"],\"answer\":正确选项下标(0开始),\"explain\":\"解析（40字内）\"}]}。"
                + "生成 2~3 道单选题，每题 4 个选项，难度符合要求，题干清晰、不超纲、不评价学生。";
        String user = "课件：" + courseware.getTitle() + "\n学科：" + subject + "\n阶段：" + stage
                + "\n主题：" + topic + "\n难度：" + difficulty + "\n请生成课堂练习页。";
        AiGateway.AiText text = aiGateway.chat("courseware_generate_exercise", system, user, fallback, 1800);
        JsonNode root = parseJson(text.content());
        String title = root == null ? "" : root.path("title").asText("").trim();
        if (title.isBlank()) {
            title = "随堂练习 · " + topic;
        }
        if (title.length() > 40) {
            title = title.substring(0, 40);
        }
        List<Map<String, Object>> questions = new ArrayList<>();
        if (root != null && root.path("questions").isArray()) {
            for (JsonNode q : root.path("questions")) {
                String question = q.path("question").asText("").trim();
                List<String> options = new ArrayList<>();
                if (q.path("options").isArray()) {
                    for (JsonNode o : q.path("options")) {
                        String s = o.asText("").trim();
                        if (!s.isBlank() && options.size() < 4) {
                            options.add(s.length() > 80 ? s.substring(0, 80) : s);
                        }
                    }
                }
                if (question.isBlank() || options.size() < 2) {
                    continue;
                }
                int answer = Math.max(0, Math.min(options.size() - 1, q.path("answer").asInt(0)));
                String explain = q.path("explain").asText("").trim();
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("question", question.length() > 160 ? question.substring(0, 160) : question);
                item.put("options", options);
                item.put("answer", answer);
                item.put("explain", explain.length() > 160 ? explain.substring(0, 160) : explain);
                questions.add(item);
                if (questions.size() >= 3) {
                    break;
                }
            }
        }
        if (questions.isEmpty()) {
            Map<String, Object> q1 = new LinkedHashMap<>();
            q1.put("question", "关于" + topic + "，下面哪一项说法最准确？");
            q1.put("options", List.of("用自己的话复述核心要点", "只记住关键词即可", "与生活情境完全无关", "不需要练习巩固"));
            q1.put("answer", 0);
            q1.put("explain", "能用自己的话复述并举例，才说明真正理解。");
            questions.add(q1);
        }
        String theme = pickTheme(courseware);
        CoursewareScene.Page page = sceneService.nativeTextPage(title, List.of(), theme);
        // 去掉空白要点，保留标题与装饰，再放入 quiz 元素
        page.layout = "quiz";
        page.elements.removeIf(el -> "text".equals(el.type) && "要点".equals(el.name));
        int z = 5;
        for (int i = 0; i < questions.size(); i++) {
            Map<String, Object> q = questions.get(i);
            CoursewareScene.Element quiz = new CoursewareScene.Element();
            quiz.id = sceneService.newId("el");
            quiz.type = "quiz";
            quiz.name = "课堂练习 " + (i + 1);
            quiz.x = 6;
            quiz.y = 27 + i * 22.5;
            quiz.w = 88;
            quiz.h = 20.5;
            quiz.fontSize = 2.15;
            quiz.question = String.valueOf(q.get("question"));
            @SuppressWarnings("unchecked")
            List<String> options = (List<String>) q.get("options");
            quiz.options = options;
            quiz.answer = (int) q.get("answer");
            quiz.explain = String.valueOf(q.getOrDefault("explain", ""));
            quiz.color = "#1F2D27";
            quiz.z = z++;
            page.elements.add(quiz);
        }
        List<String> placeholderBullets = new ArrayList<>();
        for (Map<String, Object> q : questions) {
            placeholderBullets.add(String.valueOf(q.get("question")));
        }
        Map<String, Object> edit = coursewareService.insertStructuredPage(version.getId(), afterPage, title, placeholderBullets, page);
        Map<String, Object> out = new LinkedHashMap<>(edit);
        out.put("kind", "exercise");
        out.put("source", text.source());
        out.put("title", title);
        out.put("questionCount", questions.size());
        out.put("insertedPageNo", afterPage + 1);
        return out;
    }

    private Map<String, Object> generateNotes(CoursewareVersion version, Courseware courseware, int pageNo,
                                              String topic, String subject) {
        CoursewareScene scene = coursewareService.sceneForVersion(version);
        CoursewareScene.Page page = scene.pageAt(pageNo);
        String pageText = sceneService.pageText(page);
        String fallback = "【课堂导入】先用 1 分钟回顾上节内容，引出本页主题「" + topic + "」。\n"
                + "【讲解节奏】先请学生观察页面，再提问：你看到了什么、想到了什么？根据回答补充关键点。\n"
                + "【互动提醒】留 1-2 分钟同伴互说，抽查 2-3 名学生并给出具体表扬。\n"
                + "【小结过渡】用一句话总结本页重点，再自然过渡到下一页。";
        String system = "你是教培机构教研老师，负责为单页课件写授课备注。只输出 JSON 对象，不要 markdown。"
                + "结构：{\"notes\":\"讲授备注\"}。备注 150~350 字，包含导入话术、讲解节奏、互动提问、小结过渡；"
                + "语言口语化、可直接照着讲，不编造教材页码，不评价学生，不承诺提分。";
        String user = "课件：" + courseware.getTitle() + "\n学科：" + subject
                + "\n第 " + pageNo + " 页主题：" + topic + "\n本页内容：" + (pageText.isBlank() ? "（无文本，以页面图片为主）" : pageText)
                + "\n请写这一页的讲授备注。";
        AiGateway.AiText text = aiGateway.chat("courseware_generate_notes", system, user, fallback, 1200);
        JsonNode root = parseJson(text.content());
        String notes = root == null ? "" : root.path("notes").asText("").trim();
        if (notes.isBlank()) {
            notes = fallback;
        }
        if (notes.length() > 1200) {
            notes = notes.substring(0, 1200);
        }
        CoursewareService.VersionContent content = coursewareService.contentForVersion(version);
        Map<String, String> nextNotes = new LinkedHashMap<>(content.notes() == null ? Map.of() : content.notes());
        String old = nextNotes.getOrDefault(String.valueOf(pageNo), "");
        nextNotes.put(String.valueOf(pageNo), old.isBlank() ? notes : old + "\n" + notes);
        CoursewareService.VersionContent patch = new CoursewareService.VersionContent();
        patch.notes = nextNotes;
        coursewareService.updateContent(version.getId(), patch);
        Map<String, Object> edit = coursewareService.editData(version.getId());
        Map<String, Object> out = new LinkedHashMap<>(edit);
        out.put("kind", "notes");
        out.put("source", text.source());
        out.put("notes", notes);
        out.put("pageNo", pageNo);
        return out;
    }

    /**
     * 一键美化：统一主题配色、标题层级与装饰色。只调整当前派生版本，不影响基线。
     */
    public Map<String, Object> beautify(Long versionId, Map<String, Object> body) {
        CoursewareVersion version = coursewareService.requireEditableVersion(versionId);
        CoursewareScene scene = coursewareService.sceneForVersion(version);
        String requestedTheme = body == null || body.get("theme") == null ? "" : String.valueOf(body.get("theme")).trim();
        Integer onlyPage = body == null || body.get("pageNo") == null ? null : intObj(body.get("pageNo"));
        String theme = THEMES.contains(requestedTheme) ? requestedTheme
                : (requestedTheme.isBlank() ? nextTheme(scene.theme) : scene.theme);
        String[] palette = palette(theme);
        for (int i = 0; i < scene.pages.size(); i++) {
            if (onlyPage != null && onlyPage != i + 1) {
                continue;
            }
            CoursewareScene.Page page = scene.pages.get(i);
            boolean rasterBg = page.background != null && "image".equals(page.background.type);
            if (!rasterBg) {
                page.background.type = "gradient";
                page.background.color = palette[0];
                page.background.color2 = palette[1];
                page.background.angle = "135";
            }
            for (CoursewareScene.Element el : page.elements) {
                if (el == null || !el.visible) {
                    continue;
                }
                if ("text".equals(el.type)) {
                    boolean isTitle = el.fontSize >= 3.8 || (el.name != null && el.name.contains("标题"));
                    if (isTitle) {
                        el.color = palette[3];
                        el.bold = true;
                        if (el.fontSize < 4.2) {
                            el.fontSize = 4.6;
                        }
                    } else if (!rasterBg) {
                        el.color = el.bg == null || el.bg.isBlank() ? palette[4] : "#FFFFFF";
                    } else if (el.bg != null && !el.bg.isBlank()) {
                        el.bg = palette[2];
                        el.color = "#FFFFFF";
                    }
                    if (!rasterBg && el.lineHeight < 1.35) {
                        el.lineHeight = 1.5;
                    }
                } else if ("shape".equals(el.type) || "highlight".equals(el.type)) {
                    if (!rasterBg || "highlight".equals(el.type)) {
                        if ("shape".equals(el.type) && el.fill != null && !el.fill.isBlank()) {
                            el.fill = palette[2];
                        }
                    }
                } else if ("quiz".equals(el.type)) {
                    el.color = "#1F2D27";
                }
            }
        }
        scene.theme = theme;
        CoursewareService.VersionContent patch = new CoursewareService.VersionContent();
        patch.scene = scene;
        coursewareService.updateContent(version.getId(), patch);
        Map<String, Object> edit = coursewareService.editData(version.getId());
        Map<String, Object> out = new LinkedHashMap<>(edit);
        out.put("theme", theme);
        return out;
    }

    private String pickTheme(Courseware courseware) {
        String key = (courseware.getSubject() == null ? "" : courseware.getSubject())
                + (courseware.getTitle() == null ? "" : courseware.getTitle());
        if (key.contains("英语") || key.contains("English")) {
            return "ocean";
        }
        if (key.contains("语文") || key.contains("阅读") || key.contains("古诗")) {
            return "ink";
        }
        if (key.contains("数学") || key.contains("物理") || key.contains("化学")) {
            return "forest";
        }
        return "classroom";
    }

    private String nextTheme(String current) {
        int idx = THEMES.indexOf(current == null ? "" : current);
        return THEMES.get((idx + 1) % THEMES.size());
    }

    private String[] palette(String theme) {
        return switch (theme == null ? "" : theme) {
            case "forest" -> new String[]{"#F1F7F2", "#DDEBE1", "#2C6E5A", "#1F3A2E", "#33463C"};
            case "ink" -> new String[]{"#F5F3EE", "#E8E2D6", "#9A3F2B", "#2A2520", "#4A423A"};
            case "ocean" -> new String[]{"#F0F7FB", "#DCEBF5", "#2563EB", "#12304A", "#33506A"};
            case "sunrise" -> new String[]{"#FFF8EC", "#FDEBD0", "#D97706", "#4A2E12", "#5C4632"};
            case "night" -> new String[]{"#141D24", "#1E2C36", "#5EEAD4", "#F2F7F4", "#CBD9D3"};
            default -> new String[]{"#F7F5EE", "#E8F0EC", "#2C6E5A", "#1F2D27", "#33413B"};
        };
    }

    private JsonNode parseJson(String content) {
        if (content == null || content.isBlank()) {
            return null;
        }
        String text = content.trim();
        if (text.startsWith("```")) {
            text = text.replaceAll("^```[a-zA-Z]*\\s*", "").replaceAll("\\s*```$", "");
        }
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return null;
        }
        try {
            return objectMapper.readTree(text.substring(start, end + 1));
        } catch (Exception e) {
            return null;
        }
    }

    private String esc(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ");
    }

    private int intVal(Object value, int fallback) {
        Integer v = intObj(value);
        return v == null ? fallback : v;
    }

    private Integer intObj(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return Integer.valueOf(String.valueOf(value).trim());
        } catch (Exception e) {
            return null;
        }
    }
}
