package com.qiming.ai.courseware;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.qiming.ai.common.BizException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 课件转换：PDF / PPT / PPTX / 图片逐页转 JPG；PPTX 同时提取每页文本与内嵌音视频（受控存储）。
 * 原文件只做留存，任何接口都不会下发。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CoursewareConvertService {

    private static final int MAX_PAGES = 300;
    private static final int MAX_WIDTH = 1600;
    private static final long MAX_MEDIA_BYTES = 200L * 1024 * 1024;
    private static final Pattern A_T = Pattern.compile("<a:t[^>]*>([^<]*)</a:t>");
    private static final Pattern RELATIONSHIP = Pattern.compile("<Relationship\\b[^>]*>");

    private final CoursewareStorageService storage;
    private final PptxSceneService pptxSceneService;
    private final ObjectMapper objectMapper;

    @Value("${qiming.courseware.soffice:}")
    private String sofficePath;

    private static final List<String> PDF_EXT = List.of("pdf");
    private static final List<String> OFFICE_EXT = List.of("ppt", "pptx", "pptm", "pps", "ppsx", "key", "odp");
    private static final List<String> IMAGE_EXT = List.of("jpg", "jpeg", "png", "webp");
    private static final Set<String> PLAYABLE_MEDIA_EXT = Set.of(
            "mp4", "m4v", "webm", "mov", "mp3", "m4a", "wav", "ogg", "aac");

    private volatile String resolvedSoffice;

    /**
     * 上传并转换，返回临时 token 与页数；创建课件时再用 token 落库
     */
    public ConvertResult convert(MultipartFile file, Long orgId, String token) {
        if (file == null || file.isEmpty()) {
            throw new BizException("请选择要上传的课件文件");
        }
        String original = file.getOriginalFilename() == null ? "courseware.pdf" : file.getOriginalFilename();
        String ext = original.contains(".") ? original.substring(original.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT) : "";
        Path pagesDir = storage.tempPages(token);
        try {
            Files.createDirectories(pagesDir);
            Path source = storage.tempSource(orgId, token, ext.isEmpty() ? "bin" : ext);
            Files.createDirectories(source.getParent());
            try (InputStream in = file.getInputStream()) {
                Files.copy(in, source, StandardCopyOption.REPLACE_EXISTING);
            }
            int pages;
            CoursewareDocMeta meta = new CoursewareDocMeta();
            if (PDF_EXT.contains(ext)) {
                pages = renderPdf(source, pagesDir);
                meta.pageTexts = extractPdfTexts(source, pages);
            } else if (IMAGE_EXT.contains(ext)) {
                try (InputStream in = Files.newInputStream(source)) {
                    convertImageToPage(in, pagesDir.resolve("p1.jpg"));
                }
                pages = 1;
                meta.pageTexts = new ArrayList<>(List.of(""));
            } else if (OFFICE_EXT.contains(ext)) {
                Path pdf = convertToPdf(source, ext);
                try {
                    pages = renderPdf(pdf, pagesDir);
                } finally {
                    try {
                        Files.deleteIfExists(pdf);
                    } catch (IOException ignored) {
                        // 临时文件清理失败不影响结果
                    }
                }
                if (Set.of("pptx", "pptm", "ppsx").contains(ext)) {
                    extractPptxMeta(source, pagesDir, pages, meta);
                    try {
                        CoursewareScene scene = pptxSceneService.parse(source, pagesDir, pages);
                        if (scene != null && scene.pages != null && scene.pages.size() == pages) {
                            Files.writeString(pagesDir.resolve("scene.json"),
                                    objectMapper.writeValueAsString(scene), StandardCharsets.UTF_8);
                        }
                    } catch (Exception e) {
                        log.warn("pptx editable scene skipped: {}", e.getMessage());
                    }
                } else {
                    meta.pageTexts = new ArrayList<>();
                }
            } else {
                throw new BizException("仅支持 PDF、PPT/PPTX 与图片（jpg/png/webp）");
            }
            if (pages <= 0) {
                throw new BizException("课件内容为空，未能生成页面");
            }
            while (meta.pageTexts.size() < pages) {
                meta.pageTexts.add("");
            }
            if (meta.pageTexts.size() > pages) {
                meta.pageTexts = new ArrayList<>(meta.pageTexts.subList(0, pages));
            }
            Files.writeString(pagesDir.resolve("meta.json"), objectMapper.writeValueAsString(meta), StandardCharsets.UTF_8);
            int mediaCount = meta.media.values().stream().mapToInt(List::size).sum();
            return new ConvertResult(token, pages, original, mediaCount);
        } catch (BizException e) {
            storage.deleteDir(pagesDir);
            throw e;
        } catch (Exception e) {
            log.error("courseware convert failed", e);
            storage.deleteDir(pagesDir);
            throw new BizException(500, "课件转换失败：" + e.getMessage());
        }
    }

    public record ConvertResult(String token, int pageCount, String sourceName, int mediaCount) {
    }

    /**
     * 在线轻编辑：替换/新增页时把单张图片转成标准页图
     */
    public void convertImageToPage(InputStream in, Path target) throws IOException {
        BufferedImage image = ImageIO.read(in);
        if (image == null) {
            throw new BizException("图片格式无法识别，请上传 JPG / PNG / WEBP 图片");
        }
        try {
            writeJpg(image, target);
        } finally {
            image.flush();
        }
    }

    public void deleteTempSource(Long orgId, String token) {
        try {
            Path dir = storage.sourceRoot().resolve(String.valueOf(orgId));
            if (!Files.exists(dir)) {
                return;
            }
            try (var stream = Files.list(dir)) {
                stream.filter(p -> {
                    String name = p.getFileName().toString();
                    return name.startsWith(token + ".");
                }).forEach(p -> {
                    try {
                        Files.deleteIfExists(p);
                    } catch (IOException ignored) {
                        // 忽略
                    }
                });
            }
        } catch (Exception ignored) {
            // 清理失败不影响主流程
        }
    }

    private int renderPdf(Path pdf, Path pagesDir) throws IOException {
        try (PDDocument document = Loader.loadPDF(pdf.toFile())) {
            int total = document.getNumberOfPages();
            if (total > MAX_PAGES) {
                throw new BizException("课件页数不能超过 " + MAX_PAGES + " 页，请拆分后再上传");
            }
            PDFRenderer renderer = new PDFRenderer(document);
            for (int i = 0; i < total; i++) {
                BufferedImage image = renderer.renderImageWithDPI(i, 120, ImageType.RGB);
                writeJpg(image, pagesDir.resolve("p" + (i + 1) + ".jpg"));
                image.flush();
            }
            return total;
        }
    }

    private List<String> extractPdfTexts(Path pdf, int pages) {
        List<String> texts = new ArrayList<>();
        try (PDDocument document = Loader.loadPDF(pdf.toFile())) {
            int total = Math.min(document.getNumberOfPages(), pages);
            for (int i = 1; i <= total; i++) {
                try {
                    PDFTextStripper stripper = new PDFTextStripper();
                    stripper.setStartPage(i);
                    stripper.setEndPage(i);
                    String text = stripper.getText(document).replaceAll("\\s+", " ").trim();
                    texts.add(text.length() > 2000 ? text.substring(0, 2000) : text);
                } catch (Exception e) {
                    texts.add("");
                }
            }
        } catch (Exception e) {
            log.warn("extract pdf text failed: {}", e.getMessage());
        }
        while (texts.size() < pages) {
            texts.add("");
        }
        return texts;
    }

    private void renderImage(Path source, Path pagesDir) throws IOException {
        try (InputStream in = Files.newInputStream(source)) {
            convertImageToPage(in, pagesDir.resolve("p1.jpg"));
        }
    }

    /**
     * 统一转成 RGB 再写 JPG：带透明通道的 PNG 直接写 JPG 会静默失败，页图就丢了
     */
    private void writeJpg(BufferedImage image, Path target) throws IOException {
        BufferedImage scaled = scale(image, MAX_WIDTH);
        BufferedImage rgb = scaled;
        if (scaled.getType() != BufferedImage.TYPE_INT_RGB) {
            rgb = new BufferedImage(scaled.getWidth(), scaled.getHeight(), BufferedImage.TYPE_INT_RGB);
            Graphics2D g = rgb.createGraphics();
            g.setColor(java.awt.Color.WHITE);
            g.fillRect(0, 0, scaled.getWidth(), scaled.getHeight());
            g.drawImage(scaled, 0, 0, null);
            g.dispose();
            scaled.flush();
        }
        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        boolean ok = ImageIO.write(rgb, "jpg", target.toFile());
        if (!ok || !Files.exists(target) || Files.size(target) == 0) {
            throw new BizException(500, "页图生成失败，请换一个文件重试");
        }
        rgb.flush();
    }

    private BufferedImage scale(BufferedImage source, int maxWidth) {
        if (source.getWidth() <= maxWidth) {
            return source;
        }
        double ratio = (double) maxWidth / source.getWidth();
        int width = maxWidth;
        int height = Math.max(1, (int) Math.round(source.getHeight() * ratio));
        BufferedImage target = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = target.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.drawImage(source, 0, 0, width, height, null);
        g.dispose();
        return target;
    }

    /**
     * PPTX 逐页文本 + 内嵌音视频提取：音视频写入受控目录 media/，页关系写入 meta.json，原文件仍不下发
     */
    private void extractPptxMeta(Path source, Path pagesDir, int pages, CoursewareDocMeta meta) {
        try (ZipFile zip = new ZipFile(source.toFile())) {
            List<String> slides = slideOrder(zip);
            meta.pageTexts = new ArrayList<>();
            Path mediaDir = pagesDir.resolve("media");
            Set<String> extracted = new HashSet<>();
            int slideCount = Math.min(slides.size(), pages);
            for (int i = 0; i < slideCount; i++) {
                String slidePath = slides.get(i);
                ZipEntry slideEntry = zip.getEntry(slidePath);
                String xml = slideEntry == null ? "" : readZipEntry(zip, slideEntry);
                String text = extractSlideText(xml);
                meta.pageTexts.add(text.length() > 2000 ? text.substring(0, 2000) : text);

                int slash = slidePath.lastIndexOf('/');
                String slideFile = slidePath.substring(slash + 1);
                String relsPath = slidePath.substring(0, slash + 1) + "_rels/" + slideFile + ".rels";
                ZipEntry relsEntry = zip.getEntry(relsPath);
                if (relsEntry == null) {
                    continue;
                }
                String relsXml = readZipEntry(zip, relsEntry);
                Matcher matcher = RELATIONSHIP.matcher(relsXml);
                List<CoursewareDocMeta.Media> mediaList = new ArrayList<>();
                while (matcher.find()) {
                    String tag = matcher.group();
                    String target = attr(tag, "Target");
                    String mode = attr(tag, "TargetMode");
                    if (target == null || "External".equalsIgnoreCase(mode)) {
                        continue;
                    }
                    String lowerTarget = target.toLowerCase(Locale.ROOT);
                    if (!lowerTarget.contains("media/")) {
                        continue;
                    }
                    String ext = extensionOf(target);
                    if (!PLAYABLE_MEDIA_EXT.contains(ext)) {
                        continue;
                    }
                    String zipPath = resolveZipPath(slidePath, target);
                    ZipEntry mediaEntry = zip.getEntry(zipPath);
                    if (mediaEntry == null || mediaEntry.isDirectory() || mediaEntry.getSize() > MAX_MEDIA_BYTES) {
                        continue;
                    }
                    String baseName = zipPath.substring(zipPath.lastIndexOf('/') + 1);
                    String safeName = baseName.replaceAll("[^A-Za-z0-9._-]", "_");
                    if (safeName.length() > 120) {
                        safeName = safeName.substring(safeName.length() - 120);
                    }
                    if (!extracted.contains(safeName)) {
                        Files.createDirectories(mediaDir);
                        Path out = mediaDir.resolve(safeName).normalize();
                        if (!out.startsWith(mediaDir.normalize())) {
                            continue;
                        }
                        try (InputStream in = zip.getInputStream(mediaEntry)) {
                            Files.copy(in, out, StandardCopyOption.REPLACE_EXISTING);
                        }
                        extracted.add(safeName);
                    }
                    String kind = isVideo(ext) ? "video" : "audio";
                    mediaList.add(new CoursewareDocMeta.Media(safeName, "media/" + safeName,
                            kind, mediaMime(ext), baseName));
                    if (mediaList.size() >= 30) {
                        break;
                    }
                }
                if (!mediaList.isEmpty()) {
                    meta.media.put(String.valueOf(i + 1), mediaList);
                }
            }
        } catch (Exception e) {
            log.warn("extract pptx meta failed: {}", e.getMessage());
        }
    }

    private List<String> slideOrder(ZipFile zip) {
        List<String> ordered = new ArrayList<>();
        try {
            ZipEntry pres = zip.getEntry("ppt/presentation.xml");
            ZipEntry rels = zip.getEntry("ppt/_rels/presentation.xml.rels");
            if (pres != null && rels != null) {
                String presXml = readZipEntry(zip, pres);
                String relsXml = readZipEntry(zip, rels);
                Map<String, String> relTargets = new HashMap<>();
                Matcher rm = RELATIONSHIP.matcher(relsXml);
                while (rm.find()) {
                    String tag = rm.group();
                    String id = attr(tag, "Id");
                    String target = attr(tag, "Target");
                    if (id != null && target != null) {
                        relTargets.put(id, target);
                    }
                }
                Matcher sm = Pattern.compile("<p:sldId\\b[^>]*>").matcher(presXml);
                while (sm.find()) {
                    String rid = attr(sm.group(), "r:id");
                    String target = rid == null ? null : relTargets.get(rid);
                    if (target == null) {
                        continue;
                    }
                    String path = normalizeTarget("ppt", target);
                    if (zip.getEntry(path) != null && !ordered.contains(path)) {
                        ordered.add(path);
                    }
                }
            }
        } catch (Exception e) {
            log.debug("pptx slide order fallback: {}", e.getMessage());
        }
        if (ordered.isEmpty()) {
            List<String> numeric = new ArrayList<>();
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                if (name.matches("ppt/slides/slide\\d+\\.xml")) {
                    numeric.add(name);
                }
            }
            numeric.sort(Comparator.comparingInt(n -> {
                Matcher m = Pattern.compile("slide(\\d+)").matcher(n);
                return m.find() ? Integer.parseInt(m.group(1)) : 0;
            }));
            ordered.addAll(numeric);
        }
        return ordered;
    }

    private String extractSlideText(String xml) {
        List<String> parts = new ArrayList<>();
        Matcher matcher = A_T.matcher(xml);
        while (matcher.find()) {
            String text = unescapeXml(matcher.group(1)).trim();
            if (!text.isEmpty()) {
                parts.add(text);
            }
        }
        return String.join(" ", parts);
    }

    private String readZipEntry(ZipFile zip, ZipEntry entry) {
        try (InputStream in = zip.getInputStream(entry)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    private String attr(String tag, String name) {
        Matcher matcher = Pattern.compile(name.replace(":", "\\:") + "\\s*=\\s*\"([^\"]*)\"").matcher(tag);
        return matcher.find() ? unescapeXml(matcher.group(1)) : null;
    }

    private String resolveZipPath(String slidePath, String target) {
        String base = slidePath.contains("/") ? slidePath.substring(0, slidePath.lastIndexOf('/')) : "";
        return normalizeTarget(base, target);
    }

    private String normalizeTarget(String base, String target) {
        String path = target.startsWith("/") ? target.substring(1) : (base.isEmpty() ? target : base + "/" + target);
        String normalized = Paths.get(path).normalize().toString().replace('\\', '/');
        while (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        return normalized;
    }

    private String extensionOf(String path) {
        int dot = path.lastIndexOf('.');
        int slash = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
        if (dot <= slash || dot == path.length() - 1) {
            return "";
        }
        return path.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private boolean isVideo(String ext) {
        return Set.of("mp4", "m4v", "webm", "mov").contains(ext);
    }

    private String mediaMime(String ext) {
        return switch (ext) {
            case "mp4" -> "video/mp4";
            case "m4v" -> "video/x-m4v";
            case "webm" -> "video/webm";
            case "mov" -> "video/quicktime";
            case "mp3" -> "audio/mpeg";
            case "m4a" -> "audio/mp4";
            case "wav" -> "audio/wav";
            case "ogg" -> "audio/ogg";
            case "aac" -> "audio/aac";
            default -> "application/octet-stream";
        };
    }

    private String unescapeXml(String value) {
        return value.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&apos;", "'");
    }

    /**
     * PPT 转 PDF：服务器安装了 LibreOffice 才可用；每次转换使用独立 profile，避免并发锁冲突
     */
    private Path convertToPdf(Path source, String ext) throws IOException, InterruptedException {
        String soffice = resolveSoffice();
        if (soffice == null) {
            throw new BizException("服务器尚未启用 PPT 在线转换，请把 PPT 另存为 PDF 后再上传（也可直接用 PDF 上课）");
        }
        Path outDir = Files.createTempDirectory("cw-office-");
        Path profileDir = Files.createTempDirectory("cw-lo-profile-");
        try {
            List<String> command = new ArrayList<>(List.of(
                    soffice, "--headless", "--norestore", "--nologo", "--nolockcheck",
                    "-env:UserInstallation=" + profileDir.toUri(),
                    "--convert-to", "pdf", "--outdir", outDir.toString(), source.toString()));
            ProcessBuilder builder = new ProcessBuilder(command);
            builder.redirectErrorStream(true);
            Process process = builder.start();
            boolean finished = process.waitFor(240, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                throw new BizException("PPT 转换超时，文件可能过大，请精简后重试或另存为 PDF 上传");
            }
            if (process.exitValue() != 0) {
                throw new BizException("PPT 转换失败，请检查文件是否损坏，或另存为 PDF 后上传");
            }
            try (var stream = Files.list(outDir)) {
                Path pdf = stream.filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".pdf"))
                        .findFirst().orElse(null);
                if (pdf == null) {
                    throw new BizException("PPT 转换失败，请检查文件是否损坏，或另存为 PDF 后上传");
                }
                Path moved = Files.createTempFile("cw-pdf-", ".pdf");
                Files.move(pdf, moved, StandardCopyOption.REPLACE_EXISTING);
                return moved;
            }
        } finally {
            storage.deleteDir(outDir);
            storage.deleteDir(profileDir);
        }
    }

    private String resolveSoffice() {
        if (resolvedSoffice != null) {
            return resolvedSoffice.isEmpty() ? null : resolvedSoffice;
        }
        synchronized (this) {
            if (resolvedSoffice != null) {
                return resolvedSoffice.isEmpty() ? null : resolvedSoffice;
            }
            String configured = sofficePath == null ? "" : sofficePath.trim();
            if (!configured.isEmpty() && Files.isExecutable(Path.of(configured))) {
                resolvedSoffice = configured;
                return resolvedSoffice;
            }
            for (String candidate : List.of("/usr/bin/soffice", "/usr/local/bin/soffice",
                    "/opt/libreoffice/program/soffice", "soffice")) {
                try {
                    Process process = new ProcessBuilder("bash", "-lc", "command -v " + candidate)
                            .redirectErrorStream(true).start();
                    String output = new String(process.getInputStream().readAllBytes()).trim();
                    process.waitFor(5, TimeUnit.SECONDS);
                    if (!output.isEmpty()) {
                        resolvedSoffice = output.split("\\R")[0].trim();
                        log.info("soffice found: {}", resolvedSoffice);
                        return resolvedSoffice;
                    }
                } catch (Exception ignored) {
                    // 继续尝试下一个路径
                }
            }
            resolvedSoffice = "";
            return null;
        }
    }
}
