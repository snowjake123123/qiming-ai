package com.qiming.ai.courseware;

import com.qiming.ai.entity.CoursewareVersion;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 服务端场景渲染：导出 PDF / 图片包 / PPTX、封面兜底都用同一套坐标与样式，
 * 和前端 SceneRenderer 保持一致的百分比坐标、cqw 字号约定。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CoursewareSceneRenderer {

    private final CoursewareStorageService storage;
    private final CoursewareAssetService assetService;

    @Value("${qiming.clone-video.font:}")
    private String pageFontPath;

    public BufferedImage renderPage(CoursewareScene scene, CoursewareVersion version, int pageIndex, int targetWidth) {
        return render(scene, version, pageIndex, targetWidth, true);
    }

    public byte[] renderBackgroundJpg(CoursewareScene scene, CoursewareVersion version, int pageIndex, int width) {
        BufferedImage image = render(scene, version, pageIndex, width, false);
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(image, "jpg", out);
            image.flush();
            return out.toByteArray();
        } catch (Exception e) {
            throw new IllegalStateException("背景渲染失败", e);
        }
    }

    private BufferedImage render(CoursewareScene scene, CoursewareVersion version, int pageIndex,
                                 int targetWidth, boolean withElements) {
        int width = Math.max(480, targetWidth);
        double ratio = scene == null || scene.width <= 0 ? 9.0 / 16.0 : scene.height / scene.width;
        ratio = Math.max(0.4, Math.min(2.2, ratio));
        int height = (int) Math.round(width * ratio);
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);

        CoursewareScene.Page page = scene != null && pageIndex >= 0 && pageIndex < scene.pages.size()
                ? scene.pages.get(pageIndex) : null;
        if (page == null) {
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, width, height);
            g.dispose();
            return image;
        }
        drawBackground(g, page, version, pageIndex, width, height);
        if (withElements) {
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
                drawElement(g, el, version, width, height);
            }
        }
        g.dispose();
        return image;
    }

    public byte[] renderPageJpg(CoursewareScene scene, CoursewareVersion version, int pageIndex, int width) {
        BufferedImage image = renderPage(scene, version, pageIndex, width);
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(image, "jpg", out);
            image.flush();
            return out.toByteArray();
        } catch (Exception e) {
            throw new IllegalStateException("页面渲染失败", e);
        }
    }

    public byte[] renderPagePng(CoursewareScene scene, CoursewareVersion version, int pageIndex, int width) {
        BufferedImage image = renderPage(scene, version, pageIndex, width);
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(image, "png", out);
            image.flush();
            return out.toByteArray();
        } catch (Exception e) {
            throw new IllegalStateException("页面渲染失败", e);
        }
    }

    private void drawBackground(Graphics2D g, CoursewareScene.Page page, CoursewareVersion version,
                                int pageIndex, int width, int height) {
        CoursewareScene.Background bg = page.background == null ? new CoursewareScene.Background() : page.background;
        String type = bg.type == null ? "image" : bg.type;
        if ("image".equals(type)) {
            BufferedImage img = loadImage(versionPageFile(version, pageIndex + 1));
            if (img != null) {
                g.drawImage(img, 0, 0, width, height, null);
                img.flush();
                return;
            }
            g.setColor(new Color(0xF7, 0xF5, 0xEE));
            g.fillRect(0, 0, width, height);
            return;
        }
        Color c1 = color(bg.color, new Color(0xF7, 0xF5, 0xEE));
        if ("gradient".equals(type)) {
            Color c2 = color(bg.color2, new Color(0xE8, 0xF0, 0xEC));
            g.setPaint(new GradientPaint(0, 0, c1, width, height, c2));
            g.fillRect(0, 0, width, height);
        } else {
            g.setColor(c1);
            g.fillRect(0, 0, width, height);
        }
    }

    private void drawElement(Graphics2D g, CoursewareScene.Element el, CoursewareVersion version,
                             int width, int height) {
        double x = el.x / 100.0 * width;
        double y = el.y / 100.0 * height;
        double w = el.w / 100.0 * width;
        double h = el.h / 100.0 * height;
        double cx = x + w / 2;
        double cy = y + h / 2;
        Graphics2D g2 = (Graphics2D) g.create();
        try {
            double opacity = Math.max(0, Math.min(1, el.opacity));
            g2.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, (float) opacity));
            if (Math.abs(el.rotate) > 0.01) {
                g2.rotate(Math.toRadians(el.rotate), cx, cy);
            }
            switch (el.type == null ? "text" : el.type) {
                case "text" -> drawText(g2, el, x, y, w, h, width);
                case "shape" -> drawShape(g2, el, x, y, w, h, width, opacity);
                case "line" -> drawLine(g2, el, x, y, w, h, width);
                case "highlight" -> drawHighlight(g2, el, x, y, w, h, opacity);
                case "mask" -> drawMask(g2, el, x, y, w, h, opacity);
                case "image" -> drawImage(g2, el, version, x, y, w, h);
                case "audio", "video" -> drawMedia(g2, el, x, y, w, h, width);
                case "quiz" -> drawQuiz(g2, el, x, y, w, h, width);
                default -> {
                }
            }
        } finally {
            g2.dispose();
        }
    }

    private void drawText(Graphics2D g, CoursewareScene.Element el, double x, double y, double w, double h,
                          int pageWidth) {
        String text = el.text == null ? "" : el.text;
        if (text.isBlank()) {
            return;
        }
        double fontPx = Math.max(8, el.fontSize / 100.0 * pageWidth);
        Font base = CoursewarePageRenderer.baseFont(pageFontPath);
        int style = (el.bold ? Font.BOLD : Font.PLAIN) | (el.italic ? Font.ITALIC : Font.PLAIN);
        Font font = base.deriveFont(style, (float) fontPx);
        g.setFont(font);
        FontMetrics fm = g.getFontMetrics();
        double pad = el.bg != null && !el.bg.isBlank() ? Math.max(4, fontPx * 0.45) : Math.max(1, fontPx * 0.06);
        double boxW = Math.max(8, w - pad * 2);
        List<String> lines = wrap(fm, text, boxW, 80);
        double lineH = fontPx * Math.max(0.9, el.lineHeight);
        double totalH = lines.size() * lineH;

        if (el.bg != null && !el.bg.isBlank()) {
            g.setColor(color(el.bg, new Color(0x0F, 0x17, 0x2A)));
            double radius = Math.max(4, Math.min(16, fontPx * 0.32));
            g.fill(new RoundRectangle2D.Double(x, y, w, h, radius, radius));
        }
        double startBaseline;
        if ("middle".equals(el.valign)) {
            startBaseline = y + (h - totalH) / 2 + fm.getAscent();
        } else if ("bottom".equals(el.valign)) {
            startBaseline = y + h - pad - totalH + fm.getAscent();
        } else {
            startBaseline = y + pad + fm.getAscent();
        }
        Color textColor = color(el.color, new Color(0x1F, 0x2D, 0x27));
        double baseline = startBaseline;
        for (String line : lines) {
            double tx;
            double lineWidth = fm.stringWidth(line);
            if ("center".equals(el.align)) {
                tx = x + (w - lineWidth) / 2;
            } else if ("right".equals(el.align)) {
                tx = x + w - pad - lineWidth;
            } else {
                tx = x + pad;
            }
            if (el.shadow) {
                g.setColor(new Color(0, 0, 0, 90));
                g.drawString(line, (float) (tx + 1.5), (float) (baseline + 1.5));
            }
            g.setColor(textColor);
            g.drawString(line, (float) tx, (float) baseline);
            if (el.underline) {
                g.setStroke(new BasicStroke((float) Math.max(1, fontPx * 0.06)));
                g.drawLine((int) tx, (int) (baseline + fontPx * 0.12),
                        (int) (tx + lineWidth), (int) (baseline + fontPx * 0.12));
            }
            baseline += lineH;
        }
    }

    private List<String> wrap(FontMetrics fm, String text, double maxWidth, int maxLines) {
        List<String> out = new ArrayList<>();
        String[] paragraphs = text.replace("\r", "").split("\n", -1);
        for (String paragraph : paragraphs) {
            if (paragraph.isEmpty()) {
                out.add("");
                if (out.size() >= maxLines) {
                    break;
                }
                continue;
            }
            StringBuilder line = new StringBuilder();
            for (int i = 0; i < paragraph.length(); i++) {
                char ch = paragraph.charAt(i);
                String candidate = line.toString() + ch;
                if (fm.stringWidth(candidate) > maxWidth && line.length() > 0) {
                    out.add(line.toString());
                    line.setLength(0);
                    if (out.size() >= maxLines) {
                        break;
                    }
                }
                line.append(ch);
            }
            if (out.size() >= maxLines) {
                break;
            }
            if (line.length() > 0) {
                out.add(line.toString());
            }
        }
        if (out.isEmpty()) {
            out.add("");
        }
        return out;
    }

    private void drawShape(Graphics2D g, CoursewareScene.Element el, double x, double y, double w, double h,
                           int pageWidth, double opacity) {
        Path2D path = shapePath(el.shape, x, y, w, h);
        Color fill = color(el.fill, new Color(0x2C, 0x6E, 0x5A));
        if (el.fill != null && !el.fill.isBlank()) {
            g.setColor(new Color(fill.getRed(), fill.getGreen(), fill.getBlue(),
                    (int) Math.round(255 * Math.min(1, opacity))));
            g.fill(path);
        }
        if (el.stroke != null && !el.stroke.isBlank() && el.strokeWidth > 0) {
            g.setColor(color(el.stroke, Color.DARK_GRAY));
            float sw = (float) Math.max(0.8, el.strokeWidth * pageWidth / 1280.0);
            g.setStroke(new BasicStroke(sw, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.draw(path);
        }
    }

    private Path2D shapePath(String shape, double x, double y, double w, double h) {
        String s = shape == null ? "rect" : shape;
        Path2D p = new Path2D.Double();
        switch (s) {
            case "roundRect", "bubble" -> p.append(new RoundRectangle2D.Double(x, y, w, h,
                    Math.max(4, Math.min(w, h) * 0.18), Math.max(4, Math.min(w, h) * 0.18)), false);
            case "ellipse" -> p.append(new Ellipse2D.Double(x, y, w, h), false);
            case "triangle" -> {
                p.moveTo(x + w / 2, y);
                p.lineTo(x + w, y + h);
                p.lineTo(x, y + h);
                p.closePath();
            }
            case "diamond" -> {
                p.moveTo(x + w / 2, y);
                p.lineTo(x + w, y + h / 2);
                p.lineTo(x + w / 2, y + h);
                p.lineTo(x, y + h / 2);
                p.closePath();
            }
            case "arrow" -> {
                double shaft = h * 0.32;
                p.moveTo(x, y + (h - shaft) / 2);
                p.lineTo(x + w * 0.62, y + (h - shaft) / 2);
                p.lineTo(x + w * 0.62, y);
                p.lineTo(x + w, y + h / 2);
                p.lineTo(x + w * 0.62, y + h);
                p.lineTo(x + w * 0.62, y + (h + shaft) / 2);
                p.lineTo(x, y + (h + shaft) / 2);
                p.closePath();
            }
            case "star" -> {
                double cx = x + w / 2;
                double cy = y + h / 2;
                double outer = Math.min(w, h) / 2;
                double inner = outer * 0.45;
                for (int i = 0; i < 10; i++) {
                    double angle = -Math.PI / 2 + i * Math.PI / 5;
                    double r = i % 2 == 0 ? outer : inner;
                    double px = cx + Math.cos(angle) * r * (w / Math.min(w, h));
                    double py = cy + Math.sin(angle) * r * (h / Math.min(w, h));
                    if (i == 0) {
                        p.moveTo(px, py);
                    } else {
                        p.lineTo(px, py);
                    }
                }
                p.closePath();
            }
            case "hexagon" -> {
                p.moveTo(x + w * 0.25, y);
                p.lineTo(x + w * 0.75, y);
                p.lineTo(x + w, y + h / 2);
                p.lineTo(x + w * 0.75, y + h);
                p.lineTo(x + w * 0.25, y + h);
                p.lineTo(x, y + h / 2);
                p.closePath();
            }
            default -> p.append(new java.awt.geom.Rectangle2D.Double(x, y, w, h), false);
        }
        return p;
    }

    private void drawLine(Graphics2D g, CoursewareScene.Element el, double x, double y, double w, double h,
                          int pageWidth) {
        Color c = color(el.stroke == null || el.stroke.isBlank() ? el.fill : el.stroke, Color.DARK_GRAY);
        g.setColor(c);
        float sw = (float) Math.max(1, (el.strokeWidth <= 0 ? 2 : el.strokeWidth) * pageWidth / 1280.0);
        g.setStroke(new BasicStroke(sw, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.drawLine((int) x, (int) (y + h / 2), (int) (x + w), (int) (y + h / 2));
    }

    private void drawHighlight(Graphics2D g, CoursewareScene.Element el, double x, double y, double w, double h,
                               double opacity) {
        Color c = color(el.fill, new Color(0xFD, 0xE6, 0x8A));
        double alpha = opacity >= 0.99 ? 0.4 : opacity;
        g.setColor(new Color(c.getRed(), c.getGreen(), c.getBlue(), (int) Math.round(255 * alpha)));
        g.fill(new RoundRectangle2D.Double(x, y, w, h, Math.min(14, h * 0.35), Math.min(14, h * 0.35)));
    }

    private void drawMask(Graphics2D g, CoursewareScene.Element el, double x, double y, double w, double h,
                          double opacity) {
        Color c = color(el.fill, new Color(0x0B, 0x11, 0x14));
        double alpha = opacity >= 0.99 ? 0.55 : opacity;
        g.setColor(new Color(c.getRed(), c.getGreen(), c.getBlue(), (int) Math.round(255 * alpha)));
        g.fill(new java.awt.geom.Rectangle2D.Double(x, y, w, h));
    }

    private void drawImage(Graphics2D g, CoursewareScene.Element el, CoursewareVersion version,
                           double x, double y, double w, double h) {
        BufferedImage img = loadImage(resolveElementFile(el, version));
        if (img == null) {
            g.setColor(new Color(0xE2, 0xE8, 0xE5));
            g.fill(new RoundRectangle2D.Double(x, y, w, h, 12, 12));
            g.setColor(new Color(0x7C, 0x8A, 0x84));
            g.setFont(CoursewarePageRenderer.baseFont(pageFontPath).deriveFont((float) Math.max(12, w * 0.04)));
            g.drawString("图片素材", (float) (x + w * 0.3), (float) (y + h * 0.52));
            return;
        }
        double iw = img.getWidth();
        double ih = img.getHeight();
        double scale;
        double dx = x;
        double dy = y;
        double dw = w;
        double dh = h;
        if ("cover".equals(el.fit)) {
            scale = Math.max(w / iw, h / ih);
            dw = iw * scale;
            dh = ih * scale;
            dx = x + (w - dw) / 2;
            dy = y + (h - dh) / 2;
            java.awt.Shape oldClip = g.getClip();
            g.clip(new java.awt.geom.Rectangle2D.Double(x, y, w, h));
            g.drawImage(img, (int) dx, (int) dy, (int) dw, (int) dh, null);
            g.setClip(oldClip);
        } else if ("fill".equals(el.fit)) {
            g.drawImage(img, (int) x, (int) y, (int) w, (int) h, null);
        } else {
            scale = Math.min(w / iw, h / ih);
            dw = iw * scale;
            dh = ih * scale;
            dx = x + (w - dw) / 2;
            dy = y + (h - dh) / 2;
            g.drawImage(img, (int) dx, (int) dy, (int) dw, (int) dh, null);
        }
        img.flush();
    }

    private void drawMedia(Graphics2D g, CoursewareScene.Element el, double x, double y, double w, double h,
                           int pageWidth) {
        g.setColor(new Color(0x10, 0x1B, 0x22, 225));
        g.fill(new RoundRectangle2D.Double(x, y, w, h, Math.min(18, h * 0.25), Math.min(18, h * 0.25)));
        double icon = Math.min(w, h) * 0.34;
        double cx = x + w / 2;
        double cy = y + h / 2 - (h > 80 ? h * 0.08 : 0);
        Path2D play = new Path2D.Double();
        play.moveTo(cx - icon * 0.32, cy - icon * 0.5);
        play.lineTo(cx + icon * 0.5, cy);
        play.lineTo(cx - icon * 0.32, cy + icon * 0.5);
        play.closePath();
        g.setColor(new Color(0x5E, 0xEA, 0xD4));
        g.fill(play);
        String label = el.label == null || el.label.isBlank()
                ? ("audio".equals(el.type) ? "音频" : "视频") : el.label;
        g.setColor(new Color(0xE8, 0xEF, 0xEC));
        double fs = Math.max(11, pageWidth * 0.018);
        g.setFont(CoursewarePageRenderer.baseFont(pageFontPath).deriveFont((float) fs));
        FontMetrics fm = g.getFontMetrics();
        String clipped = label.length() > 24 ? label.substring(0, 24) + "…" : label;
        g.drawString(clipped, (float) (cx - fm.stringWidth(clipped) / 2), (float) Math.min(y + h - 8, cy + icon * 0.5 + fs + 6));
    }

    private void drawQuiz(Graphics2D g, CoursewareScene.Element el, double x, double y, double w, double h,
                          int pageWidth) {
        g.setColor(new Color(255, 255, 255, 245));
        g.fill(new RoundRectangle2D.Double(x, y, w, h, 18, 18));
        g.setColor(new Color(0xCB, 0xD5, 0xE1));
        g.setStroke(new BasicStroke(1.5f));
        g.draw(new RoundRectangle2D.Double(x, y, w, h, 18, 18));
        Font base = CoursewarePageRenderer.baseFont(pageFontPath);
        double pad = Math.max(10, Math.min(w, h) * 0.06);
        double qSize = Math.max(12, el.fontSize / 100.0 * pageWidth);
        Font qFont = base.deriveFont(Font.BOLD, (float) qSize);
        g.setFont(qFont);
        FontMetrics qm = g.getFontMetrics();
        String question = el.question == null || el.question.isBlank() ? "课堂练习" : el.question;
        List<String> qLines = wrap(qm, question, Math.max(20, w - pad * 2), 3);
        double cursor = y + pad + qm.getAscent();
        g.setColor(new Color(0x1F, 0x2D, 0x27));
        for (String line : qLines) {
            g.drawString(line, (float) (x + pad), (float) cursor);
            cursor += qSize * 1.3;
        }
        double optSize = Math.max(10, qSize * 0.72);
        Font optFont = base.deriveFont(Font.PLAIN, (float) optSize);
        g.setFont(optFont);
        FontMetrics om = g.getFontMetrics();
        List<String> options = el.options == null ? List.of() : el.options;
        double optH = optSize * 1.9;
        cursor += 4;
        for (int i = 0; i < options.size(); i++) {
            if (cursor + optH > y + h - pad) {
                break;
            }
            boolean correct = i == el.answer;
            if (correct) {
                g.setColor(new Color(0xDC, 0xFC, 0xE7));
                g.fill(new RoundRectangle2D.Double(x + pad, cursor - optSize * 0.95, w - pad * 2, optH - 4, 10, 10));
            }
            g.setColor(correct ? new Color(0x16, 0x65, 0x34) : new Color(0x33, 0x41, 0x3B));
            String label = (char) ('A' + i) + ". " + options.get(i);
            String clipped = om.stringWidth(label) > w - pad * 2 - 16
                    ? label.substring(0, Math.max(1, label.length() - 3)) + "…" : label;
            g.drawString(clipped, (float) (x + pad + 8), (float) (cursor + om.getAscent() * 0.2));
            cursor += optH;
        }
        if (el.explain != null && !el.explain.isBlank() && cursor + optSize * 1.4 < y + h - pad) {
            g.setFont(base.deriveFont(Font.PLAIN, (float) (optSize * 0.86)));
            g.setColor(new Color(0x64, 0x74, 0x8B));
            String explain = "解析：" + el.explain;
            if (explain.length() > 60) {
                explain = explain.substring(0, 60) + "…";
            }
            g.drawString(explain, (float) (x + pad), (float) (cursor + optSize));
        }
    }

    private Path versionPageFile(CoursewareVersion version, int pageNo) {
        if (version == null || version.getDirRef() == null) {
            return null;
        }
        try {
            return storage.pageFile(version.getDirRef(), pageNo);
        } catch (Exception e) {
            return null;
        }
    }

    public Path resolveElementFile(CoursewareScene.Element el, CoursewareVersion version) {
        try {
            if (el.mediaRef != null && !el.mediaRef.isBlank() && version != null && version.getDirRef() != null) {
                Path mediaDir = storage.versionDir(version.getDirRef()).resolve("media").normalize();
                Path file = mediaDir.resolve(el.mediaRef).normalize();
                if (file.startsWith(mediaDir) && Files.isRegularFile(file)) {
                    return file;
                }
            }
            if (el.assetId != null && !el.assetId.isBlank()) {
                return assetService.resolvePath(Long.valueOf(el.assetId));
            }
        } catch (Exception e) {
            log.debug("resolve element file failed: {}", e.getMessage());
        }
        return null;
    }

    private BufferedImage loadImage(Path file) {
        if (file == null || !Files.isRegularFile(file)) {
            return null;
        }
        try {
            return ImageIO.read(file.toFile());
        } catch (Exception e) {
            return null;
        }
    }

    private Color color(String hex, Color fallback) {
        if (hex == null || hex.isBlank()) {
            return fallback;
        }
        String v = hex.trim();
        if (v.startsWith("#")) {
            v = v.substring(1);
        }
        if (v.length() == 3) {
            v = "" + v.charAt(0) + v.charAt(0) + v.charAt(1) + v.charAt(1) + v.charAt(2) + v.charAt(2);
        }
        if (!v.matches("[0-9a-fA-F]{6}")) {
            return fallback;
        }
        try {
            return new Color(Integer.parseInt(v, 16));
        } catch (Exception e) {
            return fallback;
        }
    }
}
