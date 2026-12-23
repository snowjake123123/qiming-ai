package com.qiming.ai.courseware;

import com.qiming.ai.common.BizException;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 在线轻编辑新增「文字页」渲染：老师不改本地 PPT，直接输入标题与要点，
 * 服务端生成一张和现有课件同画幅的干净页图，后续仍走派生、审核、基线升级流程。
 */
public final class CoursewarePageRenderer {

    private static final int OUT_WIDTH = 1280;

    private CoursewarePageRenderer() {
    }

    public static void render(Path target, String title, List<String> bullets, int refWidth, int refHeight,
                              String configuredFont) throws Exception {
        double aspect = (refWidth <= 0 || refHeight <= 0) ? 9.0 / 16.0 : refHeight / (double) refWidth;
        aspect = Math.max(0.55, Math.min(1.1, aspect));
        int width = OUT_WIDTH;
        int height = (int) Math.round(width * aspect);

        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);

        // 暖色纸感背景 + 左侧主色装饰条
        g.setColor(new Color(0xF7, 0xF5, 0xEE));
        g.fillRect(0, 0, width, height);
        g.setColor(new Color(0x2C, 0x6E, 0x5A));
        g.fillRect(0, 0, Math.max(10, width / 90), height);
        g.setColor(new Color(0xE7, 0xE0, 0xCF));
        g.fillRect(Math.max(10, width / 90), 0, 4, height);

        Font base = baseFont(configuredFont);
        String safeTitle = title == null || title.isBlank() ? "补充内容" : title.trim();
        int left = Math.max(80, width / 10);

        Font titleFont = base.deriveFont(Font.BOLD, safeTitle.length() > 18 ? 38f : 46f);
        g.setFont(titleFont);
        g.setColor(new Color(0x1F, 0x2D, 0x27));
        List<String> titleLines = wrap(g.getFontMetrics(), safeTitle, width - left * 2, 2);
        int y = 110;
        for (String line : titleLines) {
            g.drawString(line, left, y);
            y += 62;
        }
        // 标题下短装饰线
        g.setColor(new Color(0x2C, 0x6E, 0x5A));
        g.fillRoundRect(left, y - 34, 86, 6, 6, 6);
        y += 30;

        List<String> items = bullets == null ? List.of() : bullets.stream()
                .map(s -> s == null ? "" : s.trim()).filter(s -> !s.isEmpty()).limit(8).toList();
        int bottomLimit = height - 90;
        Font bodyFont = base.deriveFont(Font.PLAIN, 28f);
        g.setFont(bodyFont);
        FontMetrics fm = g.getFontMetrics();
        if (items.isEmpty()) {
            g.setColor(new Color(0x7C, 0x8A, 0x84));
            g.drawString("（空白补充页，可在授课时直接圈画批注）", left, Math.min(bottomLimit - 40, y + 30));
        } else {
            int lineHeight = 46;
            int itemGap = 22;
            int index = 1;
            for (String item : items) {
                if (y + lineHeight > bottomLimit) {
                    break;
                }
                // 圆点 + 序号
                g.setColor(new Color(0x2C, 0x6E, 0x5A));
                g.fillOval(left - 2, y - 20, 12, 12);
                g.setColor(new Color(0x7C, 0x8A, 0x84));
                g.setFont(base.deriveFont(Font.BOLD, 20f));
                g.drawString(String.valueOf(index), left - 42, y - 2);
                g.setFont(bodyFont);
                g.setColor(new Color(0x33, 0x41, 0x3B));
                List<String> lines = wrap(fm, item, width - left * 2 - 24, 4);
                for (String line : lines) {
                    if (y > bottomLimit) {
                        break;
                    }
                    g.drawString(line, left + 24, y);
                    y += lineHeight;
                }
                y += itemGap;
                index += 1;
            }
        }

        // 页脚
        g.setFont(base.deriveFont(Font.PLAIN, 18f));
        g.setColor(new Color(0x9A, 0xA8, 0xA1));
        g.drawString("启明AI · 在线改版补充页", left, height - 36);
        g.dispose();

        if (target.getParent() != null) {
            Files.createDirectories(target.getParent());
        }
        boolean ok = ImageIO.write(image, "jpg", target.toFile());
        image.flush();
        if (!ok || !Files.exists(target) || Files.size(target) == 0) {
            throw new BizException(500, "补充页生成失败，请稍后重试");
        }
    }

    private static List<String> wrap(FontMetrics fm, String text, int maxWidth, int maxLines) {
        List<String> lines = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '\n') {
                lines.add(current.toString());
                current.setLength(0);
                if (lines.size() >= maxLines) {
                    break;
                }
                continue;
            }
            String candidate = current.toString() + ch;
            if (fm.stringWidth(candidate) > maxWidth && current.length() > 0) {
                lines.add(current.toString());
                current.setLength(0);
                if (lines.size() >= maxLines) {
                    break;
                }
            }
            current.append(ch);
        }
        if (current.length() > 0 && lines.size() < maxLines) {
            lines.add(current.toString());
        }
        if (lines.isEmpty()) {
            lines.add("");
        }
        return lines;
    }

    private static Font baseFont(String configuredPath) {
        List<String> candidates = new ArrayList<>();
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
                // 继续尝试字体族名匹配
            }
        }
        try {
            GraphicsEnvironment env = GraphicsEnvironment.getLocalGraphicsEnvironment();
            for (String family : env.getAvailableFontFamilyNames()) {
                String lower = family.toLowerCase();
                if (lower.contains("wenquanyi") || lower.contains("noto sans cjk") || lower.contains("source han")
                        || lower.contains("microsoft yahei") || lower.contains("simhei") || lower.contains("pingfang")) {
                    return new Font(family, Font.PLAIN, 1);
                }
            }
        } catch (Exception ignored) {
            // 回退逻辑字体
        }
        return new Font("SansSerif", Font.PLAIN, 1);
    }
}
