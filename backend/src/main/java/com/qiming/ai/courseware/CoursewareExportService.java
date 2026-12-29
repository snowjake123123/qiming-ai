package com.qiming.ai.courseware;

import com.qiming.ai.common.BizException;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.Courseware;
import com.qiming.ai.entity.CoursewareVersion;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.poi.sl.usermodel.PictureData.PictureType;
import org.apache.poi.sl.usermodel.ShapeType;
import org.apache.poi.sl.usermodel.TextParagraph.TextAlign;
import org.apache.poi.sl.usermodel.VerticalAlignment;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFAutoShape;
import org.apache.poi.xslf.usermodel.XSLFPictureData;
import org.apache.poi.xslf.usermodel.XSLFPictureShape;
import org.apache.poi.xslf.usermodel.XSLFSlide;
import org.apache.poi.xslf.usermodel.XSLFTextBox;
import org.apache.poi.xslf.usermodel.XSLFTextParagraph;
import org.apache.poi.xslf.usermodel.XSLFTextRun;
import org.springframework.stereotype.Service;

import java.awt.Color;
import java.awt.Dimension;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 课件导出：PDF / 图片包 / 可编辑 PPTX。导出前校验权限，只允许版本所有者或教研管理员导出。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CoursewareExportService {

    private final CoursewareService coursewareService;
    private final CoursewareSceneRenderer renderer;

    public ExportFile export(Long versionId, String format) {
        CoursewareVersion version = coursewareService.requireVersion(versionId);
        Courseware courseware = coursewareService.requireCourseware(version.getCoursewareId());
        boolean owner = Objects.equals(version.getCreatedBy(), UserContext.userId())
                || Objects.equals(version.getOwnerId(), UserContext.userId());
        if (!owner && !coursewareService.canManage(courseware)) {
            throw new BizException(403, "只有版本所有者或教研管理员可以导出课件");
        }
        CoursewareScene scene = coursewareService.sceneForVersion(version);
        String fmt = format == null ? "pdf" : format.trim().toLowerCase();
        String baseName = safeName(courseware.getTitle()) + "-v" + version.getVersionNo();
        try {
            return switch (fmt) {
                case "images", "zip" -> new ExportFile(exportImages(scene, version), "application/zip", baseName + "-图片包.zip");
                case "pptx" -> new ExportFile(exportPptx(scene, version), "application/vnd.openxmlformats-officedocument.presentationml.presentation", baseName + ".pptx");
                default -> new ExportFile(exportPdf(scene, version), "application/pdf", baseName + ".pdf");
            };
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            log.error("export courseware failed: {}", e.getMessage(), e);
            throw new BizException(500, "导出失败，请稍后重试");
        }
    }

    public byte[] exportPdf(CoursewareScene scene, CoursewareVersion version) throws Exception {
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            for (int i = 0; i < scene.pages.size(); i++) {
                BufferedImage image = renderer.renderPage(scene, version, i, 1280);
                float ratio = image.getHeight() / (float) image.getWidth();
                float pageW = 960f;
                float pageH = pageW * ratio;
                PDPage page = new PDPage(new PDRectangle(pageW, pageH));
                document.addPage(page);
                PDImageXObject pdImage = LosslessFactory.createFromImage(document, image);
                try (PDPageContentStream stream = new PDPageContentStream(document, page)) {
                    stream.drawImage(pdImage, 0, 0, pageW, pageH);
                }
                image.flush();
            }
            document.save(out);
            return out.toByteArray();
        }
    }

    public byte[] exportImages(CoursewareScene scene, CoursewareVersion version) throws Exception {
        try (ByteArrayOutputStream out = new ByteArrayOutputStream(); ZipOutputStream zip = new ZipOutputStream(out)) {
            for (int i = 0; i < scene.pages.size(); i++) {
                byte[] bytes = renderer.renderPageJpg(scene, version, i, 1280);
                ZipEntry entry = new ZipEntry(String.format("page-%02d.jpg", i + 1));
                zip.putNextEntry(entry);
                zip.write(bytes);
                zip.closeEntry();
            }
            zip.finish();
            return out.toByteArray();
        }
    }

    public byte[] exportPptx(CoursewareScene scene, CoursewareVersion version) throws Exception {
        try (XMLSlideShow ppt = new XMLSlideShow(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            double ratio = scene.width <= 0 ? 9.0 / 16.0 : Math.max(0.4, Math.min(2.2, scene.height / scene.width));
            double slideW = 960.0;
            double slideH = slideW * ratio;
            ppt.setPageSize(new Dimension((int) slideW, (int) slideH));
            for (int i = 0; i < scene.pages.size(); i++) {
                XSLFSlide slide = ppt.createSlide();
                CoursewareScene.Page page = scene.pages.get(i);
                drawPptxBackground(ppt, slide, page, scene, version, i, slideW, slideH);
                List<CoursewareScene.Element> elements = new ArrayList<>();
                if (page.elements != null) {
                    for (CoursewareScene.Element el : page.elements) {
                        if (el != null && el.visible) {
                            elements.add(el);
                        }
                    }
                }
                elements.sort(Comparator.comparingInt(e -> e.z));
                for (CoursewareScene.Element el : elements) {
                    drawPptxElement(ppt, slide, el, version, slideW, slideH);
                }
            }
            ppt.write(out);
            return out.toByteArray();
        }
    }

    private void drawPptxBackground(XMLSlideShow ppt, XSLFSlide slide, CoursewareScene.Page page,
                                    CoursewareScene scene, CoursewareVersion version, int index,
                                    double slideW, double slideH) throws Exception {
        CoursewareScene.Background bg = page.background == null ? new CoursewareScene.Background() : page.background;
        String type = bg.type == null ? "image" : bg.type;
        if ("image".equals(type)) {
            byte[] bytes = renderer.renderBackgroundJpg(scene, version, index, 1280);
            XSLFPictureData data = ppt.addPicture(bytes, PictureType.JPEG);
            XSLFPictureShape pic = slide.createPicture(data);
            pic.setAnchor(new Rectangle2D.Double(0, 0, slideW, slideH));
            return;
        }
        Color c1 = parseColor(bg.color, new Color(0xF7, 0xF5, 0xEE));
        XSLFAutoShape shape = slide.createAutoShape();
        shape.setShapeType(ShapeType.RECT);
        shape.setAnchor(new Rectangle2D.Double(0, 0, slideW, slideH));
        shape.setFillColor(c1);
        shape.setLineColor(c1);
        shape.setLineWidth(0.0);
    }

    private void drawPptxElement(XMLSlideShow ppt, XSLFSlide slide, CoursewareScene.Element el,
                                 CoursewareVersion version, double slideW, double slideH) throws Exception {
        double x = el.x / 100.0 * slideW;
        double y = el.y / 100.0 * slideH;
        double w = el.w / 100.0 * slideW;
        double h = el.h / 100.0 * slideH;
        String type = el.type == null ? "text" : el.type;
        switch (type) {
            case "text" -> drawPptxText(slide, el, x, y, w, h, slideW, false);
            case "quiz" -> {
                StringBuilder sb = new StringBuilder();
                sb.append(el.question == null ? "课堂练习" : el.question);
                List<String> options = el.options == null ? List.of() : el.options;
                for (int i = 0; i < options.size(); i++) {
                    sb.append('\n').append((char) ('A' + i)).append(". ").append(options.get(i));
                }
                if (el.answer >= 0 && el.answer < options.size()) {
                    sb.append("\n答案：").append((char) ('A' + el.answer));
                }
                if (el.explain != null && !el.explain.isBlank()) {
                    sb.append("\n解析：").append(el.explain);
                }
                CoursewareScene.Element copy = el.copy();
                copy.type = "text";
                copy.text = sb.toString();
                copy.color = "#1F2D27";
                copy.bg = "#FFFFFF";
                copy.fontSize = Math.max(1.8, el.fontSize * 0.9);
                copy.align = "left";
                copy.valign = "top";
                drawPptxText(slide, copy, x, y, w, h, slideW, true);
            }
            case "image" -> drawPptxImage(ppt, slide, el, version, x, y, w, h);
            case "shape", "highlight", "mask" -> drawPptxShape(slide, el, x, y, w, h, slideW, slideH);
            case "line" -> {
                CoursewareScene.Element line = el.copy();
                line.type = "shape";
                line.shape = "rect";
                line.fill = el.stroke == null || el.stroke.isBlank() ? el.fill : el.stroke;
                double thickness = Math.max(2.0, el.strokeWidth <= 0 ? 3.0 : el.strokeWidth * slideW / 1280.0);
                drawPptxShape(slide, line, x, y + h / 2 - thickness / 2, w, thickness, slideW, slideH);
            }
            case "audio", "video" -> {
                CoursewareScene.Element copy = el.copy();
                copy.type = "text";
                copy.text = "▶ " + ("audio".equals(type) ? "音频" : "视频") + "："
                        + (el.label == null || el.label.isBlank() ? (el.mediaRef == null ? "" : el.mediaRef) : el.label);
                copy.color = "#FFFFFF";
                copy.bg = "#101B22";
                copy.fontSize = 2.0;
                copy.align = "center";
                copy.valign = "middle";
                drawPptxText(slide, copy, x, y, w, h, slideW, false);
            }
            default -> {
            }
        }
    }

    private void drawPptxText(XSLFSlide slide, CoursewareScene.Element el, double x, double y,
                              double w, double h, double slideW, boolean fixedBox) {
        XSLFTextBox box = slide.createTextBox();
        box.setAnchor(new Rectangle2D.Double(x, y, w, h));
        box.clearText();
        if (el.bg != null && !el.bg.isBlank()) {
            box.setFillColor(parseColor(el.bg, Color.WHITE));
        }
        if (fixedBox) {
            box.setLineColor(new Color(0xCB, 0xD5, 0xE1));
            box.setLineWidth(1.0);
        }
        if (el.valign != null) {
            box.setVerticalAlignment(switch (el.valign) {
                case "middle" -> VerticalAlignment.MIDDLE;
                case "bottom" -> VerticalAlignment.BOTTOM;
                default -> VerticalAlignment.TOP;
            });
        }
        if (el.rotate != 0) {
            box.setRotation(el.rotate);
        }
        double pt = Math.max(6.0, el.fontSize / 100.0 * slideW);
        String[] lines = (el.text == null ? "" : el.text).replace("\r", "").split("\n", -1);
        Color color = parseColor(el.color, new Color(0x1F, 0x2D, 0x27));
        boolean first = true;
        for (String line : lines) {
            XSLFTextParagraph p;
            if (first) {
                List<XSLFTextParagraph> existing = box.getTextParagraphs();
                p = existing.isEmpty() ? box.addNewTextParagraph() : existing.get(0);
            } else {
                p = box.addNewTextParagraph();
            }
            first = false;
            p.setTextAlign(switch (el.align == null ? "left" : el.align) {
                case "center" -> TextAlign.CENTER;
                case "right" -> TextAlign.RIGHT;
                default -> TextAlign.LEFT;
            });
            p.setLineSpacing(Math.max(80.0, 100.0 * (el.lineHeight <= 0 ? 1.35 : el.lineHeight)));
            XSLFTextRun run = p.addNewTextRun();
            run.setText(line);
            run.setFontSize(pt);
            run.setBold(el.bold);
            run.setItalic(el.italic);
            run.setUnderlined(el.underline);
            run.setFontColor(color);
        }
    }

    private void drawPptxShape(XSLFSlide slide, CoursewareScene.Element el, double x, double y,
                               double w, double h, double slideW, double slideH) {
        XSLFAutoShape shape = slide.createAutoShape();
        shape.setShapeType(shapeType(el.shape));
        shape.setAnchor(new Rectangle2D.Double(x, y, w, h));
        Color fill = parseColor("highlight".equals(el.type) ? "#FDE68A" : ("mask".equals(el.type) ? "#0B1114" : el.fill),
                new Color(0x2C, 0x6E, 0x5A));
        shape.setFillColor(fill);
        if (el.stroke != null && !el.stroke.isBlank() && el.strokeWidth > 0) {
            shape.setLineColor(parseColor(el.stroke, Color.DARK_GRAY));
            shape.setLineWidth(Math.max(0.8, el.strokeWidth * slideW / 1280.0));
        } else {
            shape.setLineColor(fill);
            shape.setLineWidth(0.0);
        }
        if (el.rotate != 0) {
            shape.setRotation(el.rotate);
        }
    }

    private ShapeType shapeType(String shape) {
        return switch (shape == null ? "" : shape) {
            case "roundRect", "bubble" -> ShapeType.ROUND_RECT;
            case "ellipse" -> ShapeType.ELLIPSE;
            case "triangle" -> ShapeType.TRIANGLE;
            case "diamond" -> ShapeType.DIAMOND;
            case "arrow" -> ShapeType.RIGHT_ARROW;
            case "star" -> ShapeType.STAR_5;
            case "hexagon" -> ShapeType.HEXAGON;
            default -> ShapeType.RECT;
        };
    }

    private void drawPptxImage(XMLSlideShow ppt, XSLFSlide slide, CoursewareScene.Element el,
                               CoursewareVersion version, double x, double y, double w, double h) {
        Path file = renderer.resolveElementFile(el, version);
        if (file == null) {
            return;
        }
        try {
            byte[] bytes = Files.readAllBytes(file);
            String lower = file.getFileName().toString().toLowerCase();
            PictureType type = lower.endsWith(".png") ? PictureType.PNG
                    : lower.endsWith(".gif") ? PictureType.GIF
                    : lower.endsWith(".webp") ? PictureType.PNG : PictureType.JPEG;
            XSLFPictureData data = ppt.addPicture(bytes, type);
            XSLFPictureShape pic = slide.createPicture(data);
            pic.setAnchor(new Rectangle2D.Double(x, y, w, h));
            if (el.rotate != 0) {
                pic.setRotation(el.rotate);
            }
        } catch (Exception e) {
            log.debug("pptx embed image failed: {}", e.getMessage());
        }
    }

    private Color parseColor(String hex, Color fallback) {
        if (hex == null || hex.isBlank()) {
            return fallback;
        }
        String v = hex.trim();
        if (v.startsWith("#")) {
            v = v.substring(1);
        }
        if (v.matches("[0-9a-fA-F]{6}")) {
            return new Color(Integer.parseInt(v, 16));
        }
        return fallback;
    }

    private String safeName(String value) {
        String s = value == null || value.isBlank() ? "课件" : value.trim();
        s = s.replaceAll("[\\\\/:*?\"<>|\\r\\n]", "_");
        return s.length() > 60 ? s.substring(0, 60) : s;
    }

    public record ExportFile(byte[] bytes, String contentType, String filename) {
    }
}
