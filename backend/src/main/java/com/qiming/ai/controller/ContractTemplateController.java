package com.qiming.ai.controller;

import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.service.SettingService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 合同模板维护入口：只读写 org_setting.contract_template，不参与合同生成 / 签署逻辑。
 * 放在独立 Controller，避免改动另一代理正在调整的 ContractController / ContractService。
 */
@RestController
@RequestMapping("/api/contracts/template")
@RequiredArgsConstructor
public class ContractTemplateController {

    static final String KEY_CONTRACT_TEMPLATE = "contract_template";
    /** 与 PermissionSchemaMigration 放宽后的 org_setting.setting_value(VARCHAR(4000)) 对齐 */
    static final int MAX_TEMPLATE_LENGTH = 4000;

    /** 与 ContractService 生成合同时的替换表保持一致 */
    static final List<String> VARIABLES = List.of(
            "学生姓名", "家长姓名", "课程", "金额", "课时", "机构", "签署日期");

    private final SettingService settingService;
    private final ScopeService scopeService;

    @GetMapping
    public Result<Map<String, Object>> get() {
        requireManager();
        return Result.ok(view());
    }

    @PutMapping
    public Result<Map<String, Object>> save(@RequestBody(required = false) Map<String, Object> body) {
        requireManager();
        Object raw = body == null ? null : body.get("content");
        String content = raw == null ? "" : String.valueOf(raw);
        if (content.length() > MAX_TEMPLATE_LENGTH) {
            throw new BizException("合同模板内容过长，请控制在 " + MAX_TEMPLATE_LENGTH + " 个字符以内");
        }
        // 未识别变量在生成时会被替换成「—」，保存前直接拒绝，避免家长收到残缺合同
        Set<String> unknown = unknownTokens(content);
        if (!unknown.isEmpty()) {
            throw new BizException("模板包含未识别变量：" + String.join("、", unknown)
                    + "；可用变量：" + String.join("、", VARIABLES));
        }
        // 空白内容表示恢复后端内置默认模板（ContractService.template 对空白回落到默认模板）
        settingService.saveValue(UserContext.orgId(), KEY_CONTRACT_TEMPLATE,
                content.isBlank() ? "" : content.trim());
        return Result.ok(view());
    }

    private Map<String, Object> view() {
        String content = settingService.get(UserContext.orgId(), KEY_CONTRACT_TEMPLATE);
        String text = content == null ? "" : content;
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("content", text);
        result.put("configured", !text.isBlank());
        result.put("settingKey", KEY_CONTRACT_TEMPLATE);
        result.put("variables", VARIABLES);
        // 未识别变量会在生成合同时被替换成「—」，这里提前列出来供设置页做预览校验
        Set<String> unknown = unknownTokens(text);
        result.put("unknownTokens", new ArrayList<>(unknown));
        return result;
    }

    private Set<String> unknownTokens(String text) {
        Set<String> unknown = new LinkedHashSet<>();
        Matcher matcher = Pattern.compile("\\{\\{([^}]+)}}").matcher(text == null ? "" : text);
        while (matcher.find()) {
            String token = matcher.group(1).trim();
            if (!VARIABLES.contains(token)) {
                unknown.add(token);
            }
        }
        return unknown;
    }

    private void requireManager() {
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin()) {
            throw new BizException(403, "仅校长或平台管理员可维护合同模板");
        }
    }
}
