package com.qiming.ai.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 退费政策（机构级 org_setting.refund_policy）：
 * 控制家长端是否可在线申请退费、支付后多少天内可申请、申请原因最少字数。
 * 审批金额与课时仍由校方在审批时最终确认（可按学校政策扣除手续费/已消课时）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RefundPolicyService {

    public static final String KEY = "refund_policy";

    private final SettingService settingService;
    private final ObjectMapper objectMapper;

    public Map<String, Object> get(Long orgId) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("parentApplyEnabled", true);
        view.put("maxDays", 0);
        view.put("minReasonLength", 2);
        String raw = settingService.get(orgId, KEY);
        if (raw == null || raw.isBlank()) {
            return view;
        }
        try {
            JsonNode root = objectMapper.readTree(raw);
            if (root.has("parentApplyEnabled")) {
                view.put("parentApplyEnabled", root.path("parentApplyEnabled").asBoolean(true));
            }
            if (root.has("maxDays")) {
                view.put("maxDays", Math.max(0, root.path("maxDays").asInt(0)));
            }
            if (root.has("minReasonLength")) {
                view.put("minReasonLength", Math.min(200, Math.max(1, root.path("minReasonLength").asInt(2))));
            }
        } catch (Exception e) {
            log.debug("refund policy parse failed org={}: {}", orgId, e.getMessage());
        }
        return view;
    }

    public Map<String, Object> save(Long orgId, Map<String, Object> body) {
        boolean parentApplyEnabled = body == null || !body.containsKey("parentApplyEnabled")
                || boolValue(body.get("parentApplyEnabled"));
        int maxDays = 0;
        int minReasonLength = 2;
        if (body != null) {
            if (body.get("maxDays") != null) {
                try {
                    maxDays = Integer.parseInt(String.valueOf(body.get("maxDays")).trim());
                } catch (Exception e) {
                    maxDays = 0;
                }
            }
            if (body.get("minReasonLength") != null) {
                try {
                    minReasonLength = Integer.parseInt(String.valueOf(body.get("minReasonLength")).trim());
                } catch (Exception e) {
                    minReasonLength = 2;
                }
            }
        }
        maxDays = Math.max(0, Math.min(3650, maxDays));
        minReasonLength = Math.max(1, Math.min(200, minReasonLength));
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("parentApplyEnabled", parentApplyEnabled);
        data.put("maxDays", maxDays);
        data.put("minReasonLength", minReasonLength);
        try {
            settingService.saveValue(orgId, KEY, objectMapper.writeValueAsString(data));
        } catch (Exception e) {
            throw new com.qiming.ai.common.BizException(500, "退费政策保存失败");
        }
        return get(orgId);
    }

    private static boolean boolValue(Object raw) {
        if (raw instanceof Boolean value) {
            return value;
        }
        String text = raw == null ? "" : String.valueOf(raw).trim();
        return "1".equals(text) || "true".equalsIgnoreCase(text);
    }
}
