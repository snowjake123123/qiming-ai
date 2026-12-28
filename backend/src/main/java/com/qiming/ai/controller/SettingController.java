package com.qiming.ai.controller;

import com.qiming.ai.auth.OAuthLoginService;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.service.AsrService;
import com.qiming.ai.service.SettingService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class SettingController {

    private final SettingService settingService;
    private final AsrService asrService;
    private final ScopeService scopeService;
    private final OAuthLoginService oauthLoginService;

    @GetMapping("/settings")
    public Result<Map<String, Object>> view() {
        requireManager();
        return Result.ok(settingService.view(UserContext.orgId()));
    }

    /**
     * 语音识别连通测试：只查询随机任务号，不提交音频、不产生转写费用
     */
    @GetMapping("/asr/status")
    public Result<Map<String, Object>> asrStatus() {
        requireManager();
        return Result.ok(asrService.probe());
    }

    @PutMapping("/settings")
    public Result<Map<String, Object>> save(@RequestBody Map<String, Object> body) {
        requireManager();
        // 返回保存后的实际生效值与 warnings，前端据此提示“已按 X 保存”
        return Result.ok(settingService.save(UserContext.orgId(), body));
    }

    /** 登录方式开关：默认关闭；仅校长 / 平台管理员可读写 */
    @GetMapping("/settings/login-config")
    public Result<Map<String, Object>> loginConfig() {
        requireManager();
        return Result.ok(oauthLoginService.adminConfig(UserContext.orgId()));
    }

    @PutMapping("/settings/login-config")
    public Result<Map<String, Object>> saveLoginConfig(@RequestBody Map<String, Object> body) {
        requireManager();
        boolean wecom = bool(body == null ? null : body.get("wecomLoginEnabled"));
        boolean wechat = bool(body == null ? null : body.get("wechatLoginEnabled"));
        String openAppId = body != null && body.containsKey("wechatOpenAppId")
                ? text(body.get("wechatOpenAppId")) : null;
        String openAppSecret = body != null && body.containsKey("wechatOpenAppSecret")
                ? text(body.get("wechatOpenAppSecret")) : null;
        return Result.ok(oauthLoginService.saveAdminConfig(UserContext.orgId(), wecom, wechat,
                openAppId, openAppSecret));
    }

    private String text(Object raw) {
        return raw == null ? "" : String.valueOf(raw).trim();
    }

    private boolean bool(Object raw) {
        if (raw instanceof Boolean value) {
            return value;
        }
        String text = raw == null ? "" : String.valueOf(raw).trim();
        return "1".equals(text) || "true".equalsIgnoreCase(text);
    }

    private void requireManager() {
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin() && !scopeService.hasMenu("/pc/settings")) {
            throw new BizException(403, "当前角色未开通系统设置菜单权限，请联系校长在「系统设置 · 角色与权限」中开启");
        }
    }
}
