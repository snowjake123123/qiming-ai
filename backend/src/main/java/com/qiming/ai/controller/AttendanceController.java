package com.qiming.ai.controller;

import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.job.AttendanceExceptionJob;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.Map;

/**
 * 考勤异常：手动补跑异常扫描，便于当天漏扫或改了点名记录后立刻重算待办
 */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class AttendanceController {

    private final AttendanceExceptionJob attendanceExceptionJob;
    private final ScopeService scopeService;

    /**
     * 手动补跑本机构的考勤异常扫描，date 缺省为今天；重复扫描不会产生重复待办
     */
    @PostMapping("/attendance/exception-scan")
    public Result<Map<String, Object>> exceptionScan(@RequestParam(required = false) String date) {
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin()) {
            throw new BizException(403, "仅校长或平台管理员可手动补跑考勤异常扫描");
        }
        LocalDate day;
        try {
            day = date == null || date.isBlank() ? LocalDate.now() : LocalDate.parse(date.trim());
        } catch (Exception e) {
            throw new BizException("日期格式不正确，请使用 yyyy-MM-dd");
        }
        return Result.ok(attendanceExceptionJob.scan(UserContext.orgId(), day));
    }
}
