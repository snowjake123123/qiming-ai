package com.qiming.ai.courseware;

import java.util.ArrayList;
import java.util.List;

/**
 * 课件场景 v2：编辑器、授课器、审核对比、导出共用的统一数据结构。
 * 坐标统一用百分比（0-100），字号用 cqw（相对页面宽度的百分比），保证任意分辨率下等比缩放。
 */
public class CoursewareScene {

    public static final int SCHEMA_VERSION = 2;
    public static final int MAX_PAGES = 300;
    public static final int MAX_ELEMENTS_PER_PAGE = 80;

    public int schemaVersion = SCHEMA_VERSION;
    public double width = 1280;
    public double height = 720;
    public String theme = "classroom";
    public List<Page> pages = new ArrayList<>();

    public static class Page {
        public String id;
        /** image / blank / title / bullets / two-col / section / quiz / summary */
        public String layout = "image";
        public Background background = new Background();
        public List<Element> elements = new ArrayList<>();
    }

    public static class Background {
        /** image / color / gradient */
        public String type = "image";
        public String color = "#F7F5EE";
        public String color2 = "#E8F0EC";
        public String angle = "135";
    }

    public static class Element {
        public String id;
        /** text / image / shape / line / highlight / mask / audio / video / quiz */
        public String type = "text";
        public String name;
        public double x;
        public double y;
        public double w = 20;
        public double h = 8;
        public double rotate;
        public double opacity = 1;
        public int z;
        public boolean locked;
        public boolean visible = true;

        // 文本
        public String text;
        public double fontSize = 3.2;
        public String color = "#1F2D27";
        public String bg = "";
        public boolean bold;
        public boolean italic;
        public boolean underline;
        public String align = "left";
        public String valign = "top";
        public double lineHeight = 1.35;
        public String fontFamily = "";
        public boolean shadow;

        // 形状 / 线条 / 高亮 / 遮罩
        public String shape = "rect";
        public String fill = "#2C6E5A";
        public String stroke = "";
        public double strokeWidth = 0;
        public double radius = 0;

        // 图片 / 音视频
        public String assetId;
        public String mediaRef;
        public String src;
        public String fit = "contain";
        public String mime = "";
        public String label;

        // 互动测验
        public String question;
        public List<String> options = new ArrayList<>();
        public int answer = 0;
        public String explain;
        public boolean multiple;

        public Element copy() {
            Element e = new Element();
            e.id = id;
            e.type = type;
            e.name = name;
            e.x = x;
            e.y = y;
            e.w = w;
            e.h = h;
            e.rotate = rotate;
            e.opacity = opacity;
            e.z = z;
            e.locked = locked;
            e.visible = visible;
            e.text = text;
            e.fontSize = fontSize;
            e.color = color;
            e.bg = bg;
            e.bold = bold;
            e.italic = italic;
            e.underline = underline;
            e.align = align;
            e.valign = valign;
            e.lineHeight = lineHeight;
            e.fontFamily = fontFamily;
            e.shadow = shadow;
            e.shape = shape;
            e.fill = fill;
            e.stroke = stroke;
            e.strokeWidth = strokeWidth;
            e.radius = radius;
            e.assetId = assetId;
            e.mediaRef = mediaRef;
            e.src = src;
            e.fit = fit;
            e.mime = mime;
            e.label = label;
            e.question = question;
            e.options = options == null ? new ArrayList<>() : new ArrayList<>(options);
            e.answer = answer;
            e.explain = explain;
            e.multiple = multiple;
            return e;
        }
    }

    public Page pageAt(int pageNo) {
        if (pageNo < 1 || pageNo > pages.size()) {
            return null;
        }
        return pages.get(pageNo - 1);
    }
}
