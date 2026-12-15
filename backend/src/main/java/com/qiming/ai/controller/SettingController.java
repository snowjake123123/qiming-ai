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
        settingService.save(UserContext.orgId(), body);
        return Result.ok(settingService.view(UserContext.orgId()));
    }

    private void requireManager() {
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin()) {
            throw new BizException(403, "仅校长或平台管理员可查看系统设置");
        }
    }
}
