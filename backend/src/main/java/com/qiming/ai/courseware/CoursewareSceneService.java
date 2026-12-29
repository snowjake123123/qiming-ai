package com.qiming.ai.courseware;

import com.qiming.ai.common.BizException;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * 场景 v2 的迁移、清洗与对比。所有写入数据库的 scene 都必须经过 {@link #sanitize}，
 * 避免前端传入越界坐标、外链地址或超长文本。
 */
@Service
public class CoursewareSceneService {

    private static final Set<String> ELEMENT_TYPES = Set.of(
            "text", "image", "shape", "line", "highlight", "mask", "audio", "video", "quiz");
    private static final Set<String> SHAPES = Set.of(
            "rect", "roundRect", "ellipse", "triangle", "diamond", "arrow", "star", "bubble", "hexagon", "line");
    private static final Set<String> ALIGNS = Set.of("left", "center", "right");
    private static final Set<String> VALIGNS = Set.of("top", "middle", "bottom");
    private static final Set<String> BG_TYPES = Set.of("image", "color", "gradient");
    private static final Set<String> FITS = Set.of("contain", "cover", "fill");

    public CoursewareScene emptyScene(int pageCount) {
        CoursewareScene scene = new CoursewareScene();
        int count = Math.max(1, Math.min(pageCount, CoursewareScene.MAX_PAGES));
        for (int i = 0; i < count; i++) {
            scene.pages.add(imagePage());
        }
        return scene;
    }

    public CoursewareScene.Page imagePage() {
        CoursewareScene.Page page = new CoursewareScene.Page();
        page.id = newId("pg");
        page.layout = "image";
        page.background.type = "image";
        return page;
    }

    public CoursewareScene fromLegacy(int pageCount, Map<String, List<CoursewareService.PageOverlay>> overlays) {
        CoursewareScene scene = emptyScene(pageCount);
        if (overlays == null || overlays.isEmpty()) {
            return scene;
        }
        for (Map.Entry<String, List<CoursewareService.PageOverlay>> entry : overlays.entrySet()) {
            int no;
            try {
                no = Integer.parseInt(entry.getKey());
            } catch (Exception e) {
                continue;
            }
            if (no < 1 || no > scene.pages.size() || entry.getValue() == null) {
                continue;
            }
            CoursewareScene.Page page = scene.pages.get(no - 1);
            int z = 1;
            for (CoursewareService.PageOverlay ov : entry.getValue()) {
                if (ov == null || ov.text() == null || ov.text().isBlank()) {
                    continue;
                }
                CoursewareScene.Element el = new CoursewareScene.Element();
                el.id = ov.id() == null || ov.id().isBlank() ? newId("el") : ov.id();
                el.type = "text";
                el.name = "文字贴片";
                el.text = ov.text();
                el.x = ov.x() == null ? 10 : ov.x();
                el.y = ov.y() == null ? 50 : ov.y();
                el.w = ov.w() == null ? 40 : ov.w();
                el.h = Math.max(4, (ov.fontSize() == null ? 2.8 : ov.fontSize()) * 2.4);
                el.fontSize = ov.fontSize() == null ? 2.8 : ov.fontSize();
                el.color = "#" + (ov.color() == null || ov.color().isBlank() ? "FFFFFF" : ov.color());
                el.bg = ov.bg() == null || ov.bg().isBlank() ? "" : "#" + ov.bg();
                el.bold = Boolean.TRUE.equals(ov.bold());
                el.z = z++;
                page.elements.add(el);
            }
        }
        return sanitize(scene, scene.pages.size());
    }

    public CoursewareScene ensureScene(CoursewareScene scene, int pageCount,
                                       Map<String, List<CoursewareService.PageOverlay>> legacyOverlays) {
        int count = Math.max(1, Math.min(pageCount, CoursewareScene.MAX_PAGES));
        if (scene == null || scene.pages == null || scene.pages.isEmpty()) {
            return fromLegacy(count, legacyOverlays);
        }
        while (scene.pages.size() < count) {
            scene.pages.add(imagePage());
        }
        if (scene.pages.size() > count) {
            scene.pages = new ArrayList<>(scene.pages.subList(0, count));
        }
        return sanitize(scene, count);
    }

    public CoursewareScene sanitize(CoursewareScene input, int pageCount) {
        CoursewareScene scene = new CoursewareScene();
        scene.schemaVersion = CoursewareScene.SCHEMA_VERSION;
        scene.width = clamp(input == null ? 1280 : input.width, 320, 4096, 1280);
        scene.height = clamp(input == null ? 720 : input.height, 180, 4096, 720);
        scene.theme = input == null || input.theme == null ? "classroom" : trim(input.theme, 40);
        if (scene.theme.isEmpty()) {
            scene.theme = "classroom";
        }
        int count = Math.max(1, Math.min(pageCount, CoursewareScene.MAX_PAGES));
        List<CoursewareScene.Page> source = input == null || input.pages == null ? List.of() : input.pages;
        for (int i = 0; i < count; i++) {
            CoursewareScene.Page page = i < source.size() && source.get(i) != null ? source.get(i) : imagePage();
            scene.pages.add(sanitizePage(page));
        }
        return scene;
    }

    private CoursewareScene.Page sanitizePage(CoursewareScene.Page raw) {
        CoursewareScene.Page page = new CoursewareScene.Page();
        page.id = raw.id == null || raw.id.isBlank() ? newId("pg") : trim(raw.id, 40);
        page.layout = raw.layout == null || raw.layout.isBlank() ? "image" : trim(raw.layout, 30);
        page.background = sanitizeBackground(raw.background);
        List<CoursewareScene.Element> elements = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        if (raw.elements != null) {
            int fallbackZ = 1;
            for (CoursewareScene.Element src : raw.elements) {
                if (src == null || elements.size() >= CoursewareScene.MAX_ELEMENTS_PER_PAGE) {
                    continue;
                }
                CoursewareScene.Element el = sanitizeElement(src, fallbackZ++);
                if (el == null) {
                    continue;
                }
                while (!ids.add(el.id)) {
                    el.id = newId("el");
                }
                elements.add(el);
            }
        }
        elements.sort((a, b) -> Integer.compare(a.z, b.z));
        page.elements = elements;
        return page;
    }

    private CoursewareScene.Background sanitizeBackground(CoursewareScene.Background raw) {
        CoursewareScene.Background bg = new CoursewareScene.Background();
        if (raw == null) {
            bg.type = "image";
            return bg;
        }
        bg.type = raw.type != null && BG_TYPES.contains(raw.type) ? raw.type : "image";
        bg.color = hex(raw.color, "#F7F5EE");
        bg.color2 = hex(raw.color2, "#E8F0EC");
        bg.angle = String.valueOf((int) clamp(parseDouble(raw.angle, 135), -360, 360, 135));
        return bg;
    }

    private CoursewareScene.Element sanitizeElement(CoursewareScene.Element src, int fallbackZ) {
        String type = src.type == null ? "text" : src.type.trim().toLowerCase();
        if (!ELEMENT_TYPES.contains(type)) {
            return null;
        }
        CoursewareScene.Element el = new CoursewareScene.Element();
        el.id = src.id == null || src.id.isBlank() ? newId("el") : trim(src.id, 40);
        el.type = type;
        el.name = trim(src.name, 60);
        el.x = clamp(src.x, 0, 100, 10);
        el.y = clamp(src.y, 0, 100, 10);
        el.w = clamp(src.w, 1, 100, 20);
        el.h = clamp(src.h, 1, 100, 8);
        if (el.x + el.w > 100) {
            el.w = Math.max(1, 100 - el.x);
        }
        if (el.y + el.h > 100) {
            el.h = Math.max(1, 100 - el.y);
        }
        el.rotate = clamp(src.rotate, -360, 360, 0);
        el.opacity = clamp(src.opacity, 0, 1, 1);
        el.z = src.z == 0 ? fallbackZ : src.z;
        el.locked = src.locked;
        el.visible = src.visible;

        el.text = trim(src.text, 2000);
        el.fontSize = clamp(src.fontSize, 0.8, 24, 3.2);
        el.color = hex(src.color, "#1F2D27");
        el.bg = src.bg == null || src.bg.isBlank() ? "" : hex(src.bg, "");
        el.bold = src.bold;
        el.italic = src.italic;
        el.underline = src.underline;
        el.align = ALIGNS.contains(src.align) ? src.align : "left";
        el.valign = VALIGNS.contains(src.valign) ? src.valign : "top";
        el.lineHeight = clamp(src.lineHeight, 0.8, 3.0, 1.35);
        el.fontFamily = trim(src.fontFamily, 40);
        el.shadow = src.shadow;

        el.shape = SHAPES.contains(src.shape) ? src.shape : "rect";
        el.fill = src.fill == null || src.fill.isBlank() ? "" : hex(src.fill, "#2C6E5A");
        el.stroke = src.stroke == null || src.stroke.isBlank() ? "" : hex(src.stroke, "");
        el.strokeWidth = clamp(src.strokeWidth, 0, 40, 0);
        el.radius = clamp(src.radius, 0, 50, 0);

        el.assetId = sanitizeAssetId(src.assetId);
        el.mediaRef = sanitizeMediaRef(src.mediaRef);
        // 不接受任意外链，统一通过受控素材 / 版本媒体接口读取
        el.src = null;
        el.fit = FITS.contains(src.fit) ? src.fit : "contain";
        el.mime = trim(src.mime, 80);
        el.label = trim(src.label, 120);

        el.question = trim(src.question, 500);
        el.explain = trim(src.explain, 500);
        el.multiple = src.multiple;
        el.options = new ArrayList<>();
        if (src.options != null) {
            for (String opt : src.options) {
                if (el.options.size() >= 8) {
                    break;
                }
                el.options.add(trim(opt, 160));
            }
        }
        if (el.options.isEmpty() && "quiz".equals(type)) {
            el.options = new ArrayList<>(List.of("选项 A", "选项 B", "选项 C", "选项 D"));
        }
        int maxAnswer = Math.max(0, el.options.size() - 1);
        el.answer = (int) clamp(src.answer, 0, maxAnswer, 0);
        if ("audio".equals(type) || "video".equals(type)) {
            if (el.h < 4) {
                el.h = "audio".equals(type) ? 8 : 28;
            }
        }
        if ("quiz".equals(type)) {
            el.fontSize = clamp(el.fontSize, 1.4, 6, 2.4);
        }
        return el;
    }

    private String sanitizeAssetId(String value) {
        if (value == null) {
            return null;
        }
        String v = value.trim();
        return v.matches("\\d{1,18}") ? v : null;
    }

    private String sanitizeMediaRef(String value) {
        if (value == null) {
            return null;
        }
        String v = value.trim();
        return v.matches("[A-Za-z0-9._-]{1,160}") && !v.contains("..") ? v : null;
    }

    public CoursewareScene.Page nativeTextPage(String title, List<String> bullets, String theme) {
        String[] palette = palette(theme);
        CoursewareScene.Page page = new CoursewareScene.Page();
        page.id = newId("pg");
        page.layout = "bullets";
        page.background.type = "gradient";
        page.background.color = palette[0];
        page.background.color2 = palette[1];
        page.background.angle = "135";

        CoursewareScene.Element bar = new CoursewareScene.Element();
        bar.id = newId("el");
        bar.type = "shape";
        bar.name = "装饰条";
        bar.shape = "rect";
        bar.x = 0;
        bar.y = 0;
        bar.w = 1.4;
        bar.h = 100;
        bar.fill = palette[2];
        bar.stroke = "";
        bar.z = 1;
        page.elements.add(bar);

        CoursewareScene.Element head = new CoursewareScene.Element();
        head.id = newId("el");
        head.type = "text";
        head.name = "标题";
        head.x = 8;
        head.y = 10;
        head.w = 84;
        head.h = 12;
        head.text = title == null || title.isBlank() ? "补充内容" : trim(title, 60);
        head.fontSize = 5.2;
        head.bold = true;
        head.color = palette[3];
        head.align = "left";
        head.valign = "middle";
        head.z = 2;
        page.elements.add(head);

        CoursewareScene.Element line = new CoursewareScene.Element();
        line.id = newId("el");
        line.type = "shape";
        line.name = "标题装饰线";
        line.shape = "roundRect";
        line.x = 8;
        line.y = 24;
        line.w = 7;
        line.h = 0.9;
        line.fill = palette[2];
        line.z = 2;
        page.elements.add(line);

        CoursewareScene.Element body = new CoursewareScene.Element();
        body.id = newId("el");
        body.type = "text";
        body.name = "要点";
        body.x = 8;
        body.y = 30;
        body.w = 84;
        body.h = 58;
        body.fontSize = 3.1;
        body.color = palette[4];
        body.lineHeight = 1.75;
        body.z = 2;
        StringBuilder sb = new StringBuilder();
        List<String> items = bullets == null ? List.of() : bullets.stream()
                .filter(Objects::nonNull).map(String::trim).filter(s -> !s.isEmpty()).limit(8).toList();
        if (items.isEmpty()) {
            body.text = "（空白补充页，可继续添加文字、形状、图片或互动练习）";
        } else {
            for (int i = 0; i < items.size(); i++) {
                if (i > 0) {
                    sb.append('\n');
                }
                sb.append(i + 1).append(". ").append(items.get(i));
            }
            body.text = sb.toString();
        }
        page.elements.add(body);
        return page;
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

    public String pageText(CoursewareScene.Page page) {
        if (page == null || page.elements == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (CoursewareScene.Element el : page.elements) {
            if (el == null || !el.visible) {
                continue;
            }
            if ("text".equals(el.type) && el.text != null && !el.text.isBlank()) {
                if (sb.length() > 0) {
                    sb.append(' ');
                }
                sb.append(el.text.trim());
            } else if ("quiz".equals(el.type)) {
                if (sb.length() > 0) {
                    sb.append(' ');
                }
                sb.append(el.question == null ? "" : el.question);
                if (el.options != null) {
                    sb.append(' ').append(String.join(" / ", el.options));
                }
            }
        }
        return sb.toString();
    }

    public Map<String, Object> diff(CoursewareScene baseScene, CoursewareScene mineScene) {
        int baseCount = baseScene == null ? 0 : baseScene.pages.size();
        int mineCount = mineScene == null ? 0 : mineScene.pages.size();
        int max = Math.max(baseCount, mineCount);
        List<Map<String, Object>> pages = new ArrayList<>();
        int addedPages = 0;
        int removedPages = 0;
        int changedPages = 0;
        int addedEls = 0;
        int removedEls = 0;
        int changedEls = 0;
        for (int i = 0; i < max; i++) {
            CoursewareScene.Page a = i < baseCount ? baseScene.pages.get(i) : null;
            CoursewareScene.Page b = i < mineCount ? mineScene.pages.get(i) : null;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("pageNo", i + 1);
            List<String> changes = new ArrayList<>();
            String status;
            if (a == null) {
                status = "added";
                addedPages++;
                changes.add("新增页面（" + (b == null ? 0 : b.elements.size()) + " 个元素）");
            } else if (b == null) {
                status = "removed";
                removedPages++;
                changes.add("删除页面");
            } else {
                diffPage(a, b, changes);
                status = changes.isEmpty() ? "same" : "changed";
                if (!"same".equals(status)) {
                    changedPages++;
                }
            }
            row.put("status", status);
            row.put("changes", changes);
            row.put("basePageNo", a == null ? null : i + 1);
            row.put("minePageNo", b == null ? null : i + 1);
            pages.add(row);
        }
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("basePages", baseCount);
        summary.put("minePages", mineCount);
        summary.put("addedPages", addedPages);
        summary.put("removedPages", removedPages);
        summary.put("changedPages", changedPages);
        summary.put("totalChanges", pages.stream().mapToInt(p -> ((List<?>) p.get("changes")).size()).sum());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("summary", summary);
        out.put("pages", pages);
        return out;
    }

    private void diffPage(CoursewareScene.Page a, CoursewareScene.Page b, List<String> changes) {
        if (!Objects.equals(a.background.type, b.background.type)
                || !Objects.equals(a.background.color, b.background.color)
                || !Objects.equals(a.background.color2, b.background.color2)) {
            changes.add("页面背景变化");
        }
        Map<String, CoursewareScene.Element> am = new LinkedHashMap<>();
        if (a.elements != null) {
            for (CoursewareScene.Element el : a.elements) {
                am.put(el.id, el);
            }
        }
        Map<String, CoursewareScene.Element> bm = new LinkedHashMap<>();
        if (b.elements != null) {
            for (CoursewareScene.Element el : b.elements) {
                bm.put(el.id, el);
            }
        }
        for (Map.Entry<String, CoursewareScene.Element> entry : bm.entrySet()) {
            CoursewareScene.Element old = am.get(entry.getKey());
            CoursewareScene.Element now = entry.getValue();
            if (old == null) {
                changes.add("新增" + typeName(now.type) + "：" + describe(now));
            } else {
                String desc = describeChange(old, now);
                if (desc != null) {
                    changes.add(desc);
                }
            }
        }
        for (Map.Entry<String, CoursewareScene.Element> entry : am.entrySet()) {
            if (!bm.containsKey(entry.getKey())) {
                changes.add("删除" + typeName(entry.getValue().type) + "：" + describe(entry.getValue()));
            }
        }
    }

    private String describeChange(CoursewareScene.Element a, CoursewareScene.Element b) {
        if (!Objects.equals(a.type, b.type)) {
            return "元素类型变化：" + typeName(a.type) + " → " + typeName(b.type);
        }
        if (!Objects.equals(trim(a.text, 2000), trim(b.text, 2000))) {
            return typeName(b.type) + "内容变化：" + shortText(a.text) + " → " + shortText(b.text);
        }
        if (!Objects.equals(a.question, b.question) || !Objects.equals(a.options, b.options)
                || a.answer != b.answer) {
            return "题目变化：" + shortText(b.question);
        }
        if (Math.abs(a.x - b.x) > 0.2 || Math.abs(a.y - b.y) > 0.2
                || Math.abs(a.w - b.w) > 0.2 || Math.abs(a.h - b.h) > 0.2 || Math.abs(a.rotate - b.rotate) > 0.5) {
            return typeName(b.type) + "位置/尺寸调整：" + describe(b);
        }
        if (!Objects.equals(a.color, b.color) || !Objects.equals(a.bg, b.bg) || !Objects.equals(a.fill, b.fill)
                || a.bold != b.bold || a.italic != b.italic || a.underline != b.underline
                || Math.abs(a.fontSize - b.fontSize) > 0.05) {
            return typeName(b.type) + "样式调整：" + describe(b);
        }
        if (!Objects.equals(a.assetId, b.assetId) || !Objects.equals(a.mediaRef, b.mediaRef)) {
            return typeName(b.type) + "素材替换";
        }
        return null;
    }

    private String describe(CoursewareScene.Element el) {
        if ("text".equals(el.type)) {
            return shortText(el.text);
        }
        if ("quiz".equals(el.type)) {
            return shortText(el.question);
        }
        if ("shape".equals(el.type) || "highlight".equals(el.type) || "mask".equals(el.type)) {
            return shapeName(el.shape);
        }
        return el.name == null || el.name.isBlank() ? typeName(el.type) : el.name;
    }

    private String shortText(String text) {
        if (text == null || text.isBlank()) {
            return "（空）";
        }
        String s = text.replaceAll("\\s+", " ").trim();
        return s.length() > 28 ? s.substring(0, 28) + "…" : s;
    }

    private String typeName(String type) {
        return switch (type == null ? "" : type) {
            case "text" -> "文字";
            case "image" -> "图片";
            case "shape" -> "形状";
            case "line" -> "线条";
            case "highlight" -> "高亮";
            case "mask" -> "遮罩";
            case "audio" -> "音频";
            case "video" -> "视频";
            case "quiz" -> "测验";
            default -> "元素";
        };
    }

    private String shapeName(String shape) {
        return switch (shape == null ? "" : shape) {
            case "roundRect" -> "圆角矩形";
            case "ellipse" -> "椭圆";
            case "triangle" -> "三角形";
            case "diamond" -> "菱形";
            case "arrow" -> "箭头";
            case "star" -> "星形";
            case "bubble" -> "气泡";
            case "hexagon" -> "六边形";
            default -> "矩形";
        };
    }

    public String newId(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    }

    public void requireScenePageCount(CoursewareScene scene, int pageCount) {
        if (scene == null || scene.pages == null || scene.pages.size() != pageCount) {
            throw new BizException(409, "页面结构已变化，请刷新课件后再保存");
        }
    }

    public double clamp(double value, double min, double max, double fallback) {
        double v = Double.isNaN(value) || Double.isInfinite(value) ? fallback : value;
        return Math.max(min, Math.min(max, v));
    }

    public String hex(String value, String fallback) {
        if (value == null) {
            return fallback;
        }
        String v = value.trim();
        if (v.startsWith("#")) {
            v = v.substring(1);
        }
        if (v.matches("[0-9a-fA-F]{3}")) {
            v = "" + v.charAt(0) + v.charAt(0) + v.charAt(1) + v.charAt(1) + v.charAt(2) + v.charAt(2);
        }
        return v.matches("[0-9a-fA-F]{6}") ? "#" + v.toUpperCase() : fallback;
    }

    public String trim(String value, int max) {
        if (value == null) {
            return "";
        }
        String s = value.trim();
        return s.length() <= max ? s : s.substring(0, max);
    }

    private double parseDouble(String value, double fallback) {
        try {
            return value == null ? fallback : Double.parseDouble(value.trim());
        } catch (Exception e) {
            return fallback;
        }
    }

    public Map<String, Object> elementSummary(CoursewareScene scene) {
        Map<String, Object> out = new HashMap<>();
        if (scene == null) {
            return out;
        }
        int texts = 0;
        int images = 0;
        int quizzes = 0;
        int media = 0;
        for (CoursewareScene.Page page : scene.pages) {
            for (CoursewareScene.Element el : page.elements) {
                switch (el.type) {
                    case "text" -> texts++;
                    case "image" -> images++;
                    case "quiz" -> quizzes++;
                    case "audio", "video" -> media++;
                    default -> {
                    }
                }
            }
        }
        out.put("pages", scene.pages.size());
        out.put("texts", texts);
        out.put("images", images);
        out.put("quizzes", quizzes);
        out.put("media", media);
        return out;
    }
}
