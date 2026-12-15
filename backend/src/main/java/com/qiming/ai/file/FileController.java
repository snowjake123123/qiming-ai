package com.qiming.ai.file;

import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.UserContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 打卡录音等文件上传与回放，按企业隔离目录
 */
@Slf4j
@RestController
@RequestMapping("/api/files")
public class FileController {

    @Value("${qiming.upload-dir:./uploads}")
    private String uploadDir;

    @PostMapping("/upload")
    public Result<Map<String, Object>> upload(@RequestParam("file") MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new BizException("请选择要上传的录音文件");
        }
        if (file.getSize() > 20L * 1024 * 1024) {
            throw new BizException("文件不能超过 20MB");
        }
        Long orgId = UserContext.orgId();
        String original = file.getOriginalFilename() == null ? "audio.webm" : file.getOriginalFilename();
        String ext = original.contains(".") ? original.substring(original.lastIndexOf('.') + 1).toLowerCase() : "webm";
        if (!java.util.List.of("webm", "mp3", "wav", "m4a", "ogg", "mp4", "aac",
                "jpg", "jpeg", "png", "webp", "pdf", "txt").contains(ext)) {
            throw new BizException("仅支持音频、图片（jpg/png/webp）、PDF 与 txt 文件");
        }
        String name = UUID.randomUUID().toString().replace("-", "") + "." + ext;
        try {
            Path dir = Paths.get(uploadDir, String.valueOf(orgId), LocalDate.now().toString())
                    .toAbsolutePath().normalize();
            Files.createDirectories(dir);
            Path target = dir.resolve(name);
            file.transferTo(target.toFile());

            Map<String, Object> view = new LinkedHashMap<>();
            view.put("url", "/api/files/" + orgId + "/" + LocalDate.now() + "/" + name);
            view.put("size", file.getSize());
            view.put("contentType", file.getContentType());
            return Result.ok(view);
        } catch (IOException e) {
            log.error("upload failed", e);
            throw new BizException(500, "录音保存失败：" + e.getMessage());
        }
    }

    @GetMapping("/{orgId}/{date}/{name}")
    public ResponseEntity<Resource> download(@PathVariable String orgId,
                                             @PathVariable String date,
                                             @PathVariable String name) {
        Path path = Paths.get(uploadDir, orgId, date, name).toAbsolutePath().normalize();
        if (!path.toFile().exists()) {
            return ResponseEntity.notFound().build();
        }
        String lower = name.toLowerCase();
        MediaType type = lower.endsWith(".mp3") ? MediaType.parseMediaType("audio/mpeg")
                : lower.endsWith(".wav") ? MediaType.parseMediaType("audio/wav")
                : lower.endsWith(".m4a") ? MediaType.parseMediaType("audio/mp4")
                : lower.endsWith(".mp4") ? MediaType.parseMediaType("video/mp4")
                : lower.endsWith(".ogg") ? MediaType.parseMediaType("audio/ogg")
                : lower.endsWith(".jpg") || lower.endsWith(".jpeg") ? MediaType.IMAGE_JPEG
                : lower.endsWith(".png") ? MediaType.IMAGE_PNG
                : lower.endsWith(".webp") ? MediaType.parseMediaType("image/webp")
                : lower.endsWith(".pdf") ? MediaType.APPLICATION_PDF
                : lower.endsWith(".txt") ? MediaType.parseMediaType("text/plain;charset=UTF-8")
                : MediaType.parseMediaType("audio/webm");
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, "max-age=3600")
                .contentType(type)
                .body(new FileSystemResource(path));
    }
}
