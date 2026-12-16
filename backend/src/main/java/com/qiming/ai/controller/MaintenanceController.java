package com.qiming.ai.controller;

import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.job.DailyMaintenanceJob;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 运维维护：手动触发每日维护任务，便于排障与上线验收
 */
@RestController
@RequestMapping("/api/system")
@RequiredArgsConstructor
public class MaintenanceController {

    private final DailyMaintenanceJob dailyMaintenanceJob;
    private final com.qiming.ai.job.ShopSeatReleaseJob shopSeatReleaseJob;
    private final ScopeService scopeService;

    /**
     * 手动跑一次每日维护：积分月度重置、续费任务生成、课包到期作废与提醒
     */
    @PostMapping("/maintenance/daily")
    public Result<Map<String, Object>> runDaily() {
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin()) {
            throw new BizException(403, "仅校长或平台管理员可执行维护任务");
        }
        return Result.ok(dailyMaintenanceJob.run());
    }

    /**
     * 手动跑一次锁座超时释放：上线验收 / 排障用，与每分钟定时任务同一套逻辑
     */
    @PostMapping("/maintenance/shop-seat-release")
    public Result<Map<String, Object>> runSeatRelease() {
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin()) {
            throw new BizException(403, "仅校长或平台管理员可执行维护任务");
        }
        return Result.ok(shopSeatReleaseJob.run());
    }
}
