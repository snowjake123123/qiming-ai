package com.qiming.ai.wecom;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.qiming.ai.entity.WecomAiBotConfig;
import com.qiming.ai.mapper.WecomAiBotConfigMapper;
import com.qiming.ai.service.BotInternalAuthService;
import com.qiming.ai.service.WecomAiBotChatService;
import com.qiming.ai.service.WecomAiBotCrypto;
import com.qiming.ai.service.WecomAiBotService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 网关 ↔ 后端内部接口（仅本机/内网，HMAC 鉴权；nginx 已屏蔽公网 /api/internal/**）
 */
@Slf4j
@RestController
@RequestMapping("/api/internal/wecom-bot")
@RequiredArgsConstructor
public class WecomAiBotInternalController {

    private final BotInternalAuthService authService;
    private final WecomAiBotConfigMapper configMapper;
    private final WecomAiBotCrypto crypto;
    private final WecomAiBotService botService;
    private final WecomAiBotChatService chatService;
    private final ObjectMapper objectMapper;

    @GetMapping("/configs")
    public Map<String, Object> configs(HttpServletRequest request) {
        verify(request, "");
        List<WecomAiBotConfig> configs = configMapper.selectList(new LambdaQueryWrapper<WecomAiBotConfig>()
                .eq(WecomAiBotConfig::getEnabled, 1));
        List<Map<String, Object>> list = new ArrayList<>();
        for (WecomAiBotConfig config : configs) {
            String secret = crypto.decrypt(config.getBotSecretEnc());
            if (secret == null || secret.isBlank() || config.getBotId() == null || config.getBotId().isBlank()) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("orgId", config.getOrgId());
            item.put("botId", config.getBotId());
            item.put("botSecret", secret);
            item.put("version", config.getVersion() == null ? 1 : config.getVersion());
            item.put("botName", config.getBotName());
            list.add(item);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("configs", list);
        return result;
    }

    @PostMapping(value = "/chat", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter chat(HttpServletRequest request, @RequestBody(required = false) String rawBody) throws Exception {
        verify(request, rawBody == null ? "" : rawBody);
        WecomAiBotChatService.ChatRequest req = objectMapper.readValue(rawBody, WecomAiBotChatService.ChatRequest.class);
        SseEmitter emitter = new SseEmitter(120_000L);
        chatService.handleChatAsync(req, emitter);
        return emitter;
    }

    @PostMapping("/event")
    public Map<String, Object> event(HttpServletRequest request, @RequestBody(required = false) String rawBody) throws Exception {
        verify(request, rawBody == null ? "" : rawBody);
        WecomAiBotChatService.EventRequest req = objectMapper.readValue(rawBody, WecomAiBotChatService.EventRequest.class);
        return chatService.handleEvent(req);
    }

    @PostMapping("/heartbeat")
    public Map<String, Object> heartbeat(HttpServletRequest request, @RequestBody(required = false) String rawBody) throws Exception {
        verify(request, rawBody == null ? "" : rawBody);
        Map<String, Object> body = rawBody == null || rawBody.isBlank() ? Map.of()
                : objectMapper.readValue(rawBody, new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {
        });
        Object orgIdValue = body.get("orgId");
        if (orgIdValue != null) {
            try {
                botService.heartbeat(Long.parseLong(String.valueOf(orgIdValue)), body);
            } catch (NumberFormatException e) {
                log.debug("heartbeat orgId invalid: {}", orgIdValue);
            }
        }
        return Map.of("ok", true);
    }

    private void verify(HttpServletRequest request, String rawBody) {
        authService.verify(request.getHeader("X-Bot-Timestamp"), request.getHeader("X-Bot-Nonce"),
                request.getHeader("X-Bot-Signature"), rawBody);
    }
}
