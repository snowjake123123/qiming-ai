package com.qiming.ai.service;

import org.springframework.stereotype.Component;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 克隆人视频照片质量前置检测：分辨率、亮度/曝光、清晰度（拉普拉斯方差）、
 * 正脸区域（肤色占比与位置）和背景杂乱程度（边缘密度）等轻量启发式评估。
 * 结果用于生成前提示，严重不达标时由后端拦截，避免调用昂贵的口型同步额度后出废片。
 */
@Component
public class CloneVideoPhotoAnalyzer {

    public record Issue(String code, String label, String advice, boolean blocking) {
    }

    public record PhotoQuality(String level, int score, int width, int height,
                               double brightness, double sharpness, String summary, List<Issue> issues) {
    }

    private static final int ANALYSIS_MAX_SIDE = 320;

    public PhotoQuality analyze(Path photo) {
        List<Issue> issues = new ArrayList<>();
        if (photo == null || !Files.isRegularFile(photo)) {
            issues.add(new Issue("file_missing", "照片文件不存在", "请重新上传或拍摄一张正脸照片", true));
            return build("FAIL", 0, 0, 0, 0, 0, "无法读取照片，请重新上传", issues);
        }
        BufferedImage source;
        try {
            source = ImageIO.read(photo.toFile());
        } catch (Exception e) {
            source = null;
        }
        if (source == null) {
            issues.add(new Issue("unreadable", "照片无法读取", "请换一张 JPG / PNG 格式的照片", true));
            return build("FAIL", 0, 0, 0, 0, 0, "无法读取照片，请换一张 JPG 或 PNG 照片", issues);
        }
        int width = source.getWidth();
        int height = source.getHeight();
        int shortSide = Math.min(width, height);

        if (shortSide < 360) {
            issues.add(new Issue("resolution_low", "照片分辨率过低（" + width + "×" + height + "）",
                    "请重新拍摄或上传短边至少 720 像素的清晰正脸照", true));
        } else if (shortSide < 640) {
            issues.add(new Issue("resolution_warn", "照片分辨率偏低（" + width + "×" + height + "）",
                    "建议使用更高清的原图，成片面部细节会更清楚", false));
        }
        double aspect = width / (double) Math.max(1, height);
        if (aspect < 0.35 || aspect > 2.8) {
            issues.add(new Issue("aspect_bad", "照片比例过于狭长",
                    "建议使用竖版 3:4 或 9:16 的半身 / 正脸照片", true));
        } else if (aspect < 0.45 || aspect > 2.2) {
            issues.add(new Issue("aspect_warn", "照片比例不太适合竖屏成片",
                    "建议裁剪为竖版 3:4 或 9:16，让面部更突出", false));
        }

        BufferedImage small = scaleForAnalysis(source);
        int w = small.getWidth();
        int h = small.getHeight();
        double[] lum = new double[w * h];
        double sum = 0;
        double dark = 0;
        double bright = 0;
        int skinCount = 0;
        int minX = w;
        int minY = h;
        int maxX = -1;
        int maxY = -1;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int rgb = small.getRGB(x, y);
                int r = (rgb >> 16) & 0xFF;
                int g = (rgb >> 8) & 0xFF;
                int b = rgb & 0xFF;
                double l = 0.299 * r + 0.587 * g + 0.114 * b;
                lum[y * w + x] = l;
                sum += l;
                if (l < 45) {
                    dark++;
                }
                if (l > 235) {
                    bright++;
                }
                if (isSkin(r, g, b)) {
                    skinCount++;
                    minX = Math.min(minX, x);
                    minY = Math.min(minY, y);
                    maxX = Math.max(maxX, x);
                    maxY = Math.max(maxY, y);
                }
            }
        }
        int total = Math.max(1, w * h);
        double average = sum / total;
        double darkRatio = dark / total;
        double brightRatio = bright / total;
        if (average < 28 || darkRatio > 0.78) {
            issues.add(new Issue("too_dark", "照片光线过暗", "请面对窗户或补光灯拍摄，避免背光、阴影遮脸", true));
        } else if (average < 55 || darkRatio > 0.55) {
            issues.add(new Issue("dark_warn", "照片光线偏暗", "正对光源拍摄，让面部轮廓更清晰", false));
        }
        if (average > 232 || brightRatio > 0.72) {
            issues.add(new Issue("too_bright", "照片过曝 / 反光过强", "避免强光直射或逆光，换到柔和均匀的光线下拍摄", true));
        } else if (average > 208 || brightRatio > 0.5) {
            issues.add(new Issue("bright_warn", "照片光线偏亮", "稍微避开强光直射，面部层次会更自然", false));
        }

        double sharpness = laplacianVariance(lum, w, h);
        if (sharpness < 6.0) {
            issues.add(new Issue("blur_bad", "照片明显模糊或对比度过低", "请重新对焦拍摄，保持手机稳定、光线充足", true));
        } else if (sharpness < 25.0) {
            issues.add(new Issue("blur_warn", "照片清晰度偏低", "建议凑近一点并点击屏幕对焦，避免手抖或美颜过度", false));
        }

        double skinRatio = skinCount / (double) total;
        int faceW = maxX >= minX ? maxX - minX + 1 : 0;
        int faceH = maxY >= minY ? maxY - minY + 1 : 0;
        if (skinRatio < 0.012 || faceW < w * 0.12 || faceH < h * 0.1) {
            issues.add(new Issue("face_not_found", "未检测到清晰正脸",
                    "请正对镜头拍半身或大头照，避免侧脸、低头、口罩遮挡或多人合影", false));
        } else {
            double centerX = (minX + maxX) / 2.0 / w;
            double centerY = (minY + maxY) / 2.0 / h;
            if (Math.abs(centerX - 0.5) > 0.22 || centerY < 0.1 || centerY > 0.78) {
                issues.add(new Issue("face_off_center", "人脸偏离画面中心",
                        "让面部位于画面中间偏上，头顶留少量空间，不要切到下巴", false));
            }
            if (skinRatio > 0.55) {
                issues.add(new Issue("face_too_close", "面部占比过大或背景被遮挡",
                        "稍微拉远一点拍到肩膀以上，避免只拍脸部特写", false));
            }
        }

        double borderEdge = borderEdgeDensity(lum, w, h);
        if (borderEdge > 30.0) {
            issues.add(new Issue("background_busy", "背景可能比较杂乱",
                    "建议选择纯色墙面或干净简洁的背景，避免杂物、强对比色块和路人", false));
        }

        boolean blocking = issues.stream().anyMatch(Issue::blocking);
        int warnCount = (int) issues.stream().filter(issue -> !issue.blocking()).count();
        int blockCount = (int) issues.stream().filter(Issue::blocking).count();
        int score = Math.max(5, 100 - blockCount * 45 - warnCount * 12);
        String level = blocking ? "FAIL" : (issues.isEmpty() ? "PASS" : "WARN");
        String summary = switch (level) {
            case "PASS" -> "照片质量良好，可以生成数字人口播视频";
            case "WARN" -> "照片基本可用，但以下问题可能影响成片效果，建议调整后效果更好";
            default -> "照片质量不达标，请按提示重新拍摄或上传";
        };
        return build(level, score, width, height, round2(average), round2(sharpness), summary, issues);
    }

    private PhotoQuality build(String level, int score, int width, int height, double brightness,
                               double sharpness, String summary, List<Issue> issues) {
        return new PhotoQuality(level, score, width, height, brightness, sharpness, summary, issues);
    }

    private BufferedImage scaleForAnalysis(BufferedImage source) {
        int maxSide = Math.max(source.getWidth(), source.getHeight());
        double scale = Math.min(1.0, ANALYSIS_MAX_SIDE / (double) Math.max(1, maxSide));
        int w = Math.max(1, (int) Math.round(source.getWidth() * scale));
        int h = Math.max(1, (int) Math.round(source.getHeight() * scale));
        BufferedImage target = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = target.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.setColor(java.awt.Color.WHITE);
        g.fillRect(0, 0, w, h);
        g.drawImage(source, 0, 0, w, h, null);
        g.dispose();
        return target;
    }

    private boolean isSkin(int r, int g, int b) {
        if (r < 95 || g < 40 || b < 20) {
            return false;
        }
        int max = Math.max(r, Math.max(g, b));
        int min = Math.min(r, Math.min(g, b));
        if (max - min < 15 || Math.abs(r - g) < 15 || r <= g || r <= b) {
            return false;
        }
        int y = (int) (0.299 * r + 0.587 * g + 0.114 * b);
        int cb = 128 + (int) (-0.168736 * r - 0.331264 * g + 0.5 * b);
        int cr = 128 + (int) (0.5 * r - 0.418688 * g - 0.081312 * b);
        return y > 60 && cb >= 77 && cb <= 130 && cr >= 133 && cr <= 178;
    }

    private double laplacianVariance(double[] lum, int w, int h) {
        if (w < 3 || h < 3) {
            return 0;
        }
        double sum = 0;
        double sumSq = 0;
        int count = 0;
        for (int y = 1; y < h - 1; y++) {
            for (int x = 1; x < w - 1; x++) {
                int i = y * w + x;
                double lap = 4 * lum[i] - lum[i - 1] - lum[i + 1] - lum[i - w] - lum[i + w];
                sum += lap;
                sumSq += lap * lap;
                count++;
            }
        }
        if (count == 0) {
            return 0;
        }
        double mean = sum / count;
        return Math.max(0, sumSq / count - mean * mean);
    }

    private double borderEdgeDensity(double[] lum, int w, int h) {
        if (w < 4 || h < 4) {
            return 0;
        }
        int borderX = Math.max(2, (int) Math.round(w * 0.16));
        int borderY = Math.max(2, (int) Math.round(h * 0.16));
        double total = 0;
        int count = 0;
        for (int y = 1; y < h - 1; y++) {
            for (int x = 1; x < w - 1; x++) {
                boolean border = x < borderX || x >= w - borderX || y < borderY || y >= h - borderY;
                if (!border) {
                    continue;
                }
                int i = y * w + x;
                double gx = Math.abs(lum[i + 1] - lum[i - 1]);
                double gy = Math.abs(lum[i + w] - lum[i - w]);
                total += gx + gy;
                count++;
            }
        }
        return count == 0 ? 0 : total / count;
    }

    private double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}
