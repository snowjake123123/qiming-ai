package com.qiming.ai.controller;

import com.qiming.ai.common.BizException;
import com.qiming.ai.service.CloneVideoMediaSigner;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.file.Path;

/**
 * 克隆人视频临时素材读取（供 OmniHuman 等外部服务拉取音频），路径 /api/public/** 不需要登录，
 * 但必须携带 CloneVideoMediaSigner 签发的短期签名 token，且只能读取对应企业目录下的文件。
 */
@RestController
@RequestMapping("/api/public/clone-video")
@RequiredArgsConstructor
public class CloneVideoPublicController {

    private final CloneVideoMediaSigner mediaSigner;

    @GetMapping("/media")
    public ResponseEntity<Resource> media(@RequestParam("token") String token) {
        Path path = mediaSigner.resolve(token);
        if (path == null) {
            throw new BizException(404, "素材链接不存在或已失效");
        }
        String lower = path.getFileName().toString().toLowerCase();
        MediaType type = lower.endsWith(".mp3") ? MediaType.parseMediaType("audio/mpeg")
                : lower.endsWith(".mp4") ? MediaType.parseMediaType("video/mp4")
                : lower.endsWith(".png") ? MediaType.IMAGE_PNG
                : lower.endsWith(".webp") ? MediaType.parseMediaType("image/webp")
                : MediaType.IMAGE_JPEG;
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .contentType(type)
                .body(new FileSystemResource(path));
    }
}
