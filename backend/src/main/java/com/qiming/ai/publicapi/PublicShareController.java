package com.qiming.ai.publicapi;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.entity.Checkin;
import com.qiming.ai.entity.Feedback;
import com.qiming.ai.entity.Org;
import com.qiming.ai.entity.Student;
import com.qiming.ai.mapper.CheckinMapper;
import com.qiming.ai.mapper.FeedbackMapper;
import com.qiming.ai.mapper.OrgMapper;
import com.qiming.ai.mapper.StudentMapper;
import com.qiming.ai.service.AsrService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 家长查看链接：老师确认点评/反馈后生成 token，家长免登录只读
 */
@Slf4j
@RestController
@RequestMapping("/api/public")
@RequiredArgsConstructor
public class PublicShareController {

    private final CheckinMapper checkinMapper;
    private final FeedbackMapper feedbackMapper;
    private final StudentMapper studentMapper;
    private final OrgMapper orgMapper;
    private final AsrService asrService;
    private final com.qiming.ai.service.TodoService todoService;

    @Value("${qiming.upload-dir:./uploads}")
    private String uploadDir;

    @GetMapping("/checkin/{token}")
    public Result<Map<String, Object>> checkin(@PathVariable String token) {
        Checkin checkin = checkinMapper.selectOne(new LambdaQueryWrapper<Checkin>()
                .eq(Checkin::getShareToken, token).last("limit 1"));
        if (checkin == null) {
            throw new BizException(404, "链接已失效，请联系老师重新发送");
        }
        Student student = studentMapper.selectById(checkin.getStudentId());
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("type", "CHECKIN");
        view.put("orgName", orgName(checkin.getOrgId()));
        view.put("studentName", student == null ? "学员" : student.getName());
        view.put("date", checkin.getCheckinDate());
        view.put("checkinType", checkin.getType());
        view.put("durationSec", checkin.getDurationSec());
        view.put("speakCount", checkin.getSpeakCount());
        view.put("score", checkin.getScore());
        view.put("comment", checkin.getTeacherComment() != null ? checkin.getTeacherComment() : checkin.getAiComment());
        boolean hasAudio = checkin.getAudioKey() != null && !checkin.getAudioKey().isBlank();
        view.put("hasAudio", hasAudio);
        view.put("audioUrl", hasAudio ? "/api/public/checkin/" + token + "/audio" : null);
        return Result.ok(view);
    }

    /**
     * 豆包语音识别拉取录音的临时地址：签名 10 分钟有效，仅供转写使用
     */
    @GetMapping("/asr-audio")
    public ResponseEntity<Resource> asrAudio(@RequestParam String key, @RequestParam long exp,
                                             @RequestParam String sig) {
        if (!asrService.verify(key, exp, sig)) {
            return ResponseEntity.status(403).build();
        }
        Path path = asrService.resolve(key);
        if (path == null || !Files.exists(path)) {
            return ResponseEntity.status(404).build();
        }
        String lower = path.getFileName().toString().toLowerCase();
        MediaType type = lower.endsWith(".wav") ? MediaType.parseMediaType("audio/wav")
                : lower.endsWith(".mp3") ? MediaType.parseMediaType("audio/mpeg")
                : lower.endsWith(".m4a") ? MediaType.parseMediaType("audio/mp4")
                : lower.endsWith(".ogg") ? MediaType.parseMediaType("audio/ogg")
                : MediaType.APPLICATION_OCTET_STREAM;
        return ResponseEntity.ok().contentType(type).body(new FileSystemResource(path));
    }

    @GetMapping("/checkin/{token}/audio")
    public ResponseEntity<Resource> checkinAudio(@PathVariable String token) {
        Checkin checkin = checkinMapper.selectOne(new LambdaQueryWrapper<Checkin>()
                .eq(Checkin::getShareToken, token).last("limit 1"));
        if (checkin == null || checkin.getAudioKey() == null || checkin.getAudioKey().isBlank()) {
            return ResponseEntity.notFound().build();
        }
        String[] parts = checkin.getAudioKey().split("/");
        if (parts.length < 4) {
            return ResponseEntity.notFound().build();
        }
        String name = parts[parts.length - 1];
        String date = parts[parts.length - 2];
        String orgId = parts[parts.length - 3];
        Path path = Paths.get(uploadDir, orgId, date, name).toAbsolutePath().normalize();
        if (!path.toFile().exists()) {
            return ResponseEntity.notFound().build();
        }
        String lower = name.toLowerCase();
        MediaType type = lower.endsWith(".mp3") ? MediaType.parseMediaType("audio/mpeg")
                : lower.endsWith(".wav") ? MediaType.parseMediaType("audio/wav")
                : lower.endsWith(".m4a") ? MediaType.parseMediaType("audio/mp4")
                : MediaType.parseMediaType("audio/webm");
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, "max-age=3600")
                .contentType(type)
                .body(new FileSystemResource(path));
    }

    @GetMapping("/feedback/{token}")
    public Result<Map<String, Object>> feedback(@PathVariable String token) {
        Feedback feedback = feedbackMapper.selectOne(new LambdaQueryWrapper<Feedback>()
                .eq(Feedback::getShareToken, token).last("limit 1"));
        if (feedback == null || !"SENT".equals(feedback.getStatus())) {
            throw new BizException(404, "链接已失效，请联系老师重新发送");
        }
        markViewed(feedback);
        Student student = studentMapper.selectById(feedback.getStudentId());
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("type", "FEEDBACK");
        view.put("orgName", orgName(feedback.getOrgId()));
        view.put("studentName", student == null ? "学员" : student.getName());
        view.put("date", feedback.getFeedbackDate());
        String content = nonBlank(feedback.getDraftShort(), feedback.getDraftLong(), feedback.getRawNote());
        view.put("comment", content);
        String detail = nonBlank(feedback.getDraftLong(), feedback.getDraftShort());
        view.put("detail", detail);
        return Result.ok(view);
    }

    /**
     * 家长首次打开记录已读时间：用 isNull 条件更新，同一个链接只记第一次；
     * 打开后「反馈未被查看」待办自动完成，不用老师再手动点一次
     */
    private void markViewed(Feedback feedback) {
        if (feedback == null || feedback.getId() == null || feedback.getViewedAt() != null) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        feedbackMapper.update(null, new LambdaUpdateWrapper<Feedback>()
                .eq(Feedback::getId, feedback.getId())
                .isNull(Feedback::getViewedAt)
                .set(Feedback::getViewedAt, now));
        feedback.setViewedAt(now);
        try {
            todoService.closePendingByRef(feedback.getOrgId(), "FEEDBACK_UNREAD",
                    "FEEDBACK", feedback.getId(), null);
        } catch (Exception e) {
            log.warn("close feedback unread todo failed id={}, reason={}", feedback.getId(), e.getMessage());
        }
    }

    private String nonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return "";
    }

    private String orgName(Long orgId) {
        Org org = orgMapper.selectById(orgId);
        return org == null ? "启明AI 合作机构" : org.getName();
    }
}
