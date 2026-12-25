package com.qiming.ai.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.LoginUser;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.AiCallLog;
import com.qiming.ai.entity.AiQuota;
import com.qiming.ai.entity.OrgAiConfig;
import com.qiming.ai.mapper.AiCallLogMapper;
import com.qiming.ai.mapper.OrgAiConfigMapper;
import com.qiming.ai.service.AiQuotaService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@Slf4j
@Component
@RequiredArgsConstructor
public class AiGateway {

    private final AiProperties properties;
    private final ObjectMapper objectMapper;
    private final AiCallLogMapper callLogMapper;
    private final OrgAiConfigMapper orgAiConfigMapper;
    private final com.qiming.ai.service.CreditService creditService;
    private final AiQuotaService quotaService;

    public record AiText(String content, String source, int promptTokens, int completionTokens) {
    }

    /** 工具调用协议：OpenAI 兼容 tools 优先，模型不支持时由调用方降级为 JSON ReAct */
    public record ChatMessage(String role, String content, List<ToolCall> toolCalls, String toolCallId, String toolName) {
        public static ChatMessage system(String content) {
            return new ChatMessage("system", content, null, null, null);
        }

        public static ChatMessage user(String content) {
            return new ChatMessage("user", content, null, null, null);
        }

        public static ChatMessage assistant(String content, List<ToolCall> toolCalls) {
            return new ChatMessage("assistant", content, toolCalls, null, null);
        }

        public static ChatMessage tool(String toolCallId, String toolName, String content) {
            return new ChatMessage("tool", content, null, toolCallId, toolName);
        }
    }

    public record ToolCall(String id, String name, String arguments) {
    }

    public record ToolDef(String name, String description, String parametersJson) {
    }

    public record ChatResult(String content, List<ToolCall> toolCalls, String finishReason,
                             int promptTokens, int completionTokens, String source, boolean toolsUnsupported) {
    }

    /**
     * 企业自有模型优先，未配置则回落到平台默认模型
     */
    public record AiSettings(String baseUrl, String apiKey, String model,
                             double temperature, int maxTokens, String origin) {
        public boolean configured() {
            return apiKey != null && !apiKey.isBlank();
        }
    }

    public AiSettings settings(Long orgId) {
        OrgAiConfig own = orgAiConfigMapper.selectOne(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<OrgAiConfig>()
                .eq(OrgAiConfig::getOrgId, orgId).last("limit 1"));
        if (own != null && (own.getEnabled() == null || own.getEnabled() == 1)
                && own.getApiKey() != null && !own.getApiKey().isBlank()) {
            return new AiSettings(
                    notBlank(own.getBaseUrl()) ? own.getBaseUrl() : properties.getBaseUrl(),
                    own.getApiKey(),
                    notBlank(own.getModel()) ? own.getModel() : properties.getModel(),
                    own.getTemperature() == null ? properties.getTemperature() : own.getTemperature(),
                    own.getMaxTokens() == null ? properties.getMaxTokens() : own.getMaxTokens(),
                    "ORG");
        }
        return new AiSettings(properties.getBaseUrl(), properties.getApiKey(), properties.getModel(),
                properties.getTemperature(), properties.getMaxTokens(), "PLATFORM");
    }

    public AiText chat(String scene, String systemPrompt, String userPrompt, String fallback) {
        return chatInternal(UserContext.orgId(), scene, systemPrompt, userPrompt, fallback, true, 0);
    }

    /**
     * 需要输出较长 JSON 的场景（教材分析 / 图文课 / 测验），保证足够的输出长度
     */
    public AiText chat(String scene, String systemPrompt, String userPrompt, String fallback, int minMaxTokens) {
        return chatInternal(UserContext.orgId(), scene, systemPrompt, userPrompt, fallback, true, minMaxTokens);
    }

    /**
     * 指定企业执行一次调用（平台管理员测试企业模型时使用，不扣额度）
     */
    public AiText chatAs(Long orgId, String scene, String systemPrompt, String userPrompt, String fallback) {
        return chatInternal(orgId, scene, systemPrompt, userPrompt, fallback, false, 0);
    }

    private AiText chatInternal(Long orgId, String scene, String systemPrompt, String userPrompt,
                                String fallback, boolean consumeQuota, int minMaxTokens) {
        Long actorId = currentUserId();
        Long holdId = null;
        if (consumeQuota) {
            // 生成前：校验功能开关/岗位授权/四级额度并冻结预估积分
            holdId = quotaService.begin(orgId, actorId, scene,
                    estimateTokens(systemPrompt, userPrompt), bizTypeOf(scene), null).id();
        }
        AiSettings settings = settings(orgId);
        if (!settings.configured()) {
            record(orgId, scene, "template", 0, 0, true, null);
            quotaService.release(holdId, "模板兜底不计费");
            return new AiText(fallback, "TEMPLATE", 0, 0);
        }
        try {
            ObjectNode body = objectMapper.createObjectNode();
            body.put("model", settings.model());
            body.put("temperature", settings.temperature());
            body.put("max_tokens", Math.max(settings.maxTokens(), minMaxTokens));
            // 火山方舟推理模型：结构化任务关闭思考过程，避免 token 全花在 reasoning 上导致正文为空
            if (settings.baseUrl() != null && settings.baseUrl().contains("volces.com")) {
                body.putObject("thinking").put("type", "disabled");
            }
            ArrayNode messages = body.putArray("messages");
            messages.addObject().put("role", "system").put("content", systemPrompt);
            messages.addObject().put("role", "user").put("content", userPrompt);
            AiText text = invoke(orgId, scene, settings, body, fallback);
            if (consumeQuota && holdId != null) {
                if ("MODEL".equals(text.source())) {
                    quotaService.settle(holdId, text.promptTokens() + text.completionTokens(), settings.model(),
                            text.promptTokens(), text.completionTokens(), "AI 调用成功");
                } else {
                    quotaService.release(holdId, "AI 未返回有效结果自动退回");
                }
            }
            return text;
        } catch (BizException e) {
            quotaService.release(holdId, "AI 调用失败自动退回");
            throw e;
        } catch (Exception e) {
            log.warn("ai call failed", e);
            record(orgId, scene, settings.model(), 0, 0, false, truncate(e.getMessage(), 200));
            quotaService.release(holdId, "AI 调用异常自动退回");
            throw new BizException(502, "AI 调用失败：" + e.getMessage());
        }
    }

    /**
     * 带工具定义的一次对话调用：返回模型文本或 tool_calls。
     * 模型返回 4xx（不支持 tools 字段）时返回 toolsUnsupported=true，由调用方切换 JSON ReAct 协议。
     */
    public ChatResult chatWithTools(Long orgId, Long userId, String scene, List<ChatMessage> messages,
                                    List<ToolDef> tools, int maxTokens) {
        int estimate = estimateTokens(messages);
        Long holdId = quotaService.begin(orgId, userId, scene, estimate, bizTypeOf(scene), null).id();
        AiSettings settings = settings(orgId);
        if (!settings.configured()) {
            quotaService.release(holdId, "未配置模型自动退回");
            return new ChatResult(null, List.of(), "no_model", 0, 0, "TEMPLATE", false);
        }
        try {
            ObjectNode body = buildChatBody(settings, messages, tools, maxTokens, false);
            HttpResponse<String> response = post(settings, body);
            if (response.statusCode() >= 400 && response.statusCode() < 500 && tools != null && !tools.isEmpty()) {
                quotaService.release(holdId, "模型不支持工具调用，切换 JSON 协议");
                log.info("ai gateway tools unsupported ({}), fallback to JSON react", response.statusCode());
                return new ChatResult(null, List.of(), "tools_unsupported", 0, 0, "MODEL", true);
            }
            if (response.statusCode() >= 300) {
                record(orgId, scene, settings.model(), 0, 0, false, "gateway " + response.statusCode());
                log.warn("ai tool gateway {} body={}", response.statusCode(), truncate(response.body(), 200));
                quotaService.release(holdId, "AI 调用失败自动退回");
                return new ChatResult(null, List.of(), "error", 0, 0, "FALLBACK", false);
            }
            JsonNode root = objectMapper.readTree(response.body());
            JsonNode choice = root.path("choices").path(0);
            JsonNode message = choice.path("message");
            String content = message.path("content").isTextual() ? message.path("content").asText() : null;
            List<ToolCall> calls = new ArrayList<>();
            if (message.path("tool_calls").isArray()) {
                for (JsonNode tc : message.path("tool_calls")) {
                    String id = tc.path("id").asText("");
                    String name = tc.path("function").path("name").asText("");
                    String arguments = tc.path("function").path("arguments").asText("{}");
                    if (!name.isBlank()) {
                        calls.add(new ToolCall(id.isBlank() ? "call_" + System.nanoTime() : id, name, arguments));
                    }
                }
            }
            int promptTokens = root.path("usage").path("prompt_tokens").asInt(0);
            int completionTokens = root.path("usage").path("completion_tokens").asInt(0);
            quotaService.settle(holdId, promptTokens + completionTokens, settings.model(),
                    promptTokens, completionTokens, "企微 AI 助理调用成功");
            record(orgId, scene, settings.model(), promptTokens, completionTokens, true, null);
            String finish = choice.path("finish_reason").asText("stop");
            return new ChatResult(content, calls, finish, promptTokens, completionTokens, "MODEL", false);
        } catch (Exception e) {
            log.warn("ai tool call failed", e);
            record(orgId, scene, settings.model(), 0, 0, false, truncate(e.getMessage(), 200));
            quotaService.release(holdId, "AI 调用异常自动退回");
            return new ChatResult(null, List.of(), "error", 0, 0, "FALLBACK", false);
        }
    }

    private ObjectNode buildChatBody(AiSettings settings, List<ChatMessage> messages, List<ToolDef> tools,
                                     int maxTokens, boolean jsonMode) {
        ObjectNode body = objectMapper.createObjectNode();
        body.put("model", settings.model());
        body.put("temperature", settings.temperature());
        body.put("max_tokens", Math.max(settings.maxTokens(), maxTokens));
        if (settings.baseUrl() != null && settings.baseUrl().contains("volces.com")) {
            body.putObject("thinking").put("type", "disabled");
        }
        if (jsonMode) {
            body.putObject("response_format").put("type", "json_object");
        }
        ArrayNode messageNodes = body.putArray("messages");
        for (ChatMessage msg : messages) {
            ObjectNode node = messageNodes.addObject();
            node.put("role", msg.role());
            if ("assistant".equals(msg.role()) && msg.toolCalls() != null && !msg.toolCalls().isEmpty()) {
                if (msg.content() != null && !msg.content().isBlank()) {
                    node.put("content", msg.content());
                } else {
                    node.putNull("content");
                }
                ArrayNode callNodes = node.putArray("tool_calls");
                for (ToolCall call : msg.toolCalls()) {
                    ObjectNode callNode = callNodes.addObject();
                    callNode.put("id", call.id());
                    callNode.put("type", "function");
                    ObjectNode fn = callNode.putObject("function");
                    fn.put("name", call.name());
                    fn.put("arguments", call.arguments() == null ? "{}" : call.arguments());
                }
            } else if ("tool".equals(msg.role())) {
                node.put("tool_call_id", msg.toolCallId() == null ? "" : msg.toolCallId());
                node.put("content", msg.content() == null ? "" : msg.content());
            } else {
                node.put("content", msg.content() == null ? "" : msg.content());
            }
        }
        if (tools != null && !tools.isEmpty()) {
            ArrayNode toolNodes = body.putArray("tools");
            for (ToolDef tool : tools) {
                ObjectNode toolNode = toolNodes.addObject();
                toolNode.put("type", "function");
                ObjectNode fn = toolNode.putObject("function");
                fn.put("name", tool.name());
                fn.put("description", tool.description());
                try {
                    fn.set("parameters", objectMapper.readTree(tool.parametersJson()));
                } catch (Exception e) {
                    fn.set("parameters", objectMapper.createObjectNode().put("type", "object"));
                }
            }
        }
        return body;
    }

    private int estimateTokens(List<ChatMessage> messages) {
        int chars = 0;
        if (messages != null) {
            for (ChatMessage msg : messages) {
                chars += msg.content() == null ? 0 : msg.content().length();
                if (msg.toolCalls() != null) {
                    for (ToolCall call : msg.toolCalls()) {
                        chars += call.arguments() == null ? 0 : call.arguments().length();
                    }
                }
            }
        }
        return (int) Math.max(200, chars * 0.75 + 500);
    }

    /**
     * 图片理解：把教材照片以 base64 传给多模态模型
     */
    public AiText vision(String scene, String systemPrompt, String userPrompt,
                         String dataUrl, String fallback) {
        return visionMulti(scene, systemPrompt, userPrompt, java.util.List.of(dataUrl), fallback);
    }

    /**
     * 多图理解：一次调用把多张作业照片一起交给多模态模型
     */
    public AiText visionMulti(String scene, String systemPrompt, String userPrompt,
                              java.util.List<String> dataUrls, String fallback) {
        Long orgId = UserContext.orgId();
        Long actorId = currentUserId();
        int images = dataUrls == null ? 0 : dataUrls.size();
        Long holdId = quotaService.begin(orgId, actorId, scene,
                estimateTokens(systemPrompt, userPrompt) + Math.max(1, images) * 1000,
                bizTypeOf(scene), null).id();
        AiSettings settings = settings(orgId);
        if (!settings.configured()) {
            quotaService.release(holdId, "未配置模型自动退回");
            throw new BizException(502, "尚未配置 AI 模型，无法识别图片，请先联系平台管理员配置模型");
        }
        try {
            ObjectNode body = objectMapper.createObjectNode();
            body.put("model", settings.model());
            body.put("temperature", Math.min(settings.temperature(), 0.3));
            body.put("max_tokens", Math.max(settings.maxTokens(), 4096));
            if (settings.baseUrl() != null && settings.baseUrl().contains("volces.com")) {
                body.putObject("thinking").put("type", "disabled");
            }
            ArrayNode messages = body.putArray("messages");
            messages.addObject().put("role", "system").put("content", systemPrompt);
            ObjectNode user = messages.addObject();
            user.put("role", "user");
            ArrayNode content = user.putArray("content");
            content.addObject().put("type", "text").put("text", userPrompt);
            for (String dataUrl : dataUrls) {
                if (dataUrl == null || dataUrl.isBlank()) {
                    continue;
                }
                content.addObject().put("type", "image_url")
                        .putObject("image_url").put("url", dataUrl);
            }
            AiText text = invoke(orgId, scene, settings, body, fallback);
            if ("FALLBACK".equals(text.source())) {
                quotaService.release(holdId, "AI 未返回图片识别结果自动退回");
                throw new BizException(502, "AI 没有返回图片识别结果，请换一张更清晰的照片再试");
            }
            quotaService.settle(holdId, text.promptTokens() + text.completionTokens(), settings.model(),
                    text.promptTokens(), text.completionTokens(), "AI 图片识别成功");
            return text;
        } catch (BizException e) {
            quotaService.release(holdId, "AI 图片识别失败自动退回");
            throw new BizException(502, e.getMessage() + "；若当前模型不支持图片识别，请换用支持视觉的模型或让老师人工批改");
        } catch (Exception e) {
            log.warn("ai vision call failed", e);
            record(orgId, scene, settings.model(), 0, 0, false, truncate(e.getMessage(), 200));
            quotaService.release(holdId, "AI 图片识别异常自动退回");
            throw new BizException(502, "AI 图片识别失败：" + e.getMessage());
        }
    }

    private AiText invoke(Long orgId, String scene, AiSettings settings, ObjectNode body,
                          String fallback) throws Exception {
        HttpResponse<String> response = post(settings, body);
        for (int attempt = 0; attempt < 2; attempt++) {
            if (response.statusCode() >= 500) {
                record(orgId, scene, settings.model(), 0, 0, false,
                        "gateway " + response.statusCode());
                log.warn("ai gateway {} -> fallback, body={}", response.statusCode(), truncate(response.body(), 200));
                return new AiText(fallback, "FALLBACK", 0, 0);
            }
            if (response.statusCode() >= 300) {
                record(orgId, scene, settings.model(), 0, 0, false, truncate(response.body(), 240));
                throw new BizException(502, "AI 网关返回 " + response.statusCode()
                        + "，请检查该企业的模型地址 / 密钥 / 模型名");
            }
            JsonNode root = objectMapper.readTree(response.body());
            String content = root.path("choices").path(0).path("message").path("content").asText("");
            int promptTokens = root.path("usage").path("prompt_tokens").asInt(0);
            int completionTokens = root.path("usage").path("completion_tokens").asInt(0);
            if (!content.isBlank()) {
                record(orgId, scene, settings.model(), promptTokens, completionTokens, true, null);
                return new AiText(content.trim(), "MODEL", promptTokens, completionTokens);
            }
            // 推理模型可能把 token 预算全用在思考过程上导致正文为空：放大输出预算重试一次
            int maxTokens = body.path("max_tokens").asInt(1200);
            if (attempt == 0 && maxTokens < 8192) {
                body.put("max_tokens", Math.min(8192, Math.max(maxTokens * 3, 2400)));
                log.info("empty completion on scene {}, retry with max_tokens={}", scene, body.path("max_tokens").asInt());
                response = post(settings, body);
                continue;
            }
            record(orgId, scene, settings.model(), promptTokens, completionTokens, false, "empty completion");
            return new AiText(fallback, "FALLBACK", promptTokens, completionTokens);
        }
        return new AiText(fallback, "FALLBACK", 0, 0);
    }

    private HttpResponse<String> post(AiSettings settings, ObjectNode body) throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(trimSlash(settings.baseUrl()) + "/chat/completions"))
                .timeout(Duration.ofSeconds(properties.getTimeoutSeconds()))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + settings.apiKey())
                .POST(HttpRequest.BodyPublishers.ofString(
                        objectMapper.writeValueAsString(body), StandardCharsets.UTF_8))
                .build();
        return HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build()
                .send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    public void checkQuota() {
        checkQuota(UserContext.orgId());
    }

    public void checkQuota(Long orgId) {
        AiQuota quota = creditService.quota(orgId);
        if (creditService.balance(quota) <= 0) {
            throw new BizException(429, "该企业 AI 积分已用完，请联系平台管理员充值；教务功能不受影响");
        }
    }

    /**
     * 调用日志只记模型用量；积分冻结/结算/退回统一由 AiQuotaService 写入额度流水与积分明细
     */
    private void record(Long orgId, String scene, String model, int promptTokens, int completionTokens,
                        boolean success, String error) {
        try {
            AiCallLog logRow = new AiCallLog();
            logRow.setOrgId(orgId);
            logRow.setUserId(currentUserId());
            logRow.setScene(scene);
            logRow.setModel(model);
            logRow.setPromptTokens(promptTokens);
            logRow.setCompletionTokens(completionTokens);
            logRow.setCost(BigDecimal.valueOf((promptTokens + completionTokens) * 0.000002));
            logRow.setSuccess(success ? 1 : 0);
            logRow.setErrorMsg(error);
            logRow.setCreatedAt(LocalDateTime.now());
            callLogMapper.insert(logRow);
        } catch (Exception e) {
            log.warn("failed to record ai usage", e);
        }
    }

    private Long currentUserId() {
        LoginUser user = UserContext.current();
        return user == null ? null : user.id();
    }

    private double estimateTokens(String systemPrompt, String userPrompt) {
        int systemLen = systemPrompt == null ? 0 : systemPrompt.length();
        int userLen = userPrompt == null ? 0 : userPrompt.length();
        return Math.max(200, (systemLen + userLen) * 0.75 + 500);
    }

    /**
     * 动作归属的业务类型，积分明细里按备课 / 接待 / 批改 / 改版等归类
     */
    private String bizTypeOf(String scene) {
        if (scene == null) {
            return "AI";
        }
        return switch (scene) {
            case "wecom_auto_reply", "wecom_image_understand", "wecom_suggest_reply", "sales_opening", "lead_reply", "parent_reply",
                 "wecom_analysis", "wecom_memory", "quality_check", "quality_reply", "script_generate",
                 "note_structure", "minutes", "parent_profile" -> "RECEPTION";
            case "lesson_plan" -> "LESSON_PLAN";
            case "courseware_revision", "content_pack", "material_analyze", "material_ocr" -> "COURSEWARE";
            case "homework_review", "checkin_comment", "checkin_comment_image", "checkin_audio", "quiz_voice" -> "HOMEWORK";
            case "quiz_generate", "quiz_comment", "assessment_review" -> "ASSESSMENT";
            case "feedback_draft", "student_report", "renewal_plan" -> "TEACHING";
            case "business_ask", "risk_alerts", "morning_brief", "marketing_script", "announcement",
                 "wecom_bot_chat" -> "OPERATION";
            default -> "AI";
        };
    }

    private String trimSlash(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    private String truncate(String text, int max) {
        if (text == null) {
            return null;
        }
        return text.length() <= max ? text : text.substring(0, max);
    }

    private boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }
}
