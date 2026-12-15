package com.qiming.ai.controller;

import com.qiming.ai.service.TtsService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 语音朗读：返回 mp3 音频流，前端用 audio 标签直接播放（手机浏览器 / 微信内置浏览器通用）
 */
@RestController
@RequestMapping("/api/tts")
@RequiredArgsConstructor
public class TtsController {

    private final TtsService ttsService;

    @GetMapping("/audio")
    public ResponseEntity<byte[]> audio(@RequestParam("text") String text,
                                        @RequestParam(value = "lang", required = false) String lang) {
        byte[] audio = ttsService.synthesize(text, lang);
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, "public, max-age=86400")
                .contentType(MediaType.parseMediaType("audio/mpeg"))
                .contentLength(audio.length)
                .body(audio);
    }
}
