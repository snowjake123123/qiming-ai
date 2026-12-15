package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.entity.OrgSetting;
import com.qiming.ai.mapper.OrgSettingMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 大屏免登录投屏码：机构级只读凭证，存 org_setting.tv_share_token。
 * 重置后旧链接立即失效；token 只能用于 GET /api/tv/overview。
 */
@Service
@RequiredArgsConstructor
public class TvShareService {

    public static final String KEY_TV_SHARE_TOKEN = "tv_share_token";
    /** 仅存在于免登录投屏请求中的内存身份，不对应 sys_user，也不具备任何写权限 */
    public static final String ROLE_TV_SHARE = "TV_SHARE";

    private static final SecureRandom RANDOM = new SecureRandom();

    private final OrgSettingMapper settingMapper;
    private final SettingService settingService;

    @Value("${qiming.public-base-url:https://www.doudouteng.com/qiming}")
    private String publicBaseUrl;

    public Map<String, Object> shareLink(Long orgId) {
        return view(orgId, getOrCreate(orgId));
    }

    public Map<String, Object> reset(Long orgId) {
        byte[] bytes = new byte[16];
        RANDOM.nextBytes(bytes);
        String token = HexFormat.of().formatHex(bytes);
        settingService.saveValue(orgId, KEY_TV_SHARE_TOKEN, token);
        return view(orgId, token);
    }

    /** 用 token 反查机构；只返回有效且长度合法的投屏码 */
    public Optional<Long> resolveOrgId(String token) {
        // 固定 32 位小写 / 大写 hex，避免把任意非 JWT 字符串拿去查询，也限定凭证格式
        if (token == null || !token.trim().matches("[0-9a-fA-F]{32}")) {
            return Optional.empty();
        }
        OrgSetting setting = settingMapper.selectOne(new LambdaQueryWrapper<OrgSetting>()
                .eq(OrgSetting::getSettingKey, KEY_TV_SHARE_TOKEN)
                .eq(OrgSetting::getSettingValue, token.trim())
                .last("limit 1"));
        return setting == null ? Optional.empty() : Optional.ofNullable(setting.getOrgId());
    }

    private String getOrCreate(Long orgId) {
        String current = settingService.get(orgId, KEY_TV_SHARE_TOKEN);
        if (current != null && !current.isBlank()) {
            return current.trim();
        }
        return reset(orgId).get("token").toString();
    }

    private Map<String, Object> view(Long orgId, String token) {
        String base = publicBaseUrl == null || publicBaseUrl.isBlank()
                ? "https://www.doudouteng.com/qiming" : publicBaseUrl.trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("token", token);
        result.put("shareUrl", base + "/tv?token=" + token);
        result.put("path", "/tv?token=" + token);
        result.put("orgId", orgId);
        return result;
    }
}
