package com.qiming.ai.courseware;

import com.qiming.ai.common.BizException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 课件转换：PDF 逐页转 JPG；PPT/PPTX 需要服务器安装 LibreOffice，否则提示先导出 PDF。
 * 原文件只做留存，任何接口都不会下发。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CoursewareConvertService {

    private static final int MAX_PAGES = 300;
    private static final int MAX_WIDTH = 1600;

    private final CoursewareStorageService storage;

    @Value("${qiming.courseware.soffice:}")
    private String sofficePath;

    private static final List<String> PDF_EXT = List.of("pdf");
    private static final List<String> OFFICE_EXT = List.of("ppt", "pptx", "pptm", "pps", "ppsx", "key", "odp");
    private static final List<String> IMAGE_EXT = List.of("jpg", "jpeg", "png", "webp");

    private volatile String resolvedSoffice;

    /**
     * 上传并转换，返回临时 token 与页数；创建课件时再用 token 落库
     */
    public ConvertResult convert(MultipartFile file, Long orgId, String token) {
        if (file == null || file.isEmpty()) {
            throw new BizException("请选择要上传的课件文件");
        }
        String original = file.getOriginalFilename() == null ? "courseware.pdf" : file.getOriginalFilename();
        String ext = original.contains(".") ? original.substring(original.lastIndexOf('.') + 1).toLowerCase() : "";
        Path pagesDir = storage.tempPages(token);
        try {
            Files.createDirectories(pagesDir);
            Path source = storage.tempSource(orgId, token, ext.isEmpty() ? "bin" : ext);
            Files.createDirectories(source.getParent());
            try (InputStream in = file.getInputStream()) {
                Files.copy(in, source, StandardCopyOption.REPLACE_EXISTING);
            }
            int pages;
            if (PDF_EXT.contains(ext)) {
                pages = renderPdf(source, pagesDir);
            } else if (IMAGE_EXT.contains(ext)) {
                renderImage(source, pagesDir);
                pages = 1;
            } else if (OFFICE_EXT.contains(ext)) {
                Path pdf = convertToPdf(source, ext);
                pages = renderPdf(pdf, pagesDir);
                try {
                    Files.deleteIfExists(pdf);
                } catch (IOException ignored) {
                    // 临时文件清理失败不影响结果
                }
            } else {
                throw new BizException("仅支持 PDF、PPT/PPTX 与图片（jpg/png）");
            }
            if (pages <= 0) {
                throw new BizException("课件内容为空，未能生成页面");
            }
            return new ConvertResult(token, pages, original);
        } catch (BizException e) {
            storage.deleteDir(pagesDir);
            throw e;
        } catch (Exception e) {
            log.error("courseware convert failed", e);
            storage.deleteDir(pagesDir);
            throw new BizException(500, "课件转换失败：" + e.getMessage());
        }
    }

    public record ConvertResult(String token, int pageCount, String sourceName) {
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

    private void renderImage(Path source, Path pagesDir) throws IOException {
        BufferedImage image = ImageIO.read(source.toFile());
        if (image == null) {
            throw new BizException("图片格式无法识别，请改用 PDF 上传");
        }
        writeJpg(image, pagesDir.resolve("p1.jpg"));
        image.flush();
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
     * PPT 转 PDF：服务器装了 LibreOffice 才可用，否则给出明确提示
     */
    private Path convertToPdf(Path source, String ext) throws IOException, InterruptedException {
        String soffice = resolveSoffice();
        if (soffice == null) {
            throw new BizException("服务器未启用 PPT 在线转换，请把 PPT 另存为 PDF 后再上传（也可直接用 PDF 上课）");
        }
        Path outDir = Files.createTempDirectory("cw-office-");
        ProcessBuilder builder = new ProcessBuilder(soffice, "--headless", "--norestore",
                "--convert-to", "pdf", "--outdir", outDir.toString(), source.toString());
        builder.redirectErrorStream(true);
        Process process = builder.start();
        boolean finished = process.waitFor(180, TimeUnit.SECONDS);
        if (!finished) {
            process.destroyForcibly();
            throw new BizException("PPT 转换超时，请把 " + ext.toUpperCase() + " 另存为 PDF 后再上传");
        }
        if (process.exitValue() != 0) {
            throw new BizException("PPT 转换失败，请把 " + ext.toUpperCase() + " 另存为 PDF 后再上传");
        }
        try (var stream = Files.list(outDir)) {
            Path pdf = stream.filter(p -> p.getFileName().toString().toLowerCase().endsWith(".pdf"))
                    .findFirst().orElse(null);
            if (pdf == null) {
                throw new BizException("PPT 转换失败，请把 " + ext.toUpperCase() + " 另存为 PDF 后再上传");
            }
            Path moved = Files.createTempFile("cw-pdf-", ".pdf");
            Files.move(pdf, moved, StandardCopyOption.REPLACE_EXISTING);
            return moved;
        } finally {
            storage.deleteDir(outDir);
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
