package com.qiming.ai.service;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.RenderingHints;
import java.awt.geom.Ellipse2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * 克隆人视频的模板画面与字幕贴片：用 Java2D 生成透明 PNG，交给 ffmpeg 叠加合成。
 * 这样做可以完全掌控中文字体排版，避免 ffmpeg drawtext 的转义问题。
 */
public final class CloneVideoArt {

    public static final int WIDTH = 720;
    public static final int HEIGHT = 1280;
    /** 字幕底边位置（距顶部像素），上方留给署名条，下方留给水印 */
    private static final int CAPTION_BOTTOM = 1172;

    private CloneVideoArt() {
    }

    /**
     * 模板静态贴片：上下渐变蒙层、装饰元素、模板角标、署名条与水印
     */
    public static void drawOverlay(CloneVideoTemplate.Template template, String presenterName,
                                   Path output, String fontPath) throws IOException {
        BufferedImage image = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = graphics(image);
        String style = template.engineStyle();
        Color accent = color(template.accentColor(), 255);
        Color text = color(template.textColor(), 255);
        Font base = baseFont(fontPath);

        // 顶部轻微压暗 + 底部字幕区压暗，保证文字清晰
        g.setPaint(new GradientPaint(0, 0, new Color(8, 8, 12, 135), 0, 250, new Color(8, 8, 12, 0)));
        g.fillRect(0, 0, WIDTH, 250);
        g.setPaint(new GradientPaint(0, 800, new Color(6, 8, 12, 0), 0, 1130, new Color(6, 8, 12, 188)));
        g.fillRect(0, 800, WIDTH, HEIGHT - 800);
        g.setPaint(new GradientPaint(0, 1130, new Color(6, 8, 12, 188), 0, HEIGHT, new Color(6, 8, 12, 235)));
        g.fillRect(0, 1130, WIDTH, HEIGHT - 1130);

        switch (style) {
            case "advisor" -> drawAdvisor(g, accent, text, base, template.badge());
            case "festival" -> drawFestival(g, accent, text, base, template.badge());
            case "story" -> drawStory(g, accent, text, base, template.badge());
            default -> drawWarm(g, accent, text, base, template.badge());
        }
        drawNameplate(g, accent, text, base, presenterName);
        drawWatermark(g, accent, base);
        g.dispose();
        writePng(image, output);
    }

    /**
     * 单屏字幕贴片：最多两行，半透明深色底 + 白色居中文字
     */
    public static void drawCaption(List<String> lines, Path output, String fontPath, String accentHex)
            throws IOException {
        BufferedImage image = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = graphics(image);
        Font base = baseFont(fontPath);
        Font font = base.deriveFont(Font.PLAIN, 42f);
        g.setFont(font);
        FontMetrics fm = g.getFontMetrics();
        int lineHeight = fm.getHeight() + 6;
        int maxWidth = 0;
        for (String line : lines) {
            maxWidth = Math.max(maxWidth, fm.stringWidth(line));
        }
        int paddingX = 30;
        int paddingY = 18;
        int boxWidth = Math.min(WIDTH - 48, maxWidth + paddingX * 2);
        int boxHeight = lines.size() * lineHeight + paddingY * 2 - 6;
        int boxX = (WIDTH - boxWidth) / 2;
        int boxY = CAPTION_BOTTOM - boxHeight;

        g.setColor(new Color(8, 10, 14, 172));
        g.fill(new RoundRectangle2D.Double(boxX, boxY, boxWidth, boxHeight, 26, 26));
        g.setColor(new Color(255, 255, 255, 34));
        g.setStroke(new BasicStroke(1.2f));
        g.draw(new RoundRectangle2D.Double(boxX + 0.6, boxY + 0.6, boxWidth - 1.2, boxHeight - 1.2, 26, 26));

        g.setColor(new Color(255, 255, 255, 248));
        int y = boxY + paddingY + fm.getAscent();
        for (String line : lines) {
            int x = (WIDTH - fm.stringWidth(line)) / 2;
            g.drawString(line, x, y);
            y += lineHeight;
        }
        // 底部一小段模板主色装饰线，让字幕和模板风格统一
        Color accent = color(accentHex == null ? "#e6b16a" : accentHex, 220);
        g.setColor(accent);
        g.fill(new RoundRectangle2D.Double(WIDTH / 2.0 - 24, CAPTION_BOTTOM + 6, 48, 4, 4, 4));
        g.dispose();
        writePng(image, output);
    }

    private static void drawWarm(Graphics2D g, Color accent, Color text, Font base, String badge) {
        // 暖光光斑
        g.setColor(alpha(accent, 26));
        g.fill(new Ellipse2D.Double(470, 40, 320, 320));
        g.setColor(alpha(accent, 22));
        g.fill(new Ellipse2D.Double(560, 120, 180, 180));
        g.setColor(alpha(accent, 16));
        g.fill(new Ellipse2D.Double(-90, 900, 300, 300));
        g.setColor(alpha(accent, 70));
        g.fill(new Ellipse2D.Double(612, 196, 10, 10));
        g.fill(new Ellipse2D.Double(654, 250, 6, 6));
        g.fill(new Ellipse2D.Double(586, 146, 5, 5));
        drawBadgePill(g, badge, base, text, accent, new Color(18, 14, 12, 128), false);
    }

    private static void drawAdvisor(Graphics2D g, Color accent, Color text, Font base, String badge) {
        // 蓝白清爽的斜向光带 + 右下角光晕
        g.setColor(new Color(125, 211, 252, 26));
        g.fillPolygon(new int[]{380, 720, 720, 520}, new int[]{0, 0, 300, 0}, 4);
        g.setColor(new Color(59, 130, 246, 24));
        g.fillPolygon(new int[]{560, 720, 720}, new int[]{0, 0, 520}, 3);
        g.setColor(new Color(125, 211, 252, 20));
        g.fill(new Ellipse2D.Double(-120, 860, 360, 360));
        drawBadgePill(g, badge, base, new Color(7, 23, 54, 250), accent, new Color(125, 211, 252, 245), true);
    }

    private static void drawFestival(Graphics2D g, Color accent, Color text, Font base, String badge) {
        // 顶部金色光晕与彩屑
        g.setColor(alpha(accent, 26));
        g.fill(new Ellipse2D.Double(160, -140, 400, 400));
        g.setColor(alpha(accent, 18));
        g.fill(new Ellipse2D.Double(90, -60, 540, 360));
        Color[] confetti = {
                alpha(accent, 210), new Color(255, 226, 160, 190), new Color(255, 180, 120, 170),
                new Color(255, 244, 220, 150)
        };
        int[][] dots = {
                {84, 120, 12}, {150, 64, 8}, {232, 104, 6}, {486, 76, 10}, {556, 132, 7}, {622, 88, 13},
                {668, 220, 6}, {56, 260, 6}, {630, 330, 8}, {96, 380, 5}, {588, 430, 5}, {666, 520, 4},
                {70, 640, 4}, {650, 700, 3}, {120, 540, 4}, {604, 620, 4}
        };
        for (int i = 0; i < dots.length; i++) {
            g.setColor(confetti[i % confetti.length]);
            int x = dots[i][0];
            int y = dots[i][1];
            int r = dots[i][2];
            if (i % 3 == 0) {
                g.fill(new RoundRectangle2D.Double(x, y, r * 2, r * 0.8, r * 0.6, r * 0.6));
            } else {
                g.fill(new Ellipse2D.Double(x, y, r * 1.6, r * 1.6));
            }
        }
        // 顶部大标题
        Font titleFont = base.deriveFont(Font.BOLD, 68f);
        g.setFont(titleFont);
        FontMetrics tfm = g.getFontMetrics();
        String title = "节日快乐";
        int titleW = tfm.stringWidth(title);
        int tx = (WIDTH - titleW) / 2;
        int ty = 178;
        g.setColor(new Color(0, 0, 0, 110));
        g.drawString(title, tx + 2, ty + 3);
        g.setColor(accent);
        g.drawString(title, tx, ty);

        g.setFont(base.deriveFont(Font.PLAIN, 24f));
        FontMetrics sfm = g.getFontMetrics();
        int subW = sfm.stringWidth(badge);
        g.setColor(new Color(255, 246, 230, 225));
        g.drawString(badge, (WIDTH - subW) / 2, 224);
        g.setColor(alpha(accent, 170));
        g.fill(new RoundRectangle2D.Double(WIDTH / 2.0 - 34, 242, 68, 3, 3, 3));
    }

    private static void drawStory(Graphics2D g, Color accent, Color text, Font base, String badge) {
        // 清新课堂：右上角弧线与环形装饰
        g.setStroke(new BasicStroke(3f));
        g.setColor(alpha(accent, 55));
        g.drawArc(470, -160, 400, 400, 10, 140);
        g.drawArc(520, -110, 300, 300, 10, 140);
        g.setColor(alpha(accent, 20));
        g.fill(new Ellipse2D.Double(600, 150, 150, 150));
        g.fill(new Ellipse2D.Double(-70, 930, 240, 240));
        // 内层细线边框
        g.setStroke(new BasicStroke(2f));
        g.setColor(new Color(255, 255, 255, 46));
        g.draw(new RoundRectangle2D.Double(22, 22, WIDTH - 44, HEIGHT - 44, 34, 34));
        drawBadgePill(g, badge, base, text, accent, new Color(7, 28, 29, 130), false);
    }

    private static void drawBadgePill(Graphics2D g, String badge, Font base, Color textColor,
                                      Color accent, Color fill, boolean accentFill) {
        Font font = base.deriveFont(Font.PLAIN, 24f);
        g.setFont(font);
        FontMetrics fm = g.getFontMetrics();
        int x = 36;
        int y = 44;
        int height = 48;
        int dot = accentFill ? 0 : 10;
        int gap = accentFill ? 0 : 12;
        int padding = 22;
        int textW = fm.stringWidth(badge);
        int width = padding * 2 + dot + gap + textW;
        g.setColor(fill);
        g.fill(new RoundRectangle2D.Double(x, y, width, height, height, height));
        g.setColor(accentFill ? new Color(125, 211, 252, 250) : alpha(accent, 130));
        g.setStroke(new BasicStroke(1.4f));
        g.draw(new RoundRectangle2D.Double(x + 0.7, y + 0.7, width - 1.4, height - 1.4, height, height));
        if (!accentFill) {
            g.setColor(accent);
            g.fill(new Ellipse2D.Double(x + padding, y + height / 2.0 - 5, 10, 10));
        }
        g.setColor(textColor);
        int tx = x + padding + dot + gap;
        int ty = y + (height - fm.getHeight()) / 2 + fm.getAscent();
        g.drawString(badge, tx, ty);
    }

    private static void drawNameplate(Graphics2D g, Color accent, Color text, Font base, String presenterName) {
        String name = presenterName == null || presenterName.isBlank() ? "启明AI" : presenterName.trim();
        int x = 44;
        int y = 878;
        // 半透明底座，避免亮色背景上署名看不清
        g.setColor(new Color(8, 10, 14, 96));
        g.fill(new RoundRectangle2D.Double(x - 12, y, 344, 86, 22, 22));
        g.setColor(accent);
        g.fill(new RoundRectangle2D.Double(x, y + 14, 6, 58, 6, 6));
        g.setFont(base.deriveFont(Font.BOLD, 38f));
        g.setColor(new Color(0, 0, 0, 90));
        g.drawString(name, x + 24, y + 46);
        g.setColor(new Color(255, 255, 255, 250));
        g.drawString(name, x + 23, y + 45);
        g.setFont(base.deriveFont(Font.PLAIN, 21f));
        g.setColor(alpha(accent, 235));
        g.drawString("启明AI · 数字人口播", x + 24, y + 74);
    }

    private static void drawWatermark(Graphics2D g, Color accent, Font base) {
        String mark = "启明AI · 数字人";
        Font font = base.deriveFont(Font.PLAIN, 20f);
        g.setFont(font);
        FontMetrics fm = g.getFontMetrics();
        int textW = fm.stringWidth(mark);
        int x = WIDTH - 36 - textW;
        int y = 1248;
        g.setColor(alpha(accent, 210));
        g.fill(new Ellipse2D.Double(x - 18, y - 12, 8, 8));
        g.setColor(new Color(255, 255, 255, 168));
        g.drawString(mark, x, y);
    }

    private static Graphics2D graphics(BufferedImage image) {
        Graphics2D g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        return g;
    }

    private static Font baseFont(String configuredPath) {
        java.util.List<String> candidates = new java.util.ArrayList<>();
        if (configuredPath != null && !configuredPath.isBlank()) {
            candidates.add(configuredPath);
        }
        candidates.add("/usr/share/fonts/wqy-microhei/wqy-microhei.ttc");
        candidates.add("/usr/share/fonts/wqy-zenhei/wqy-zenhei.ttc");
        candidates.add("/usr/share/fonts/truetype/wqy/wqy-microhei.ttc");
        candidates.add("C:/Windows/Fonts/msyh.ttc");
        candidates.add("C:/Windows/Fonts/simhei.ttf");
        for (String path : candidates) {
            File file = new File(path);
            if (!file.isFile()) {
                continue;
            }
            try {
                return Font.createFont(Font.TRUETYPE_FONT, file);
            } catch (Exception ignored) {
                // 某些 TTC 字体 Java 无法直接读取，继续尝试字体族名匹配
            }
        }
        try {
            GraphicsEnvironment env = GraphicsEnvironment.getLocalGraphicsEnvironment();
            for (String family : env.getAvailableFontFamilyNames()) {
                String lower = family.toLowerCase();
                if (lower.contains("wenquanyi") || lower.contains("noto sans cjk") || lower.contains("noto serif cjk")
                        || lower.contains("source han") || lower.contains("microsoft yahei") || lower.contains("simhei")
                        || lower.contains("pingfang") || lower.contains("heiti")) {
                    return new Font(family, Font.PLAIN, 1);
                }
            }
        } catch (Exception ignored) {
            // 无图形环境时回退逻辑字体
        }
        return new Font("SansSerif", Font.PLAIN, 1);
    }

    private static Color color(String hex, int fallbackAlpha) {
        try {
            Color parsed = Color.decode(hex.startsWith("#") ? hex : "#" + hex);
            return new Color(parsed.getRed(), parsed.getGreen(), parsed.getBlue(), fallbackAlpha);
        } catch (Exception e) {
            return new Color(230, 177, 106, fallbackAlpha);
        }
    }

    private static Color alpha(Color color, int alpha) {
        return new Color(color.getRed(), color.getGreen(), color.getBlue(), Math.max(0, Math.min(255, alpha)));
    }

    private static void writePng(BufferedImage image, Path output) throws IOException {
        if (output.getParent() != null) {
            Files.createDirectories(output.getParent());
        }
        javax.imageio.ImageIO.write(image, "png", output.toFile());
    }
}
