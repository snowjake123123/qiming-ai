package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.entity.MktCloneVideo;
import com.qiming.ai.mapper.MktCloneVideoMapper;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 克隆人视频生成：照片 + 模板 + 口播文案 → 语音合成 → ffmpeg 合成竖屏口播视频（H.264/AAC）。
 * 生成任务异步执行，状态落库，前端轮询任务状态获取成片。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CloneVideoService {

    private static final int MAX_SCRIPT = 150;
    private static final int MIN_SCRIPT = 6;
    private static final int FPS = 30;
    private static final int OUT_WIDTH = 720;
    private static final int OUT_HEIGHT = 1280;
    private static final double LEAD_SECONDS = 0.25;
    private static final double TAIL_SECONDS = 0.55;
    /** 口播时长预估：免费 TTS 在 spd=4 下约 3.5 字/秒，再加 0.8 秒开场/收尾 */
    private static final double SPEECH_CHARS_PER_SECOND = 3.5;
    private static final double ESTIMATE_BASE_SECONDS = 0.8;
    private static final Pattern DURATION = Pattern.compile("Duration:\\s*(\\d+):(\\d+):(\\d+(?:\\.\\d+)?)");
    private static final Pattern SAMPLE_RATE = Pattern.compile("(\\d+)\\s*Hz");

    private final MktCloneVideoMapper taskMapper;
    private final TtsService ttsService;
    private final OmniHumanClient omniClient;
    private final CloneVideoMediaSigner mediaSigner;
    private final AiQuotaService quotaService;

    @Value("${qiming.upload-dir:./uploads}")
    private String uploadDir;
    @Value("${qiming.clone-video.ffmpeg:/opt/qiming-ai/bin/ffmpeg}")
    private String ffmpegPath;
    @Value("${qiming.clone-video.font:}")
    private String fontPath;
    @Value("${qiming.clone-video.concurrency:2}")
    private int concurrency;
    @Value("${qiming.clone-video.max-seconds:20}")
    private int maxSeconds;
    @Value("${qiming.clone-video.min-seconds:3}")
    private int minSeconds;
    @Value("${qiming.clone-video.max-concurrent-per-user:2}")
    private int maxConcurrentPerUser;
    @Value("${qiming.clone-video.omni-max-concurrent:1}")
    private int omniMaxConcurrent;
    @Value("${qiming.public-base-url:https://www.doudouteng.com/qiming}")
    private String publicBaseUrl;

    /** OmniHuman 账号并发默认 1，用信号量把口型同步任务串行提交，避免触发并发超限错误 */
    private final Semaphore omniSemaphore = new Semaphore(1, true);

    private volatile ExecutorService executor;

    public boolean omniAvailable() {
        return omniClient.available();
    }

    public int maxSeconds() {
        return Math.max(5, Math.min(60, maxSeconds));
    }

    public int minSeconds() {
        return Math.max(2, Math.min(10, minSeconds));
    }

    public int maxConcurrentPerUser() {
        return Math.max(1, Math.min(5, maxConcurrentPerUser));
    }

    public int omniMaxConcurrent() {
        return Math.max(1, Math.min(3, omniMaxConcurrent));
    }

    public List<CloneVideoVoice.Voice> voices() {
        return CloneVideoVoice.all();
    }

    public CloneVideoVoice.Voice voice(String code) {
        CloneVideoVoice.Voice voice = CloneVideoVoice.find(code);
        if (voice == null) {
            throw new BizException("音色不存在，请刷新页面后重新选择");
        }
        return voice;
    }

    /**
     * 按文案预估成片秒数（向上取整）：与渲染时固定输出时长使用同一口径，保证预估时长 = 实际成片时长 = 计费秒数
     */
    public int estimateSeconds(String script) {
        String clean = script == null ? "" : script.trim();
        int chars = clean.codePointCount(0, clean.length());
        int seconds = (int) Math.ceil(chars / SPEECH_CHARS_PER_SECOND + ESTIMATE_BASE_SECONDS);
        return Math.max(minSeconds(), seconds);
    }

    public void validateDuration(String script) {
        int estimated = estimateSeconds(script);
        if (estimated > maxSeconds()) {
            throw new BizException("按当前文案预计成片 " + estimated + " 秒，超过单条视频最长 "
                    + maxSeconds() + " 秒，请缩短口播文案（约 " + maxCharsForLimit() + " 字以内）");
        }
    }

    public int maxCharsForLimit() {
        return (int) Math.floor((maxSeconds() - ESTIMATE_BASE_SECONDS) * SPEECH_CHARS_PER_SECOND);
    }

    public List<CloneVideoTemplate.Template> templates() {
        return CloneVideoTemplate.all();
    }

    public CloneVideoTemplate.Template template(String code) {
        CloneVideoTemplate.Template template = CloneVideoTemplate.find(code);
        if (template == null) {
            throw new BizException("模板不存在，请刷新页面后重新选择");
        }
        return template;
    }

    /**
     * 口播文案：未填时用模板默认文案，并把默认署名替换成用户填写的称呼
     */
    public String resolveScript(CloneVideoTemplate.Template template, String rawScript, String presenterName) {
        String name = presenterName == null || presenterName.isBlank()
                ? template.defaultPresenter() : presenterName.trim();
        String script = rawScript == null ? "" : rawScript.trim();
        if (script.isEmpty()) {
            script = template.defaultScript();
            if (!Objects.equals(name, template.defaultPresenter())) {
                script = script.replace(template.defaultPresenter(), name);
            }
        }
        if (script.length() < MIN_SCRIPT) {
            throw new BizException("口播文案至少写 " + MIN_SCRIPT + " 个字");
        }
        if (script.length() > MAX_SCRIPT) {
            throw new BizException("口播文案最多 " + MAX_SCRIPT + " 个字，太长会影响成片节奏");
        }
        return script;
    }

    public void submit(MktCloneVideo task) {
        Long taskId = task.getId();
        executor().submit(() -> runTask(taskId));
    }

    private ExecutorService executor() {
        if (executor == null) {
            synchronized (this) {
                if (executor == null) {
                    int threads = Math.max(1, Math.min(4, concurrency));
                    executor = Executors.newFixedThreadPool(threads, runnable -> {
                        Thread thread = new Thread(runnable, "clone-video-worker");
                        thread.setDaemon(true);
                        return thread;
                    });
                }
            }
        }
        return executor;
    }

    @PreDestroy
    public void shutdown() {
        ExecutorService current = executor;
        if (current != null) {
            current.shutdownNow();
        }
    }

    /**
     * 服务重启时，正在生成的任务已无法继续，标记失败让用户重新生成，避免永远停在生成中
     */
    @EventListener(ApplicationReadyEvent.class)
    public void recoverInterrupted() {
        try {
            List<MktCloneVideo> stale = taskMapper.selectList(new LambdaQueryWrapper<MktCloneVideo>()
                    .in(MktCloneVideo::getStatus, List.of("PENDING", "GENERATING")));
            for (MktCloneVideo task : stale) {
                task.setStatus("FAILED");
                task.setErrorMsg("服务重启导致生成中断，请重新生成");
                task.setFinishedAt(LocalDateTime.now());
                taskMapper.updateById(task);
                quotaService.release(task.getHoldId(), "服务重启导致生成中断，冻结自动退回");
            }
            if (!stale.isEmpty()) {
                log.info("clone video: {} interrupted tasks marked failed", stale.size());
            }
        } catch (Exception e) {
            log.debug("clone video recovery skipped: {}", e.getMessage());
        }
    }

    private void runTask(Long taskId) {
        MktCloneVideo task = taskMapper.selectById(taskId);
        if (task == null) {
            return;
        }
        try {
            task.setStatus("GENERATING");
            taskMapper.updateById(task);

            RenderResult result = "omni".equalsIgnoreCase(task.getEngine()) ? renderOmni(task) : render(task);

            int actualCredits = task.getEstimatedCredits() == null ? 0 : task.getEstimatedCredits();
            try {
                // 成片输出时长已按预估秒数对齐，这里按成片实际秒数结算，预估值与实扣一致
                actualCredits = quotaService.settle(task.getHoldId(), result.durationSeconds(),
                        "clone_video:" + task.getEngine(), 0, 0, "克隆人视频生成成功，按成片时长结算");
            } catch (Exception billingError) {
                log.warn("clone video settle failed id={}: {}", taskId, billingError.getMessage());
            }
            task.setStatus("DONE");
            task.setAudioUrl(result.audioUrl());
            task.setVideoUrl(result.videoUrl());
            task.setCoverUrl(result.coverUrl());
            task.setDurationSeconds(result.durationSeconds());
            task.setActualCredits(actualCredits);
            task.setErrorMsg(null);
            task.setFinishedAt(LocalDateTime.now());
            taskMapper.updateById(task);
            log.info("clone video done id={} org={} duration={}s estimatedCredits={} actualCredits={}",
                    taskId, task.getOrgId(), result.durationSeconds(), task.getEstimatedCredits(), actualCredits);
        } catch (Exception e) {
            String message = e instanceof BizException ? e.getMessage() : "视频生成失败，请稍后重试";
            log.error("clone video failed id={} org={}: {}", taskId, task.getOrgId(), e.getMessage(), e);
            try {
                task.setStatus("FAILED");
                task.setErrorMsg(truncate(message, 480));
                task.setFinishedAt(LocalDateTime.now());
                taskMapper.updateById(task);
                // 生成失败 / 超时：冻结额度自动退回，不计入已用
                quotaService.release(task.getHoldId(), "视频生成失败自动退回");
            } catch (Exception updateError) {
                log.warn("clone video mark failed error: {}", updateError.getMessage());
            }
        }
    }

    private RenderResult render(MktCloneVideo task) throws Exception {
        CloneVideoTemplate.Template template = template(task.getTemplateCode());
        Path photo = resolveLocalFile(task.getOrgId(), task.getPhotoUrl());
        if (photo == null || !Files.isRegularFile(photo)) {
            throw new BizException("照片文件不存在，请重新上传");
        }
        String script = resolveScript(template, task.getScript(), task.getPresenterName());
        CloneVideoVoice.Voice voice = voice(task.getVoiceCode());
        int targetSeconds = resolveTargetSeconds(task, script);

        String date = LocalDate.now().toString();
        String baseName = UUID.randomUUID().toString().replace("-", "");
        Path orgDir = Paths.get(uploadDir, String.valueOf(task.getOrgId()), date).toAbsolutePath().normalize();
        Files.createDirectories(orgDir);
        double total = targetSeconds;
        double audioSeconds = Math.max(0.8, total - LEAD_SECONDS - TAIL_SECONDS);
        Path audioPath = synthesizeVoiceAudio(script, voice, orgDir, baseName + ".mp3", audioSeconds, false);
        Path videoPath = orgDir.resolve(baseName + ".mp4");

        Path work = Files.createTempDirectory("qm-clone-");
        try {
            Path overlay = work.resolve("overlay.png");
            CloneVideoArt.drawOverlay(template, task.getPresenterName(), overlay, fontPath);

            List<Caption> captions = buildCaptions(script, audioSeconds);
            List<Path> captionFiles = new ArrayList<>();
            for (int i = 0; i < captions.size(); i++) {
                Path captionPath = work.resolve("caption-" + i + ".png");
                CloneVideoArt.drawCaption(captions.get(i).lines(), captionPath, fontPath, template.accentColor());
                captionFiles.add(captionPath);
            }
            log.info("clone video render id={} style={} voice={} audioTarget={}s captions={} total={}s",
                    task.getId(), template.engineStyle(), voice.code(), round2(audioSeconds), captions.size(), total);
            runFfmpeg(photo, overlay, captionFiles, captions, audioPath, videoPath, total, template.engineStyle(), work);
        } finally {
            deleteQuietly(work);
        }

        if (!Files.isRegularFile(videoPath) || Files.size(videoPath) < 10_000) {
            throw new BizException("视频合成失败，请稍后重试");
        }
        String prefix = "/api/files/" + task.getOrgId() + "/" + date + "/";
        return new RenderResult(prefix + baseName + ".mp3", prefix + baseName + ".mp4",
                task.getPhotoUrl(), targetSeconds);
    }

    private int resolveTargetSeconds(MktCloneVideo task, String script) {
        int target = task.getEstimatedSeconds() != null && task.getEstimatedSeconds() > 0
                ? task.getEstimatedSeconds() : estimateSeconds(script);
        if (target > maxSeconds()) {
            throw new BizException("预计成片 " + target + " 秒，超过单条视频最长 " + maxSeconds() + " 秒，请缩短口播文案");
        }
        return target;
    }

    /**
     * 合成并处理音色：先取免费 TTS 原始音频，再按音色音高倍率与目标时长做变调/变速，保证最终音频时长贴近 target 秒。
     */
    private Path synthesizeVoiceAudio(String script, CloneVideoVoice.Voice voice, Path orgDir,
                                      String fileName, double audioTarget, boolean omni) throws Exception {
        byte[] rawBytes = ttsService.synthesize(script, "zh");
        String rawName = "raw-" + UUID.randomUUID().toString().replace("-", "") + ".mp3";
        Path rawPath = orgDir.resolve(rawName);
        Files.write(rawPath, rawBytes);
        Path finalPath = orgDir.resolve(fileName);
        AudioProbe probe = probeAudio(rawPath);
        double rawSeconds = Math.max(0.6, probe.duration());
        double pitch = Math.max(0.75, Math.min(1.25, voice.pitch()));
        double target = Math.max(0.6, audioTarget);
        double tempo = rawSeconds / (pitch * target);
        tempo = Math.max(0.5, Math.min(2.0, tempo));
        boolean samePitch = Math.abs(pitch - 1.0) < 0.01;
        boolean nearLength = Math.abs(rawSeconds - target) <= 0.1;
        if (samePitch && nearLength) {
            try {
                Files.move(rawPath, finalPath, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } catch (Exception e) {
                Files.copy(rawPath, finalPath, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                Files.deleteIfExists(rawPath);
            }
            return finalPath;
        }
        int sampleRate = probe.sampleRate() > 0 ? probe.sampleRate() : 44100;
        int shiftedRate = Math.max(8000, (int) Math.round(sampleRate * pitch));
        String filter = "asetrate=" + shiftedRate + ",aresample=44100,atempo="
                + String.format(Locale.ROOT, "%.3f", tempo);
        Path work = Files.createTempDirectory("qm-clone-audio-");
        try {
            List<String> cmd = new ArrayList<>();
            cmd.add(requireFfmpeg().getAbsolutePath());
            cmd.add("-hide_banner");
            cmd.add("-loglevel");
            cmd.add("error");
            cmd.add("-y");
            cmd.add("-i");
            cmd.add(rawPath.toString());
            cmd.add("-af");
            cmd.add(filter);
            cmd.add("-codec:a");
            cmd.add("libmp3lame");
            cmd.add("-b:a");
            cmd.add("128k");
            cmd.add("-ar");
            cmd.add("44100");
            cmd.add("-ac");
            cmd.add("2");
            cmd.add(finalPath.toString());
            executeFfmpeg(cmd, work, "音色处理失败，请稍后重试");
        } finally {
            deleteQuietly(work);
            try {
                Files.deleteIfExists(rawPath);
            } catch (Exception ignored) {
                // 原始 TTS 临时音频清理失败不影响主流程
            }
        }
        if (!Files.isRegularFile(finalPath) || Files.size(finalPath) < 800) {
            throw new BizException("配音合成失败，请稍后重试");
        }
        return finalPath;
    }

    private record AudioProbe(double duration, int sampleRate) {
    }

    /**
     * 口型同步引擎：TTS 配音 + 用户照片提交火山 OmniHuman 2.0，拿到会说话的视频后
     * 再叠加模板角标、署名、字幕与水印，输出 720x1280 竖屏成片。
     */
    private RenderResult renderOmni(MktCloneVideo task) throws Exception {
        if (!omniClient.available()) {
            throw new BizException("口型同步服务暂不可用，请改用极速模板生成");
        }
        CloneVideoTemplate.Template template = template(task.getTemplateCode());
        Path photo = resolveLocalFile(task.getOrgId(), task.getPhotoUrl());
        if (photo == null || !Files.isRegularFile(photo)) {
            throw new BizException("照片文件不存在，请重新上传");
        }
        String script = resolveScript(template, task.getScript(), task.getPresenterName());
        CloneVideoVoice.Voice voice = voice(task.getVoiceCode());
        int targetSeconds = resolveTargetSeconds(task, script);
        double total = targetSeconds;
        double audioTarget = Math.max(0.8, total - 0.4);
        Path work = Files.createTempDirectory("qm-clone-omni-");
        boolean acquired = false;
        boolean success = false;
        Path audioPath = null;
        try {
            omniSemaphore.acquire();
            acquired = true;

            String date = LocalDate.now().toString();
            String baseName = UUID.randomUUID().toString().replace("-", "");
            Path orgDir = Paths.get(uploadDir, String.valueOf(task.getOrgId()), date).toAbsolutePath().normalize();
            Files.createDirectories(orgDir);
            audioPath = synthesizeVoiceAudio(script, voice, orgDir, baseName + ".mp3", audioTarget, true);
            String audioUrl = "/api/files/" + task.getOrgId() + "/" + date + "/" + baseName + ".mp3";
            String audioPublicUrl = publicAudioUrl(task.getOrgId(), date, baseName + ".mp3");

            String imageBase64 = prepareOmniImage(photo, work);
            String providerTaskId = omniClient.submit(imageBase64, audioPublicUrl);
            task.setProviderTaskId(providerTaskId);
            taskMapper.updateById(task);
            log.info("omni human submitted id={} org={} providerTaskId={} voice={} target={}s",
                    task.getId(), task.getOrgId(), providerTaskId, voice.code(), total);

            String omniVideoUrl = waitOmniVideo(providerTaskId);
            Path rawVideo = work.resolve("omni-raw.mp4");
            omniClient.download(omniVideoUrl, rawVideo);

            Path overlay = work.resolve("overlay.png");
            CloneVideoArt.drawOverlay(template, task.getPresenterName(), overlay, fontPath);
            List<Caption> captions = buildCaptions(script, audioTarget, 0.0);
            List<Path> captionFiles = new ArrayList<>();
            for (int i = 0; i < captions.size(); i++) {
                Path captionPath = work.resolve("caption-" + i + ".png");
                CloneVideoArt.drawCaption(captions.get(i).lines(), captionPath, fontPath, template.accentColor());
                captionFiles.add(captionPath);
            }
            Path videoPath = orgDir.resolve(baseName + ".mp4");
            log.info("omni human render id={} style={} duration={}s captions={}",
                    task.getId(), template.engineStyle(), total, captions.size());
            runFfmpegFromVideo(rawVideo, overlay, captionFiles, captions, audioPath, videoPath, total, work);
            if (!Files.isRegularFile(videoPath) || Files.size(videoPath) < 10_000) {
                throw new BizException("口播视频合成失败，请稍后重试");
            }
            success = true;
            String videoUrl = "/api/files/" + task.getOrgId() + "/" + date + "/" + baseName + ".mp4";
            return new RenderResult(audioUrl, videoUrl, task.getPhotoUrl(), targetSeconds);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BizException(500, "生成任务已中断，请重新生成");
        } finally {
            if (acquired) {
                omniSemaphore.release();
            }
            if (!success && audioPath != null) {
                try {
                    Files.deleteIfExists(audioPath);
                } catch (Exception ignored) {
                    // 失败清理配音临时文件，不影响主流程
                }
            }
            deleteQuietly(work);
        }
    }

    private String publicAudioUrl(Long orgId, String date, String fileName) {
        String relative = orgId + "/" + date + "/" + fileName;
        String token = mediaSigner.sign(orgId, relative);
        return trimSlash(publicBaseUrl) + "/api/public/clone-video/media?token="
                + URLEncoder.encode(token, StandardCharsets.UTF_8);
    }

    private String waitOmniVideo(String providerTaskId) throws InterruptedException {
        long deadline = System.currentTimeMillis() + omniClient.timeoutMinutes() * 60_000L;
        long intervalMs = omniClient.pollSeconds() * 1000L;
        while (System.currentTimeMillis() < deadline) {
            Thread.sleep(intervalMs);
            OmniHumanClient.OmniResult result = omniClient.query(providerTaskId);
            if ("DONE".equals(result.status()) && result.videoUrl() != null && !result.videoUrl().isBlank()) {
                return result.videoUrl();
            }
        }
        throw new BizException("口型同步生成超时，请稍后重试");
    }

    /**
     * OmniHuman 2.0 Base64 传图要求小于 4.7MB：前端压缩过的 JPEG 直接使用，
     * PNG/WebP 或过大的图片在这里转成合适尺寸的 JPEG，避免外部服务拒收。
     */
    private String prepareOmniImage(Path photo, Path work) throws Exception {
        byte[] bytes = Files.readAllBytes(photo);
        String lower = photo.getFileName().toString().toLowerCase();
        boolean direct = (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) && bytes.length <= 3_000_000;
        if (!direct) {
            BufferedImage source = ImageIO.read(photo.toFile());
            if (source == null) {
                throw new BizException("照片格式暂不支持口型同步，请重新上传 JPG 或 PNG 照片");
            }
            int width = source.getWidth();
            int height = source.getHeight();
            double aspect = width / (double) Math.max(1, height);
            if (aspect < 0.4 || aspect > 2.5) {
                throw new BizException("照片比例不太适合口型同步，请换一张正常竖版或横版照片");
            }
            double scale = Math.min(1.0, 1600.0 / Math.max(width, height));
            if (scale == 1.0 && bytes.length > 3_000_000) {
                scale = Math.min(1.0, 1280.0 / Math.max(width, height));
            }
            if (bytes.length > 5_500_000) {
                scale = Math.min(scale, 1024.0 / Math.max(width, height));
            }
            int outW = Math.max(1, (int) Math.round(width * scale));
            int outH = Math.max(1, (int) Math.round(height * scale));
            BufferedImage target = new BufferedImage(outW, outH, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = target.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.setColor(java.awt.Color.WHITE);
            g.fillRect(0, 0, outW, outH);
            g.drawImage(source, 0, 0, outW, outH, null);
            g.dispose();
            Path out = work.resolve("omni-input.jpg");
            ImageIO.write(target, "jpg", out.toFile());
            bytes = Files.readAllBytes(out);
        }
        if (bytes.length > 3_400_000) {
            throw new BizException("照片文件偏大，请换一张清晰一点的正脸照片后重试");
        }
        return Base64.getEncoder().encodeToString(bytes);
    }

    private void runFfmpeg(Path photo, Path overlay, List<Path> captionFiles, List<Caption> captions,
                           Path audioPath, Path videoPath, double total, String style, Path work) throws Exception {
        File bin = requireFfmpeg();
        String duration = timestamp(total);
        int frames = Math.max(1, (int) Math.round(total * FPS));
        List<String> cmd = new ArrayList<>();
        cmd.add(bin.getAbsolutePath());
        cmd.add("-hide_banner");
        cmd.add("-loglevel");
        cmd.add("error");
        cmd.add("-y");
        // 0：用户照片；1：模板贴片；2..n+1：字幕贴片；最后一路：TTS 配音
        cmd.add("-i");
        cmd.add(photo.toString());
        cmd.add("-loop");
        cmd.add("1");
        cmd.add("-framerate");
        cmd.add(String.valueOf(FPS));
        cmd.add("-t");
        cmd.add(duration);
        cmd.add("-i");
        cmd.add(overlay.toString());
        for (Path captionFile : captionFiles) {
            cmd.add("-loop");
            cmd.add("1");
            cmd.add("-framerate");
            cmd.add(String.valueOf(FPS));
            cmd.add("-t");
            cmd.add(duration);
            cmd.add("-i");
            cmd.add(captionFile.toString());
        }
        cmd.add("-i");
        cmd.add(audioPath.toString());

        StringBuilder filter = new StringBuilder();
        filter.append("[0:v]format=rgb24,scale=1296:2304:force_original_aspect_ratio=increase,crop=1296:2304,")
                .append("zoompan=z='1.045+0.035*sin(2*PI*on/240)':x='iw/2-(iw/zoom/2)':y='ih/2-(ih/zoom/2)':d=")
                .append(frames).append(":s=").append(OUT_WIDTH).append("x").append(OUT_HEIGHT).append(":fps=").append(FPS)
                .append(",").append(grade(style)).append(",fade=t=in:st=0:d=0.25,format=yuv420p[v0];");
        String last = "v0";
        filter.append("[v0][1:v]overlay=0:0[v1];");
        last = "v1";
        for (int i = 0; i < captions.size(); i++) {
            Caption caption = captions.get(i);
            String out = "v" + (i + 2);
            filter.append("[").append(last).append("][").append(i + 2).append(":v]overlay=0:0:enable='between(t,")
                    .append(timestamp(caption.start())).append(",").append(timestamp(caption.end())).append(")'[")
                    .append(out).append("];");
            last = out;
        }
        int audioIndex = captionFiles.size() + 2;
        filter.append("[").append(audioIndex).append(":a]adelay=250:all=1,apad=pad_dur=0.8,atrim=start=0:end=")
                .append(duration).append(",asetpts=N/SR/TB[a]");

        cmd.add("-filter_complex");
        cmd.add(filter.toString());
        cmd.add("-map");
        cmd.add("[" + last + "]");
        cmd.add("-map");
        cmd.add("[a]");
        cmd.add("-t");
        cmd.add(duration);
        cmd.add("-r");
        cmd.add(String.valueOf(FPS));
        cmd.add("-c:v");
        cmd.add("libx264");
        cmd.add("-preset");
        cmd.add("veryfast");
        cmd.add("-crf");
        cmd.add("23");
        cmd.add("-pix_fmt");
        cmd.add("yuv420p");
        cmd.add("-movflags");
        cmd.add("+faststart");
        cmd.add("-c:a");
        cmd.add("aac");
        cmd.add("-b:a");
        cmd.add("128k");
        cmd.add("-ar");
        cmd.add("44100");
        cmd.add("-ac");
        cmd.add("2");
        cmd.add(videoPath.toString());
        executeFfmpeg(cmd, work, "视频合成失败，请检查照片后重试");
    }

    /**
     * 口型同步成片叠加模板：输入是 OmniHuman 返回的会说话视频，直接等比裁切到 9:16，
     * 不再做照片推镜，保留真实口型与表情动作，再把模板角标、字幕、水印叠上去。
     */
    private void runFfmpegFromVideo(Path rawVideo, Path overlay, List<Path> captionFiles, List<Caption> captions,
                                    Path audioPath, Path videoPath, double total, Path work) throws Exception {
        File bin = requireFfmpeg();
        String duration = timestamp(total);
        List<String> cmd = new ArrayList<>();
        cmd.add(bin.getAbsolutePath());
        cmd.add("-hide_banner");
        cmd.add("-loglevel");
        cmd.add("error");
        cmd.add("-y");
        // 0：OmniHuman 口型视频；1：模板贴片；2..n+1：字幕贴片；最后一路：TTS 配音
        cmd.add("-i");
        cmd.add(rawVideo.toString());
        cmd.add("-loop");
        cmd.add("1");
        cmd.add("-framerate");
        cmd.add(String.valueOf(FPS));
        cmd.add("-t");
        cmd.add(duration);
        cmd.add("-i");
        cmd.add(overlay.toString());
        for (Path captionFile : captionFiles) {
            cmd.add("-loop");
            cmd.add("1");
            cmd.add("-framerate");
            cmd.add(String.valueOf(FPS));
            cmd.add("-t");
            cmd.add(duration);
            cmd.add("-i");
            cmd.add(captionFile.toString());
        }
        cmd.add("-i");
        cmd.add(audioPath.toString());

        StringBuilder filter = new StringBuilder();
        filter.append("[0:v]scale=").append(OUT_WIDTH).append(":").append(OUT_HEIGHT)
                .append(":force_original_aspect_ratio=increase,crop=").append(OUT_WIDTH).append(":").append(OUT_HEIGHT)
                .append(",fps=").append(FPS)
                // 口型视频比目标时长短时克隆最后一帧补齐，超出时由 -t 截断，保证成片秒数与预估一致
                .append(",tpad=stop_mode=clone:stop_duration=2,trim=duration=").append(duration)
                .append(",setpts=PTS-STARTPTS")
                .append(",eq=contrast=1.02:saturation=1.03,format=yuv420p[v0];");
        String last = "v0";
        filter.append("[v0][1:v]overlay=0:0[v1];");
        last = "v1";
        for (int i = 0; i < captions.size(); i++) {
            Caption caption = captions.get(i);
            String out = "v" + (i + 2);
            filter.append("[").append(last).append("][").append(i + 2).append(":v]overlay=0:0:enable='between(t,")
                    .append(timestamp(caption.start())).append(",").append(timestamp(caption.end())).append(")'[")
                    .append(out).append("];");
            last = out;
        }
        int audioIndex = captionFiles.size() + 2;
        filter.append("[").append(audioIndex).append(":a]apad=pad_dur=0.5,atrim=start=0:end=")
                .append(duration).append(",asetpts=N/SR/TB[a]");

        cmd.add("-filter_complex");
        cmd.add(filter.toString());
        cmd.add("-map");
        cmd.add("[" + last + "]");
        cmd.add("-map");
        cmd.add("[a]");
        cmd.add("-t");
        cmd.add(duration);
        cmd.add("-r");
        cmd.add(String.valueOf(FPS));
        cmd.add("-c:v");
        cmd.add("libx264");
        cmd.add("-preset");
        cmd.add("veryfast");
        cmd.add("-crf");
        cmd.add("23");
        cmd.add("-pix_fmt");
        cmd.add("yuv420p");
        cmd.add("-movflags");
        cmd.add("+faststart");
        cmd.add("-c:a");
        cmd.add("aac");
        cmd.add("-b:a");
        cmd.add("128k");
        cmd.add("-ar");
        cmd.add("44100");
        cmd.add("-ac");
        cmd.add("2");
        cmd.add(videoPath.toString());
        executeFfmpeg(cmd, work, "口播视频合成失败，请稍后重试");
    }

    private File requireFfmpeg() {
        File bin = new File(ffmpegPath);
        if (!bin.canExecute()) {
            throw new BizException(500, "服务器未安装视频合成工具 ffmpeg，请联系管理员");
        }
        return bin;
    }

    private void executeFfmpeg(List<String> cmd, Path work, String failMessage) throws Exception {
        Path logFile = work.resolve("ffmpeg.log");
        Process process = new ProcessBuilder(cmd)
                .redirectErrorStream(true)
                .redirectOutput(logFile.toFile())
                .start();
        boolean finished = process.waitFor(300, TimeUnit.SECONDS);
        if (!finished) {
            process.destroyForcibly();
            throw new BizException("视频合成超时，请稍后重试");
        }
        if (process.exitValue() != 0) {
            log.warn("clone video ffmpeg failed exit={} log={}", process.exitValue(), readTail(logFile, 1200));
            throw new BizException(failMessage);
        }
    }

    private String grade(String style) {
        return switch (style == null ? "" : style) {
            case "advisor" -> "eq=contrast=1.03:saturation=1.03:brightness=0.015,"
                    + "colorbalance=bs=0.05:gs=0.01:rs=-0.02";
            case "festival" -> "eq=contrast=1.03:saturation=1.08:brightness=0.005,"
                    + "colorbalance=rs=0.05:bs=-0.02,vignette=PI/5";
            case "story" -> "eq=contrast=1.02:saturation=1.02:brightness=0.01,"
                    + "colorbalance=gs=0.03:bs=0.03";
            default -> "eq=contrast=1.03:saturation=1.05:brightness=0.01,"
                    + "colorbalance=rs=0.05:gs=0.015:bs=-0.04,vignette=PI/5";
        };
    }

    /**
     * 用 ffmpeg 读取音频时长与采样率（服务器没有独立 ffprobe，解析 ffmpeg -i 输出）
     */
    private AudioProbe probeAudio(Path audioPath) {
        double duration = 6.0;
        int sampleRate = 44100;
        Path logFile = null;
        try {
            logFile = Files.createTempFile("qm-clone-probe-", ".log");
            Process process = new ProcessBuilder(new File(ffmpegPath).getAbsolutePath(),
                    "-hide_banner", "-i", audioPath.toString())
                    .redirectErrorStream(true)
                    .redirectOutput(logFile.toFile())
                    .start();
            process.waitFor(15, TimeUnit.SECONDS);
            String text = Files.readString(logFile, StandardCharsets.UTF_8);
            Matcher matcher = DURATION.matcher(text);
            if (matcher.find()) {
                duration = Integer.parseInt(matcher.group(1)) * 3600.0
                        + Integer.parseInt(matcher.group(2)) * 60.0
                        + Double.parseDouble(matcher.group(3));
            }
            Matcher sr = SAMPLE_RATE.matcher(text);
            if (sr.find()) {
                sampleRate = Integer.parseInt(sr.group(1));
            }
        } catch (Exception e) {
            log.warn("clone video probe audio failed: {}", e.getMessage());
        } finally {
            if (logFile != null) {
                try {
                    Files.deleteIfExists(logFile);
                } catch (Exception ignored) {
                    // 清理临时探测日志失败不影响主流程
                }
            }
        }
        return new AudioProbe(duration, sampleRate);
    }

    /**
     * 把口播文案拆成 1~2 行的短字幕，并按字数比例估算每屏出现时间
     */
    static List<Caption> buildCaptions(String script, double audioSeconds) {
        return buildCaptions(script, audioSeconds, LEAD_SECONDS);
    }

    static List<Caption> buildCaptions(String script, double audioSeconds, double leadSeconds) {
        List<List<String>> groups = buildCaptionGroups(script);
        List<Double> weights = new ArrayList<>();
        double sum = 0;
        for (List<String> group : groups) {
            double weight = 0;
            for (String line : group) {
                weight += Math.max(1, line.replace(" ", "").length());
            }
            weights.add(weight);
            sum += weight;
        }
        List<Caption> captions = new ArrayList<>();
        double cursor = leadSeconds;
        double end = leadSeconds + audioSeconds;
        for (int i = 0; i < groups.size(); i++) {
            double duration = audioSeconds * weights.get(i) / Math.max(1, sum);
            double next = i == groups.size() - 1 ? end : Math.min(end, cursor + duration);
            captions.add(new Caption(groups.get(i), cursor, next));
            cursor = next;
        }
        return captions;
    }

    /**
     * 按句号/问号/感叹号/分号拆句，每句内按逗号停顿分行并最多两行一屏，
     * 避免一屏字幕把上一句和下一句前半截拼在一起。
     */
    static List<List<String>> buildCaptionGroups(String raw) {
        String text = raw == null ? "" : raw.replaceAll("[\\r\\n]+", "。").trim();
        List<List<String>> groups = new ArrayList<>();
        if (text.isEmpty()) {
            groups.add(List.of("大家好"));
            return groups;
        }
        String[] sentences = text.split("(?<=[。！？!?；;])");
        for (String sentence : sentences) {
            String clean = sentence.replaceAll("[，,、：:]", " ")
                    .replaceAll("[。！？!?；;]", " ").replaceAll("\\s+", " ").trim();
            if (clean.isEmpty()) {
                continue;
            }
            List<String> lines = new ArrayList<>();
            StringBuilder current = new StringBuilder();
            for (String phrase : clean.split(" ")) {
                if (phrase.isEmpty()) {
                    continue;
                }
                for (String piece : chunk(phrase, 14)) {
                    if (current.length() == 0) {
                        current.append(piece);
                    } else if (current.length() + 1 + piece.length() <= 14) {
                        current.append(' ').append(piece);
                    } else {
                        lines.add(current.toString());
                        current = new StringBuilder(piece);
                    }
                }
            }
            if (current.length() > 0) {
                lines.add(current.toString());
            }
            int index = 0;
            while (index < lines.size()) {
                List<String> group = new ArrayList<>();
                group.add(lines.get(index));
                if (index + 1 < lines.size()) {
                    group.add(lines.get(index + 1));
                    index += 2;
                } else {
                    index += 1;
                }
                groups.add(group);
            }
        }
        if (groups.isEmpty()) {
            groups.add(List.of("大家好"));
        }
        return groups;
    }

    /**
     * 长句按均分方式断行，避免出现「…从几岁开 / 始比较好」这种把词切开的断行
     */
    private static List<String> chunk(String text, int max) {
        List<String> pieces = new ArrayList<>();
        String rest = text.trim();
        while (rest.length() > max) {
            int count = (int) Math.ceil(rest.length() / (double) max);
            int target = (int) Math.ceil(rest.length() / (double) count);
            int cut = target;
            int space = rest.lastIndexOf(' ', target);
            if (space >= Math.max(2, target / 2) && space <= target + 1) {
                cut = space;
            }
            String head = rest.substring(0, cut).trim();
            if (!head.isEmpty()) {
                pieces.add(head);
            }
            rest = rest.substring(cut).trim();
        }
        if (!rest.isEmpty()) {
            pieces.add(rest);
        }
        return pieces;
    }

    /**
     * 把 /api/files 地址还原为本地上传文件，并限制只能读当前企业目录
     */
    public Path resolveLocalFile(Long orgId, String url) {
        if (orgId == null || url == null || !url.startsWith("/api/files/")) {
            return null;
        }
        try {
            String relative = url.substring("/api/files/".length());
            int query = relative.indexOf('?');
            if (query >= 0) {
                relative = relative.substring(0, query);
            }
            if (!relative.startsWith(orgId + "/")) {
                return null;
            }
            Path base = Paths.get(uploadDir).toAbsolutePath().normalize();
            Path path = base.resolve(relative).normalize();
            Path orgBase = base.resolve(String.valueOf(orgId)).normalize();
            if (!path.startsWith(orgBase)) {
                return null;
            }
            return path;
        } catch (Exception e) {
            return null;
        }
    }

    public void deleteGeneratedFiles(MktCloneVideo task) {
        if (task == null) {
            return;
        }
        for (String url : new String[]{task.getAudioUrl(), task.getVideoUrl()}) {
            Path path = resolveLocalFile(task.getOrgId(), url);
            if (path == null) {
                continue;
            }
            try {
                Files.deleteIfExists(path);
            } catch (Exception e) {
                log.warn("clone video delete file failed {}: {}", path, e.getMessage());
            }
        }
    }

    private static String readTail(Path logFile, int max) {
        try {
            String text = Files.readString(logFile, StandardCharsets.UTF_8);
            return text.length() <= max ? text : text.substring(text.length() - max);
        } catch (Exception e) {
            return "";
        }
    }

    private static void deleteQuietly(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // 临时文件清理失败不影响主流程
                }
            });
        } catch (Exception ignored) {
            // 同上
        }
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private static String timestamp(double seconds) {
        return String.format(Locale.ROOT, "%.2f", seconds);
    }

    private static String truncate(String text, int max) {
        if (text == null) {
            return null;
        }
        return text.length() <= max ? text : text.substring(0, max);
    }

    private static String trimSlash(String value) {
        if (value == null) {
            return "";
        }
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }

    record Caption(List<String> lines, double start, double end) {
    }

    record RenderResult(String audioUrl, String videoUrl, String coverUrl, int durationSeconds) {
    }
}
