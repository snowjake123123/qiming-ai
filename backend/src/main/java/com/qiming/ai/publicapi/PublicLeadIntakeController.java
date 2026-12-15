package com.qiming.ai.publicapi;

import com.qiming.ai.service.LeadIntakeService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * 各平台线索推送入口：/api/public/lead-intake/{ruleCode}
 * 支持 X-Intake-Token 请求头或 ?token= 查询参数，免登录。
 */
@Slf4j
@RestController
@RequestMapping("/api/public")
@RequiredArgsConstructor
public class PublicLeadIntakeController {

    private final LeadIntakeService intakeService;

    @PostMapping("/lead-intake/{ruleCode}")
    public ResponseEntity<Map<String, Object>> intake(@PathVariable String ruleCode,
                                                      @RequestHeader(value = "X-Intake-Token", required = false) String headerToken,
                                                      @RequestHeader(value = "X-Intake-Timestamp", required = false) String timestamp,
                                                      @RequestHeader(value = "X-Intake-Sign", required = false) String sign,
                                                      @RequestParam(value = "token", required = false) String queryToken,
                                                      @RequestBody(required = false) Map<String, Object> payload,
                                                      HttpServletRequest request) {
        String token = headerToken != null && !headerToken.isBlank() ? headerToken : queryToken;
        Map<String, Object> result = intakeService.receiveSigned(ruleCode, token, timestamp, sign, payload, clientIp(request));
        boolean notFound = Boolean.TRUE.equals(result.get("notFound"));
        log.info("lead intake rule={}, code={}, message={}", ruleCode, result.get("code"), result.get("message"));
        return ResponseEntity.status(notFound ? 404 : 200).body(result);
    }

    private String clientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }
}
