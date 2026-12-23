package com.qiming.ai.controller;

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

    private void requireManager() {
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin() && !scopeService.hasMenu("/pc/settings")) {
            throw new BizException(403, "当前角色未开通系统设置菜单权限，请联系校长在「系统设置 · 角色与权限」中开启");
        }
    }
}
