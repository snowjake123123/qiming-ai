package com.qiming.ai.courseware;

import lombok.extern.slf4j.Slf4j;
import org.apache.poi.sl.usermodel.PaintStyle;
import org.apache.poi.sl.usermodel.Placeholder;
import org.apache.poi.sl.usermodel.ShapeType;
import org.apache.poi.sl.usermodel.TextParagraph;
import org.apache.poi.sl.usermodel.VerticalAlignment;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFAutoShape;
import org.apache.poi.xslf.usermodel.XSLFConnectorShape;
import org.apache.poi.xslf.usermodel.XSLFGraphicFrame;
import org.apache.poi.xslf.usermodel.XSLFPictureData;
import org.apache.poi.xslf.usermodel.XSLFPictureShape;
import org.apache.poi.xslf.usermodel.XSLFShape;
import org.apache.poi.xslf.usermodel.XSLFSimpleShape;
import org.apache.poi.xslf.usermodel.XSLFSlide;
import org.apache.poi.xslf.usermodel.XSLFTable;
import org.apache.poi.xslf.usermodel.XSLFTableCell;
import org.apache.poi.xslf.usermodel.XSLFTableRow;
import org.apache.poi.xslf.usermodel.XSLFTextBox;
import org.apache.poi.xslf.usermodel.XSLFTextParagraph;
import org.apache.poi.xslf.usermodel.XSLFTextRun;
import org.apache.poi.xslf.usermodel.XSLFTextShape;
import org.springframework.stereotype.Service;

import java.awt.Color;
import java.awt.Dimension;
import java.awt.geom.Rectangle2D;
import java.io.FileInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * PPTX 可编辑导入：用 Apache POI 解析每页文本框、形状、图片、表格与连接线，
 * 转换为 scene v2 元素；解析失败的页仍保留栅格页图兜底，不影响上传。
 */
@Slf4j
@Service
public class PptxSceneService {

    public CoursewareScene parse(Path source, Path pagesDir, int expectedPages) {
        try (XMLSlideShow ppt = new XMLSlideShow(new FileInputStream(source.toFile()))) {
            Dimension size = ppt.getPageSize();
            if (size == null || size.width <= 0 || size.height <= 0) {
                return null;
            }
            List<XSLFSlide> slides = ppt.getSlides();
            if (slides == null || slides.isEmpty()) {
                return null;
            }
            CoursewareScene scene = new CoursewareScene();
            scene.width = size.width;
            scene.height = size.height;
            scene.theme = "classroom";
            Path mediaDir = pagesDir.resolve("media");
            int slideCount = Math.min(slides.size(), expectedPages);
            int imageSeq = 0;
            for (int i = 0; i < slideCount; i++) {
                CoursewareScene.Page page = new CoursewareScene.Page();
                page.id = "pg-" + (i + 1);
                try {
                    XSLFSlide slide = slides.get(i);
                    Color bg = null;
                    try {
                        bg = slide.getBackground() == null ? null : slide.getBackground().getFillColor();
                    } catch (Exception ignored) {
                        // 背景不可读时使用默认白底
                    }
                    if (bg != null) {
                        page.background.type = "color";
                        page.background.color = hex(bg);
                    } else {
                        page.background.type = "color";
                        page.background.color = "#FFFFFF";
                    }
                    page.layout = "blank";
                    int z = 1;
                    for (XSLFShape shape : slide.getShapes()) {
                        if (page.elements.size() >= CoursewareScene.MAX_ELEMENTS_PER_PAGE) {
                            break;
                        }
                        try {
                            z = appendShape(shape, page, size, mediaDir, i + 1, z, imageSeq);
                            imageSeq = countImages(page);
                        } catch (Exception e) {
                            log.debug("pptx shape parse skipped: {}", e.getMessage());
                        }
                    }
                } catch (Exception e) {
                    log.warn("pptx slide {} parse failed: {}", i + 1, e.getMessage());
                }
                if (page.elements.isEmpty()) {
                    // 该页没有解析出可编辑元素，回退为栅格页图
                    page.layout = "image";
                    page.background.type = "image";
                }
                scene.pages.add(page);
            }
            while (scene.pages.size() < expectedPages) {
                CoursewareScene.Page fallback = new CoursewareScene.Page();
                fallback.id = "pg-" + (scene.pages.size() + 1);
                fallback.layout = "image";
                fallback.background.type = "image";
                scene.pages.add(fallback);
            }
            return scene;
        } catch (Exception e) {
            log.warn("pptx editable parse failed, fallback to raster: {}", e.getMessage());
            return null;
        }
    }

    private int appendShape(XSLFShape shape, CoursewareScene.Page page, Dimension size,
                            Path mediaDir, int slideNo, int z, int imageSeq) throws Exception {
        if (shape instanceof XSLFPictureShape pic) {
            return appendPicture(pic, page, size, mediaDir, slideNo, z, imageSeq);
        }
        if (shape instanceof XSLFTable table) {
            return appendTable(table, page, size, z);
        }
        if (shape instanceof XSLFConnectorShape connector) {
            return appendConnector(connector, page, size, z);
        }
        if (shape instanceof XSLFTextShape textShape) {
            return appendTextShape(textShape, page, size, z);
        }
        return z;
    }

    private int appendTextShape(XSLFTextShape shape, CoursewareScene.Page page, Dimension size, int z) {
        Rectangle2D anchor = shape.getAnchor();
        if (anchor == null || anchor.getWidth() <= 0 || anchor.getHeight() <= 0) {
            return z;
        }
        double[] box = box(anchor, size);
        if (box == null) {
            return z;
        }
        String text = shape.getText();
        boolean hasText = text != null && !text.isBlank();

        Color fill = null;
        Color line = null;
        double lineWidth = 0;
        try {
            fill = shape.getFillColor();
        } catch (Exception ignored) {
            // 无填充
        }
        try {
            line = shape.getLineColor();
            lineWidth = shape.getLineWidth();
        } catch (Exception ignored) {
            // 无边框
        }
        ShapeType shapeType = null;
        try {
            shapeType = shape.getShapeType();
        } catch (Exception ignored) {
            // 默认矩形
        }
        boolean textBox = shape instanceof XSLFTextBox;
        String mappedShape = mapShape(shapeType);

        boolean needsBackShape = !textBox && (fill != null || line != null || !"rect".equals(mappedShape));
        if (needsBackShape) {
            CoursewareScene.Element back = new CoursewareScene.Element();
            back.id = "el-" + page.id + "-" + (page.elements.size() + 1);
            back.type = "shape";
            back.name = "形状";
            back.shape = mappedShape;
            back.x = box[0];
            back.y = box[1];
            back.w = box[2];
            back.h = box[3];
            back.rotate = safeRotation(shape);
            back.fill = fill == null ? "#FFFFFF" : hex(fill);
            back.opacity = fill == null ? 0.01 : 1;
            back.stroke = line == null ? "" : hex(line);
            back.strokeWidth = line == null ? 0 : Math.max(0.8, lineWidth);
            back.z = z++;
            page.elements.add(back);
        }
        if (!hasText) {
            return z;
        }
        CoursewareScene.Element el = new CoursewareScene.Element();
        el.id = "el-" + page.id + "-" + (page.elements.size() + 1);
        el.type = "text";
        el.name = "文本";
        el.x = box[0];
        el.y = box[1];
        el.w = box[2];
        el.h = box[3];
        el.rotate = safeRotation(shape);
        el.z = z++;

        StringBuilder sb = new StringBuilder();
        List<XSLFTextParagraph> paragraphs = shape.getTextParagraphs();
        double fontSize = 0;
        boolean bold = false;
        boolean italic = false;
        boolean underline = false;
        String color = null;
        String align = "left";
        double lineHeight = 1.35;
        if (paragraphs != null) {
            for (int i = 0; i < paragraphs.size(); i++) {
                XSLFTextParagraph p = paragraphs.get(i);
                StringBuilder lineText = new StringBuilder();
                List<XSLFTextRun> runs = p.getTextRuns();
                if (runs != null) {
                    for (XSLFTextRun run : runs) {
                        String t = run.getRawText();
                        if (t == null) {
                            continue;
                        }
                        lineText.append(t);
                        Double fs = run.getFontSize();
                        if (fs != null && fs > fontSize) {
                            fontSize = fs;
                        }
                        bold = bold || run.isBold();
                        italic = italic || run.isItalic();
                        underline = underline || run.isUnderlined();
                        if (color == null) {
                            PaintStyle paint = run.getFontColor();
                            if (paint instanceof Color c) {
                                color = hex(c);
                            }
                        }
                    }
                }
                if (p.isBullet() && !lineText.toString().isBlank()) {
                    lineText.insert(0, "• ");
                }
                if (i > 0) {
                    sb.append('\n');
                }
                sb.append(lineText);
                if (i == 0) {
                    TextParagraph.TextAlign ta = p.getTextAlign();
                    if (ta != null) {
                        align = ta.name().toLowerCase(Locale.ROOT);
                    }
                    Double spacing = p.getLineSpacing();
                    if (spacing != null && spacing > 0) {
                        lineHeight = Math.max(0.9, Math.min(2.5, spacing / 100.0));
                    }
                }
            }
        }
        el.text = sb.toString();
        Placeholder placeholder = null;
        try {
            placeholder = shape.getTextType();
        } catch (Exception ignored) {
            // 忽略
        }
        if (fontSize <= 0) {
            fontSize = defaultFontSize(placeholder, el.text);
        }
        el.fontSize = Math.max(1.2, Math.min(16, fontSize / size.width * 100.0));
        el.bold = bold;
        el.italic = italic;
        el.underline = underline;
        el.color = color == null ? "#1F2D27" : color;
        el.align = switch (align) {
            case "center", "dist" -> "center";
            case "right" -> "right";
            default -> "left";
        };
        el.lineHeight = lineHeight;
        try {
            VerticalAlignment va = shape.getVerticalAlignment();
            if (va != null) {
                el.valign = switch (va.name()) {
                    case "MIDDLE" -> "middle";
                    case "BOTTOM" -> "bottom";
                    default -> "top";
                };
            }
        } catch (Exception ignored) {
            // 默认顶部
        }
        if (textBox && fill != null) {
            el.bg = hex(fill);
        }
        if (textBox && line != null && lineWidth > 0) {
            el.stroke = hex(line);
            el.strokeWidth = Math.max(0.8, lineWidth);
            el.shape = "roundRect";
        }
        page.elements.add(el);
        return z;
    }

    private int appendPicture(XSLFPictureShape pic, CoursewareScene.Page page, Dimension size,
                              Path mediaDir, int slideNo, int z, int imageSeq) throws Exception {
        Rectangle2D anchor = pic.getAnchor();
        XSLFPictureData data = pic.getPictureData();
        if (anchor == null || data == null || data.getData() == null || data.getData().length == 0) {
            return z;
        }
        double[] box = box(anchor, size);
        if (box == null) {
            return z;
        }
        String ext = pictureExt(data);
        String name = "pptx_img_" + slideNo + "_" + (imageSeq + 1) + "." + ext;
        Files.createDirectories(mediaDir);
        Path out = mediaDir.resolve(name).normalize();
        if (!out.startsWith(mediaDir.normalize())) {
            return z;
        }
        Files.write(out, data.getData());
        CoursewareScene.Element el = new CoursewareScene.Element();
        el.id = "el-" + page.id + "-" + (page.elements.size() + 1);
        el.type = "image";
        el.name = "图片";
        el.x = box[0];
        el.y = box[1];
        el.w = box[2];
        el.h = box[3];
        el.rotate = safeRotation(pic);
        el.mediaRef = name;
        el.fit = "contain";
        el.label = data.getFileName();
        el.z = z++;
        page.elements.add(el);
        return z;
    }

    private int appendTable(XSLFTable table, CoursewareScene.Page page, Dimension size, int z) {
        Rectangle2D anchor = null;
        try {
            anchor = table.getAnchor();
        } catch (Exception ignored) {
            // 忽略
        }
        if (anchor == null || anchor.getWidth() <= 0 || anchor.getHeight() <= 0) {
            return z;
        }
        double[] box = box(anchor, size);
        if (box == null) {
            return z;
        }
        StringBuilder sb = new StringBuilder();
        for (XSLFTableRow row : table.getRows()) {
            List<String> cells = new ArrayList<>();
            for (XSLFTableCell cell : row.getCells()) {
                String t = cell.getText();
                cells.add(t == null ? "" : t.replaceAll("\\s+", " ").trim());
            }
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(String.join("  |  ", cells));
        }
        if (sb.length() == 0) {
            return z;
        }
        CoursewareScene.Element el = new CoursewareScene.Element();
        el.id = "el-" + page.id + "-" + (page.elements.size() + 1);
        el.type = "text";
        el.name = "表格";
        el.x = box[0];
        el.y = box[1];
        el.w = box[2];
        el.h = box[3];
        el.text = sb.toString();
        el.fontSize = Math.max(1.4, 14.0 / size.width * 100.0);
        el.color = "#1F2D27";
        el.bg = "#FFFFFF";
        el.lineHeight = 1.5;
        el.z = z++;
        page.elements.add(el);
        return z;
    }

    private int appendConnector(XSLFConnectorShape connector, CoursewareScene.Page page, Dimension size, int z) {
        Rectangle2D anchor = connector.getAnchor();
        if (anchor == null || anchor.getWidth() <= 0 || anchor.getHeight() <= 0) {
            return z;
        }
        double[] box = box(anchor, size);
        if (box == null) {
            return z;
        }
        Color line = null;
        double lineWidth = 2;
        try {
            line = connector.getLineColor();
            lineWidth = connector.getLineWidth();
        } catch (Exception ignored) {
            // 默认颜色
        }
        CoursewareScene.Element el = new CoursewareScene.Element();
        el.id = "el-" + page.id + "-" + (page.elements.size() + 1);
        el.type = "line";
        el.name = "线条";
        if (box[3] > box[2] * 1.4) {
            double cx = box[0] + box[2] / 2;
            double cy = box[1] + box[3] / 2;
            el.w = box[3];
            el.h = 0.8;
            el.x = cx - el.w / 2;
            el.y = cy - el.h / 2;
            el.rotate = 90;
        } else {
            el.x = box[0];
            el.w = box[2];
            el.h = 0.8;
            el.y = box[1] + box[3] / 2 - el.h / 2;
        }
        el.stroke = line == null ? "#1F2D27" : hex(line);
        el.strokeWidth = Math.max(1.0, lineWidth);
        el.z = z++;
        page.elements.add(el);
        return z;
    }

    private double[] box(Rectangle2D anchor, Dimension size) {
        if (anchor == null || size == null || size.width <= 0 || size.height <= 0) {
            return null;
        }
        double x = anchor.getX() / size.width * 100.0;
        double y = anchor.getY() / size.height * 100.0;
        double w = anchor.getWidth() / size.width * 100.0;
        double h = anchor.getHeight() / size.height * 100.0;
        if (w < 0.2 || h < 0.2) {
            return null;
        }
        x = Math.max(0, Math.min(100, x));
        y = Math.max(0, Math.min(100, y));
        w = Math.max(0.5, Math.min(100 - x, w));
        h = Math.max(0.5, Math.min(100 - y, h));
        return new double[]{x, y, w, h};
    }

    private double safeRotation(XSLFSimpleShape shape) {
        try {
            double r = shape.getRotation();
            return Double.isFinite(r) ? Math.max(-360, Math.min(360, r)) : 0;
        } catch (Exception e) {
            return 0;
        }
    }

    private double defaultFontSize(Placeholder placeholder, String text) {
        if (placeholder != null) {
            String name = placeholder.name();
            if (name.contains("TITLE")) {
                return 32;
            }
            if (name.contains("SUBTITLE") || name.contains("BODY")) {
                return 20;
            }
        }
        return text != null && text.length() <= 24 ? 24 : 18;
    }

    private String mapShape(ShapeType type) {
        if (type == null) {
            return "rect";
        }
        String name = type.name();
        if (name.contains("ROUND_RECT")) {
            return "roundRect";
        }
        if (name.contains("ELLIPSE") || name.contains("OVAL")) {
            return "ellipse";
        }
        if (name.contains("DIAMOND")) {
            return "diamond";
        }
        if (name.contains("TRIANGLE")) {
            return "triangle";
        }
        if (name.contains("ARROW")) {
            return "arrow";
        }
        if (name.contains("STAR")) {
            return "star";
        }
        if (name.contains("HEXAGON")) {
            return "hexagon";
        }
        if (name.contains("CALLOUT") || name.contains("CLOUD")) {
            return "bubble";
        }
        return "rect";
    }

    private String pictureExt(XSLFPictureData data) {
        String contentType = data.getContentType() == null ? "" : data.getContentType().toLowerCase(Locale.ROOT);
        if (contentType.contains("png")) {
            return "png";
        }
        if (contentType.contains("gif")) {
            return "gif";
        }
        if (contentType.contains("webp")) {
            return "webp";
        }
        String name = data.getFileName() == null ? "" : data.getFileName().toLowerCase(Locale.ROOT);
        int dot = name.lastIndexOf('.');
        if (dot >= 0 && dot < name.length() - 1) {
            String ext = name.substring(dot + 1);
            if (ext.matches("[a-z0-9]{2,5}")) {
                return ext;
            }
        }
        return "jpg";
    }

    private int countImages(CoursewareScene.Page page) {
        int n = 0;
        for (CoursewareScene.Element el : page.elements) {
            if ("image".equals(el.type)) {
                n++;
            }
        }
        return n;
    }

    private String hex(Color c) {
        if (c == null) {
            return "#FFFFFF";
        }
        return String.format("#%02X%02X%02X", c.getRed(), c.getGreen(), c.getBlue());
    }
}
