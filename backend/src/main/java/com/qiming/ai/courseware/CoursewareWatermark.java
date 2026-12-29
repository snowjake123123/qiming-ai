package com.qiming.ai.courseware;

import com.qiming.ai.common.BizException;

import javax.imageio.ImageIO;
import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 服务端烧录水印：每个页图请求都会重新压上「账号编号 + 时间 + 日志编号」，
 * 即使被截图外流也能追溯泄露来源。中文姓名由前端叠加，避免服务器缺中文字体。
 */
public final class CoursewareWatermark {

    private CoursewareWatermark() {
    }

    public static byte[] stamp(Path baseImage, String mark) {
        try {
            BufferedImage source = ImageIO.read(baseImage.toFile());
            if (source == null) {
                throw new BizException(500, "课件页图读取失败");
            }
            return stampImage(source, mark);
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(500, "课件页图生成失败：" + e.getMessage());
        }
    }

    public static byte[] stamp(byte[] imageBytes, String mark) {
        try {
            BufferedImage source = ImageIO.read(new java.io.ByteArrayInputStream(imageBytes));
            if (source == null) {
                throw new BizException(500, "课件页图读取失败");
            }
            return stampImage(source, mark);
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(500, "课件页图生成失败：" + e.getMessage());
        }
    }

    private static byte[] stampImage(BufferedImage source, String mark) {
        try {
            int width = source.getWidth();
            int height = source.getHeight();
            BufferedImage target = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = target.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.drawImage(source, 0, 0, null);

            int fontSize = Math.max(13, width / 46);
            Font font = new Font("SansSerif", Font.BOLD, fontSize);
            g.setFont(font);
            g.rotate(Math.toRadians(-24), width / 2.0, height / 2.0);
            int stepX = Math.max(320, width / 2);
            int stepY = Math.max(150, height / 4);
            for (int y = -height / 2; y < height * 2; y += stepY) {
                for (int x = -width / 2; x < width * 2; x += stepX) {
                    // 先描白色轮廓再压深灰，深浅背景都能看清
                    g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.28f));
                    g.setColor(Color.WHITE);
                    g.drawString(mark, x + 1, y + 1);
                    g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.22f));
                    g.setColor(new Color(40, 48, 46));
                    g.drawString(mark, x, y);
                }
            }
            g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 1f));
            g.rotate(-Math.toRadians(-24), width / 2.0, height / 2.0);

            // 页脚：加重水印，截图可见
            int barHeight = Math.max(22, height / 42);
            g.setColor(new Color(20, 32, 30, 150));
            g.fillRect(0, height - barHeight, width, barHeight);
            g.setColor(new Color(255, 255, 255, 210));
            g.setFont(new Font("SansSerif", Font.PLAIN, Math.max(11, fontSize - 3)));
            g.setStroke(new BasicStroke(1f));
            g.drawString(mark, 14, height - barHeight / 3);
            g.dispose();
            source.flush();

            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(target, "jpg", out);
            target.flush();
            return out.toByteArray();
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(500, "课件页图生成失败：" + e.getMessage());
        }
    }

    public static boolean exists(Path path) {
        return path != null && Files.exists(path);
    }
}
