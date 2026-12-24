package com.qiming.ai.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.Org;
import com.qiming.ai.entity.SysOperationLog;
import com.qiming.ai.mapper.OrgMapper;
import com.qiming.ai.mapper.SysOperationLogMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 平台基础层操作审计日志：平台管理员看全平台，校长看本企业
 */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class AuditLogController {

    private final SysOperationLogMapper logMapper;
    private final OrgMapper orgMapper;

    @GetMapping("/platform/audit-logs")
    public Result<Map<String, Object>> list(@RequestParam(required = false) String keyword,
                                            @RequestParam(required = false) String method,
                                            @RequestParam(required = false) String status,
                                            @RequestParam(required = false) String scope,
                                            @RequestParam(required = false) Long orgId,
                                            @RequestParam(required = false) String from,
                                            @RequestParam(required = false) String to,
                                            @RequestParam(required = false) Integer page,
                                            @RequestParam(required = false) Integer size,
                                            @RequestParam(required = false) Integer limit) {
        String role = UserContext.get().role();
        boolean platform = "PLATFORM_ADMIN".equals(role);
        if (!platform && !"BOSS".equals(role)) {
            throw new BizException(403, "仅平台管理员或校长可查看操作审计日志");
        }
        // 每页条数：优先 size，未传时兼容旧的 limit，默认 20，上限 100
        int pageSize = Math.max(1, Math.min(size != null ? size : (limit != null ? limit : 20), 100));
        // 页码：默认第 1 页
        int pageNo = page == null ? 1 : Math.max(1, page);
        String target = normalizeStatus(status);
        // 默认只看关键操作，隐藏标记已读 / AI 建议等高频自动调用，可按需切到全部或仅高频
        String scopeMode = normalizeScope(scope);
        // 先用同一套筛选条件统计总条数，再按 (page-1)*size 分页取当页数据
        long total = logMapper.selectCount(buildFilter(platform, orgId, method, target, from, to, keyword, scopeMode));
        // 失败条数：在相同筛选条件下追加 status != 0，避免只统计当前页
        long failed = "SUCCESS".equals(target) ? 0L
                : logMapper.selectCount(buildFilter(platform, orgId, method, "FAILED", from, to, keyword, scopeMode));
        int offset = (pageNo - 1) * pageSize;
        List<SysOperationLog> logs = offset >= total ? List.of()
                : logMapper.selectList(buildFilter(platform, orgId, method, target, from, to, keyword, scopeMode)
                        .orderByDesc(SysOperationLog::getId)
                        .last("limit " + pageSize + " offset " + offset));
        Map<Long, String> orgNames = orgMapper.selectList(new LambdaQueryWrapper<Org>()).stream()
                .collect(Collectors.toMap(Org::getId, Org::getName, (a, b) -> a));
        List<Map<String, Object>> items = logs.stream().map(log -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", log.getId());
            row.put("orgId", log.getOrgId());
            row.put("orgName", log.getOrgId() == null ? "" : orgNames.getOrDefault(log.getOrgId(), ""));
            row.put("userId", log.getUserId());
            row.put("userName", log.getUserName());
            row.put("role", log.getRole());
            row.put("method", log.getMethod());
            row.put("path", log.getPath());
            row.put("action", log.getAction());
            row.put("detail", log.getDetail());
            row.put("ip", log.getIp());
            row.put("status", log.getStatus());
            row.put("durationMs", log.getDurationMs());
            row.put("createdAt", log.getCreatedAt());
            return row;
        }).toList();
        LocalDateTime todayStart = LocalDate.now().atStartOfDay();
        LambdaQueryWrapper<SysOperationLog> todayQuery = new LambdaQueryWrapper<SysOperationLog>()
                .ge(SysOperationLog::getCreatedAt, todayStart)
                .ne(SysOperationLog::getStatus, 0);
        if (!platform) {
            todayQuery.eq(SysOperationLog::getOrgId, UserContext.orgId());
        } else if (orgId != null) {
            todayQuery.eq(SysOperationLog::getOrgId, orgId);
        }
        applyNoiseScope(todayQuery, scopeMode);
        long todayCount = logMapper.selectCount(todayQuery);
        Map<String, Object> summary = new LinkedHashMap<>();
        // summary.total 是筛选后的总条数（非当前页条数），failed 是筛选结果中的失败条数
        summary.put("total", total);
        summary.put("failed", failed);
        summary.put("todayFailed", todayCount);
        summary.put("platform", platform);
        summary.put("scope", scopeMode);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("page", pageNo);
        result.put("size", pageSize);
        result.put("total", total);
        result.put("summary", summary);
        result.put("items", items);
        return Result.ok(result);
    }

    /**
     * 统一的筛选条件构造：权限范围（平台管理员看全平台 / 校长看本企业）与其他筛选保持一致
     */
    private LambdaQueryWrapper<SysOperationLog> buildFilter(boolean platform, Long orgId, String method,
                                                           String status, String from, String to, String keyword,
                                                           String scope) {
        LambdaQueryWrapper<SysOperationLog> query = new LambdaQueryWrapper<>();
        if (!platform) {
            query.eq(SysOperationLog::getOrgId, UserContext.orgId());
        } else if (orgId != null) {
            query.eq(SysOperationLog::getOrgId, orgId);
        }
        if (method != null && !method.isBlank() && !"ALL".equalsIgnoreCase(method)) {
            query.eq(SysOperationLog::getMethod, method.trim().toUpperCase());
        }
        String target = normalizeStatus(status);
        if ("SUCCESS".equals(target)) {
            query.eq(SysOperationLog::getStatus, 0);
        } else if ("FAILED".equals(target)) {
            query.ne(SysOperationLog::getStatus, 0);
        }
        LocalDate start = parseDate(from);
        LocalDate end = parseDate(to);
        if (start != null) {
            query.ge(SysOperationLog::getCreatedAt, start.atStartOfDay());
        }
        if (end != null) {
            query.le(SysOperationLog::getCreatedAt, end.atTime(23, 59, 59));
        }
        if (keyword != null && !keyword.isBlank()) {
            String kw = keyword.trim();
            query.and(w -> w.like(SysOperationLog::getPath, kw)
                    .or().like(SysOperationLog::getAction, kw)
                    .or().like(SysOperationLog::getUserName, kw)
                    .or().like(SysOperationLog::getDetail, kw));
        }
        applyNoiseScope(query, scope);
        return query;
    }

    /** 高频只读 / AI 建议 / 登录等非关键变更路径：默认从关键操作视图中排除，可切到全部或仅高频查看 */
    private static final List<String> NOISE_PATHS = List.of(
            "/api/wecom/read",
            "/ai-suggestions",
            "/api/wecom/ai-preview",
            "/api/wecom/service-state",
            "/api/wecom/quality/precheck",
            "/api/ai/ask",
            "/api/ai/student-report",
            "/api/ai/lead-insight",
            "/api/ai/minutes",
            "/api/ai/announcement",
            "/api/scripts/",
            "/api/marketing/clone-videos/estimate"
    );

    private void applyNoiseScope(LambdaQueryWrapper<SysOperationLog> query, String scope) {
        if ("ALL".equals(scope)) {
            return;
        }
        if ("NOISE".equals(scope)) {
            query.and(w -> {
                boolean first = true;
                for (String noisePath : NOISE_PATHS) {
                    if (first) {
                        w.like(SysOperationLog::getPath, noisePath);
                        first = false;
                    } else {
                        w.or().like(SysOperationLog::getPath, noisePath);
                    }
                }
                w.or().like(SysOperationLog::getPath, "/api/auth/login");
            });
            return;
        }
        // 关键操作：排除高频自动调用，以及成功的常规登录（保留登录失败与异常）
        query.and(w -> {
            for (String noisePath : NOISE_PATHS) {
                w.notLike(SysOperationLog::getPath, noisePath);
            }
            w.and(x -> x.notLike(SysOperationLog::getPath, "/api/auth/login")
                    .or().ne(SysOperationLog::getStatus, 0));
        });
    }

    private static String normalizeScope(String scope) {
        if (scope == null || scope.isBlank() || "KEY".equalsIgnoreCase(scope.trim())) {
            return "KEY";
        }
        String value = scope.trim().toUpperCase();
        return "ALL".equals(value) || "NOISE".equals(value) ? value : "KEY";
    }

    private static String normalizeStatus(String status) {
        if (status == null || status.isBlank() || "ALL".equalsIgnoreCase(status)) {
            return "ALL";
        }
        String target = status.trim().toUpperCase();
        return "SUCCESS".equals(target) || "FAILED".equals(target) ? target : "ALL";
    }

    @SuppressWarnings("unused")
    private String nameOf(Map<Long, String> names, Long id) {
        return id == null ? "" : names.getOrDefault(id, "");
    }

    private static LocalDate parseDate(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(text.trim());
        } catch (Exception e) {
            return null;
        }
    }
}
