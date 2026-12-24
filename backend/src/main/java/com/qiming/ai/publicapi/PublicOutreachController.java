package com.qiming.ai.publicapi;

import com.qiming.ai.common.Result;
import com.qiming.ai.service.OutreachService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * 主动触达公开 H5 接口：随机短链 code，不暴露手机号；记录点击、留资意向与退订
 */
@RestController
@RequestMapping("/api/public/outreach")
@RequiredArgsConstructor
public class PublicOutreachController {

    private final OutreachService outreachService;

    @GetMapping("/{code}")
    public Result<Map<String, Object>> view(@PathVariable String code) {
        return Result.ok(outreachService.publicView(code));
    }

    @PostMapping("/{code}/submit")
    public Result<Map<String, Object>> submit(@PathVariable String code,
                                              @RequestBody Map<String, Object> body) {
        return Result.ok(outreachService.publicSubmit(code, body == null ? Map.of() : body));
    }

    @PostMapping("/{code}/opt-out")
    public Result<Map<String, Object>> optOut(@PathVariable String code) {
        return Result.ok(outreachService.publicOptOut(code));
    }
}
