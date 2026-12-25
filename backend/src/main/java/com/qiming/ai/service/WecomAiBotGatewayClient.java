package com.qiming.ai.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 后端调用 Node 长连接网关的内部接口：状态查询 / 重载 / 主动推送。
 * 网关只监听本机，失败不阻塞主流程，由调用方记录状态并在下次心跳/轮询自愈。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WecomAiBotGatewayClient {

    private final ObjectMapper objectMapper;

    @Value("${qiming.bot.gateway-url:http://127.0.0.1:18090}")
    private String gatewayUrl;

    @Value("${qiming.bot.gateway-token:qiming-bot-gateway-token-2026}")
    private String gatewayToken;

    public Map<String, Object> healthz() {
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(trimSlash(gatewayUrl) + "/healthz"))
                    .timeout(Duration.ofSeconds(3))
                    .header("Authorization", "Bearer " + gatewayToken)
                    .GET()
                    .build();
            HttpResponse<String> response = client().send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() >= 300) {
                return Map.of("gatewayOk", false, "message", "网关返回 HTTP " + response.statusCode());
            }
            JsonNode node = objectMapper.readTree(response.body());
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("gatewayOk", true);
            result.put("gatewayVersion", text(node, "version"));
            result.put("bots", node.path("bots").isArray() ? objectMapper.convertValue(node.path("bots"), java.util.List.class) : java.util.List.of());
            return result;
        } catch (Exception e) {
            log.debug("bot gateway healthz failed: {}", e.getMessage());
            return Map.of("gatewayOk", false, "message", "网关不可用：" + e.getMessage());
        }
    }

    public boolean reload(Long orgId) {
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("orgId", orgId);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(trimSlash(gatewayUrl) + "/internal/reload"))
                    .timeout(Duration.ofSeconds(4))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + gatewayToken)
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body), StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = client().send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return response.statusCode() < 300;
        } catch (Exception e) {
            log.debug("bot gateway reload failed: {}", e.getMessage());
            return false;
        }
    }

    public Map<String, Object> send(Long orgId, String targetId, String chatType, String content) {
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("orgId", orgId);
            body.put("targetId", targetId);
            body.put("chatType", chatType == null ? "single" : chatType);
            body.put("content", content);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(trimSlash(gatewayUrl) + "/internal/send"))
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + gatewayToken)
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body), StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = client().send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("ok", response.statusCode() < 300);
            result.put("httpStatus", response.statusCode());
            result.put("body", response.body());
            return result;
        } catch (Exception e) {
            log.debug("bot gateway send failed: {}", e.getMessage());
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("ok", false);
            result.put("message", "网关不可用：" + e.getMessage());
            return result;
        }
    }

    private HttpClient client() {
        return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    }

    private String trimSlash(String url) {
        return url != null && url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    private String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }
}
