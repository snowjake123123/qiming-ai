package com.qiming.ai.service;

import com.qiming.ai.common.BizException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/**
 * 语音朗读（听写发音、语音问答题目与点评）：
 * 手机浏览器与微信内置浏览器普遍没有 speechSynthesis，改为服务端合成 mp3，
 * 前端用 HTML5 audio 播放，任何手机浏览器都能出声。
 * 英文单词走有道词典发音，中文与长句走百度翻译发音，均为女声；合成结果落盘缓存复用。
 */
@Slf4j
@Service
public class TtsService {

    private static final int MIN_BYTES = 1200;
    private static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/122.0 Safari/537.36";

    @Value("${qiming.tts.enabled:true}")
    private boolean enabled;
    @Value("${qiming.tts.youdao-endpoint:https://dict.youdao.com/dictvoice}")
    private String youdaoEndpoint;
    @Value("${qiming.tts.baidu-endpoint:https://fanyi.baidu.com/gettts}")
    private String baiduEndpoint;
    @Value("${qiming.tts.max-chars:240}")
    private int maxChars;
    @Value("${qiming.upload-dir:./uploads}")
    private String uploadDir;

    private volatile HttpClient httpClient;

    public boolean available() {
        return enabled;
    }

    /**
     * 合成 mp3，命中磁盘缓存时零等待
     */
    public byte[] synthesize(String rawText, String lang) {
        if (!enabled) {
            throw new BizException(501, "语音朗读未开启，请联系管理员");
        }
        String text = normalize(rawText);
        if (text.isEmpty()) {
            throw new BizException("没有可以朗读的内容");
        }
        String safeLang = resolveLang(text, lang);
        Path cache = cachePath(text, safeLang);
        if (cache != null && Files.exists(cache)) {
            try {
                byte[] cached = Files.readAllBytes(cache);
                if (cached.length > MIN_BYTES) {
                    return cached;
                }
            } catch (Exception e) {
                log.warn("tts cache read failed: {}", e.getMessage());
            }
        }
        byte[] audio = download(text, safeLang);
        if (cache != null) {
            try {
                Files.createDirectories(cache.getParent());
                Files.write(cache, audio);
            } catch (Exception e) {
                log.warn("tts cache write failed: {}", e.getMessage());
            }
        }
        return audio;
    }

    /**
     * 去掉 Markdown 与多余空白，超长时在标点处截断，避免朗读念出符号
     */
    private String normalize(String text) {
        if (text == null) {
            return "";
        }
        String value = text.replaceAll("[*#>`_~\\[\\]]", " ").replaceAll("\\s+", " ").trim();
        int limit = Math.max(40, maxChars);
        if (value.length() <= limit) {
            return value;
        }
        String cut = value.substring(0, limit);
        int last = Math.max(cut.lastIndexOf('。'), Math.max(cut.lastIndexOf('！'),
                Math.max(cut.lastIndexOf('？'), Math.max(cut.lastIndexOf('.'), cut.lastIndexOf('!')))));
        if (last >= limit / 2) {
            return cut.substring(0, last + 1);
        }
        return cut;
    }

    private String resolveLang(String text, String lang) {
        if ("zh".equalsIgnoreCase(lang) || "en".equalsIgnoreCase(lang)) {
            return lang.toLowerCase();
        }
        return text.codePoints().anyMatch(cp -> Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN)
                ? "zh" : "en";
    }

    private byte[] download(String text, String lang) {
        String encoded = URLEncoder.encode(text, StandardCharsets.UTF_8);
        List<String> urls = new ArrayList<>();
        if ("zh".equals(lang)) {
            urls.add(baiduEndpoint + "?lan=zh&spd=4&source=web&text=" + encoded);
            if (text.length() <= 30) {
                urls.add(youdaoEndpoint + "?le=zh&audio=" + encoded);
            }
        } else {
            if (text.length() <= 30) {
                urls.add(youdaoEndpoint + "?type=2&audio=" + encoded);
            }
            urls.add(baiduEndpoint + "?lan=en&spd=4&source=web&text=" + encoded);
            urls.add(youdaoEndpoint + "?type=2&audio=" + encoded);
        }
        for (String url : urls) {
            try {
                HttpRequest request = HttpRequest.newBuilder()
                        .uri(URI.create(url))
                        .timeout(Duration.ofSeconds(12))
                        .header("User-Agent", UA)
                        .header("Accept", "audio/mpeg,*/*")
                        .header("Accept-Language", "zh-CN,zh;q=0.9")
                        .header("Referer", "https://" + host(url) + "/")
                        .GET()
                        .build();
                HttpResponse<byte[]> response = client().send(request, HttpResponse.BodyHandlers.ofByteArray());
                byte[] body = response.body();
                if (response.statusCode() == 200 && isMp3(body)) {
                    return body;
                }
                log.warn("tts provider rejected: {} -> {} / {} bytes",
                        host(url), response.statusCode(), body == null ? 0 : body.length);
            } catch (Exception e) {
                log.warn("tts provider failed: {} -> {}", host(url), e.getMessage());
            }
        }
        throw new BizException(502, "语音合成失败，请检查网络后重试");
    }

    private boolean isMp3(byte[] body) {
        if (body == null || body.length <= MIN_BYTES) {
            return false;
        }
        if (body[0] == 'I' && body[1] == 'D' && body[2] == '3') {
            return true;
        }
        return (body[0] & 0xFF) == 0xFF && (body[1] & 0xE0) == 0xE0;
    }

    private String host(String url) {
        try {
            return URI.create(url).getHost();
        } catch (Exception e) {
            return "tts";
        }
    }

    private Path cachePath(String text, String lang) {
        try {
            String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1")
                    .digest((lang + "|" + text).getBytes(StandardCharsets.UTF_8)));
            Path dir = Paths.get(uploadDir, "tts").toAbsolutePath().normalize();
            return dir.resolve(hash + ".mp3");
        } catch (Exception e) {
            log.warn("tts cache path failed: {}", e.getMessage());
            return null;
        }
    }

    private HttpClient client() {
        if (httpClient == null) {
            synchronized (this) {
                if (httpClient == null) {
                    httpClient = HttpClient.newBuilder()
                            .connectTimeout(Duration.ofSeconds(8))
                            // 部分免费 TTS 源对 HTTP/2 升级不兼容（会返回 503 或错误页），固定 HTTP/1.1 更稳定
                            .version(HttpClient.Version.HTTP_1_1)
                            .followRedirects(HttpClient.Redirect.NORMAL)
                            .build();
                }
            }
        }
        return httpClient;
    }
}
