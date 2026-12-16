package com.qiming.ai.service.report;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.Campus;
import com.qiming.ai.entity.Org;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.CampusMapper;
import com.qiming.ai.mapper.OrgMapper;
import com.qiming.ai.mapper.SysUserMapper;
import com.qiming.ai.service.ActionPermissionService;
import com.qiming.ai.service.SettingService;
import com.qiming.ai.service.report.ReportPdfModel.Report;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 报表 PDF 导出编排：权限与数据范围 → 数据组装 → 渲染 → 留痕 / 下载中心。
 *
 * <p>同步阈值默认 2000 行：不超过直接返回文件流；超过转异步任务（202 + taskId），
 * 生成结果落在临时目录，保留 7 天，过期由定时任务清理。每次导出（含失败）都写
 * {@code report_export_log}，满足审计要求。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReportPdfExportService {

    public static final String ACTION_EXPORT = ScopeService.ACTION_REPORT_EXPORT;
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMddHHmm");
    private static final DateTimeFormatter SHOW = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final AtomicInteger THREAD_SEQ = new AtomicInteger();

    private final JdbcTemplate jdbcTemplate;
    private final ReportPdfDataService dataService;
    private final ReportPdfRenderer renderer;
    private final ActionPermissionService actionPermissionService;
    private final ScopeService scopeService;
    private final CampusMapper campusMapper;
    private final SysUserMapper userMapper;
    private final OrgMapper orgMapper;
    private final SettingService settingService;

    @Value("${qiming.report.pdf.dir:}")
    private String configuredDir;

    @Value("${qiming.report.pdf.sync-threshold:2000}")
    private int syncThreshold;

    @Value("${qiming.report.pdf.retention-days:7}")
    private int retentionDays;

    /** 同时渲染上限：PDFBox 单个文档内存占用高，并发必须封顶 */
    private static final int RENDER_CONCURRENCY = 2;
    /** 异步任务排队上限：满了直接拒绝，避免任务对象（含整张报表数据）无限堆积 */
    private static final int MAX_PENDING_TASKS = 8;
    private static final long RENDER_WAIT_SECONDS = 8L;
    private static final long ASYNC_RENDER_WAIT_SECONDS = 60L;

    private final Semaphore renderPermits = new Semaphore(RENDER_CONCURRENCY);

    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(
            RENDER_CONCURRENCY, RENDER_CONCURRENCY, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(MAX_PENDING_TASKS),
            runnable -> {
                Thread thread = new Thread(runnable, "report-pdf-" + THREAD_SEQ.incrementAndGet());
                thread.setDaemon(true);
                return thread;
            },
            new ThreadPoolExecutor.AbortPolicy());

    public record ExportRequest(String from, String to, Long campusId, Map<String, Object> filters) {
    }

    public record ExportResponse(boolean async, String taskId, String fileName, int rowCount, byte[] content) {
    }

    // ==================== 导出 ====================

    public ExportResponse export(String code, ExportRequest body, String ip) {
        Long orgId = UserContext.orgId();
        Long userId = UserContext.userId();
        String role = UserContext.get().role();
        if (!dataService.supports(code)) {
            throw new BizException("不支持的报表：" + code + "（可选：" + String.join(" / ", ReportPdfDataService.CODES) + "）");
        }
        requireAction(orgId, role, ACTION_EXPORT, "导出报表");
        boolean viewAll = scopeService.canViewAllReports();

        LocalDate start = parseDate(body == null ? null : body.from(), LocalDate.now().withDayOfMonth(1));
        LocalDate end = parseDate(body == null ? null : body.to(), LocalDate.now());
        if (end.isBefore(start)) {
            end = start;
        }
        if (YearMonth.from(start).until(YearMonth.from(end), java.time.temporal.ChronoUnit.MONTHS) > 36) {
            throw new BizException("统计区间不能超过 36 个月，请缩小范围");
        }

        // 校区范围与页面、CSV 同一口径：无「跨校区看数」只能导出本校区，跨校区请求 4032
        Long campusId = scopeService.reportCampusFilter(body == null ? null : body.campusId());
        SysUser operator = userMapper.selectById(userId);
        String exporter = operator == null || operator.getName() == null ? "—" : operator.getName();
        Org org = orgMapper.selectById(orgId);
        String orgName = org == null || org.getName() == null ? "启明AI" : org.getName();
        String campusName = campusName(campusId);
        List<Long> scopedStudents = scopeService.reportVisibleStudentIds();

        ReportPdfDataService.DataRequest request = new ReportPdfDataService.DataRequest(
                orgId, start, end, campusId, campusName, orgName, scopedStudents, !viewAll,
                body == null ? null : body.filters());
        Report report = dataService.build(code, request);
        int rowCount = report.rows().size();
        boolean watermark = watermarkEnabled(orgId);
        ReportPdfRenderer.PdfMeta meta = new ReportPdfRenderer.PdfMeta(exporter, LocalDateTime.now(), watermark);
        String fileName = fileName(report, start, end, campusName);

        if (rowCount > syncThreshold) {
            // 重复点击：10 分钟内同人同报表同区间直接返回未完成任务，避免重复生成
            Map<String, Object> running = findRunning(orgId, userId, code, start, end, campusId);
            if (running != null) {
                return new ExportResponse(true, String.valueOf(running.get("task_id")), fileName, rowCount, null);
            }
            String taskId = UUID.randomUUID().toString().replace("-", "");
            insertLog(taskId, orgId, report, start, end, campusId, campusName, "PENDING", 0,
                    rowCount, exporter, userId, ip);
            try {
                executor.execute(() -> renderAsync(taskId, report, meta, orgId, userId, exporter, fileName));
            } catch (java.util.concurrent.RejectedExecutionException e) {
                updateLog(taskId, "FAILED", 0, rowCount, 0, null, null, "导出队列已满");
                throw new BizException(429, "报表导出任务排队已满（最多 " + MAX_PENDING_TASKS + " 个待处理），请稍后重试");
            }
            return new ExportResponse(true, taskId, fileName, rowCount, null);
        }

        String taskId = UUID.randomUUID().toString().replace("-", "");
        try {
            byte[] content = renderWithPermit(report, meta, RENDER_WAIT_SECONDS);
            Path path = writeFile(taskId, content);
            insertLog(taskId, orgId, report, start, end, campusId, campusName, "SUCCESS", 100,
                    rowCount, exporter, userId, ip);
            updateLog(taskId, "SUCCESS", 100, rowCount, content.length, fileName, path.toString(), null);
            return new ExportResponse(false, taskId, fileName, rowCount, content);
        } catch (Exception e) {
            insertLog(taskId, orgId, report, start, end, campusId, campusName, "FAILED", 0,
                    rowCount, exporter, userId, ip);
            updateLog(taskId, "FAILED", 0, rowCount, 0, null, null, truncate(e.getMessage(), 240));
            log.warn("report pdf export failed: code={}, org={}, error={}", code, orgId, e.getMessage());
            throw new BizException("报表生成失败：" + truncate(e.getMessage(), 120));
        }
    }

    /**
     * 渲染闸门：同一时刻最多 RENDER_CONCURRENCY 个 PDF 在渲染，
     * 拿不到许可直接快速失败（429），把内存压力挡在队列之前。
     */
    private byte[] renderWithPermit(Report report, ReportPdfRenderer.PdfMeta meta, long waitSeconds)
            throws IOException {
        boolean acquired;
        try {
            acquired = renderPermits.tryAcquire(waitSeconds, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BizException(503, "报表生成被中断，请重试");
        }
        if (!acquired) {
            throw new BizException(429, "当前报表生成任务较多，请稍后重试");
        }
        try {
            return renderer.render(report, meta);
        } finally {
            renderPermits.release();
        }
    }

    private void renderAsync(String taskId, Report report, ReportPdfRenderer.PdfMeta meta,
                             Long orgId, Long userId, String exporter, String fileName) {
        // 异步线程没有登录态，数据已在请求线程组装完成，这里只做渲染与落盘
        updateProgress(taskId, "RUNNING", 30);
        try {
            byte[] content = renderWithPermit(report, meta, ASYNC_RENDER_WAIT_SECONDS);
            updateProgress(taskId, "RUNNING", 80);
            Path path = writeFile(taskId, content);
            updateLog(taskId, "SUCCESS", 100, report.rows().size(), content.length, fileName,
                    path.toString(), null);
        } catch (Exception e) {
            updateLog(taskId, "FAILED", 0, report.rows().size(), 0, null, null,
                    truncate(e.getMessage(), 240));
            log.warn("async report pdf failed: task={}, org={}, user={}, error={}",
                    taskId, orgId, userId, e.getMessage());
        }
    }

    // ==================== 下载中心 ====================

    public List<Map<String, Object>> tasks(String mine, int limit) {
        Long orgId = UserContext.orgId();
        String role = UserContext.get().role();
        requireAction(orgId, role, ACTION_EXPORT, "导出报表");
        boolean viewAll = scopeService.canViewAllReports();
        boolean onlyMine = "1".equals(mine) || "true".equalsIgnoreCase(mine) || !viewAll;
        int size = Math.max(1, Math.min(limit, 100));
        String sql = "SELECT task_id, report_code, report_name, from_date, to_date, campus_name, status,"
                + " progress, row_count, file_size, file_name, expire_at, exported_name, error_message, created_at"
                + " FROM report_export_log WHERE org_id = ?"
                + (onlyMine ? " AND exported_by = ?" : "")
                + " ORDER BY id DESC LIMIT " + size;
        List<Map<String, Object>> rows = onlyMine
                ? jdbcTemplate.query(sql, (rs, i) -> taskRow(rs), orgId, UserContext.userId())
                : jdbcTemplate.query(sql, (rs, i) -> taskRow(rs), orgId);
        cleanupExpired();
        rows.forEach(row -> {
            if ("SUCCESS".equals(row.get("status")) && isExpired(row.get("expireAt"))) {
                row.put("status", "EXPIRED");
                row.put("statusLabel", "已过期");
            }
        });
        return rows;
    }

    public Map<String, Object> task(String taskId) {
        Long orgId = UserContext.orgId();
        String role = UserContext.get().role();
        requireAction(orgId, role, ACTION_EXPORT, "导出报表");
        Map<String, Object> row = jdbcTemplate.query(
                "SELECT task_id, report_code, report_name, from_date, to_date, campus_name, status,"
                        + " progress, row_count, file_size, file_name, file_path, expire_at, exported_by,"
                        + " exported_name, error_message, created_at FROM report_export_log"
                        + " WHERE org_id = ? AND task_id = ?",
                rs -> rs.next() ? taskRow(rs) : null, orgId, taskId);
        if (row == null) {
            throw new BizException(404, "导出任务不存在或已清理");
        }
        Long owner = row.get("exportedBy") == null ? null : ((Number) row.get("exportedBy")).longValue();
        if (!Objects.equals(owner, UserContext.userId()) && !scopeService.canViewAllReports()) {
            throw new BizException(4031, "只能查看自己发起的导出任务");
        }
        if ("SUCCESS".equals(row.get("status")) && isExpired(row.get("expireAt"))) {
            row.put("status", "EXPIRED");
            row.put("statusLabel", "已过期");
        }
        return row;
    }

    public DownloadFile download(String taskId) {
        Map<String, Object> row = task(taskId);
        // 过期优先于状态判断：过期任务状态已被翻译成 EXPIRED，需要给出明确的重新导出提示
        if (isExpired(row.get("expireAt"))) {
            throw new BizException(410, "文件已过期（保留 " + retentionDays + " 天），请重新导出");
        }
        if (!"SUCCESS".equals(row.get("status"))) {
            throw new BizException("文件尚未生成完成或已失败，请稍后重试");
        }
        Object pathValue = null;
        List<String> paths = jdbcTemplate.query("SELECT file_path FROM report_export_log WHERE task_id = ?",
                (rs, i) -> rs.getString(1), taskId);
        if (!paths.isEmpty()) {
            pathValue = paths.get(0);
        }
        if (pathValue == null) {
            throw new BizException(410, "文件已被清理，请重新导出");
        }
        Path path = Paths.get(String.valueOf(pathValue));
        if (!Files.exists(path)) {
            throw new BizException(410, "文件已被清理，请重新导出");
        }
        try {
            return new DownloadFile(String.valueOf(row.get("fileName")), Files.readAllBytes(path));
        } catch (IOException e) {
            throw new BizException("文件读取失败：" + e.getMessage());
        }
    }

    public record DownloadFile(String fileName, byte[] content) {
    }

    /** 过期清理：每天 04:25 删除 7 天前的文件并标记 EXPIRED */
    @Scheduled(cron = "0 25 4 * * ?")
    public void cleanupExpired() {
        try {
            List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                    "SELECT task_id, file_path FROM report_export_log WHERE expire_at IS NOT NULL"
                            + " AND expire_at < ? AND status <> 'EXPIRED' LIMIT 200",
                    Timestamp.valueOf(LocalDateTime.now()));
            for (Map<String, Object> row : rows) {
                Object path = row.get("file_path");
                if (path != null) {
                    try {
                        Files.deleteIfExists(Paths.get(String.valueOf(path)));
                    } catch (IOException e) {
                        log.debug("report pdf delete failed: {}", e.getMessage());
                    }
                }
                jdbcTemplate.update("UPDATE report_export_log SET status = 'EXPIRED', updated_at = ? WHERE task_id = ?",
                        Timestamp.valueOf(LocalDateTime.now()), row.get("task_id"));
            }
        } catch (Exception e) {
            log.warn("cleanup expired report pdf failed: {}", e.getMessage());
        }
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdownNow();
    }

    // ==================== 权限与范围 ====================

    private void requireAction(Long orgId, String role, String code, String scene) {
        if (!actionPermissionService.allowed(orgId, role, code)) {
            String name = actionPermissionService.actionName(code);
            throw new BizException(4031, "你没有「" + (name == null ? scene : name)
                    + "」的操作权限，请联系校长在「权限设置」中开通");
        }
    }

    private String campusName(Long campusId) {
        if (campusId == null) {
            return "全部校区";
        }
        Campus campus = campusMapper.selectById(campusId);
        return campus == null || campus.getName() == null ? "校区 #" + campusId : campus.getName();
    }

    private boolean watermarkEnabled(Long orgId) {
        String value = settingService.get(orgId, "report.pdf.watermark");
        if (value == null || value.isBlank()) {
            return true;
        }
        String normalized = value.trim().toLowerCase();
        return !List.of("0", "false", "off", "no", "close", "closed").contains(normalized);
    }

    private LocalDate parseDate(String text, LocalDate fallback) {
        if (text == null || text.isBlank()) {
            return fallback;
        }
        try {
            return LocalDate.parse(text.trim());
        } catch (Exception e) {
            return fallback;
        }
    }

    private String fileName(Report report, LocalDate start, LocalDate end, String campusName) {
        String range = start.format(DateTimeFormatter.BASIC_ISO_DATE) + "-" + end.format(DateTimeFormatter.BASIC_ISO_DATE);
        String name = report.title() + "_" + range + "_" + campusName + "_"
                + LocalDateTime.now().format(STAMP) + ".pdf";
        return name.replaceAll("[\\\\/:*?\"<>|\\s]+", "-");
    }

    private Path reportDir() {
        String dir = configuredDir == null || configuredDir.isBlank()
                ? System.getProperty("java.io.tmpdir") + "/qiming-report-pdf"
                : configuredDir;
        Path path = Paths.get(dir);
        try {
            Files.createDirectories(path);
        } catch (IOException e) {
            throw new BizException("报表目录不可用：" + e.getMessage());
        }
        return path;
    }

    private Path writeFile(String taskId, byte[] content) throws IOException {
        Path path = reportDir().resolve(taskId + ".pdf");
        Files.write(path, content);
        return path;
    }

    // ==================== 留痕 ====================

    private void insertLog(String taskId, Long orgId, Report report, LocalDate start, LocalDate end,
                           Long campusId, String campusName, String status, int progress, int rowCount,
                           String exporter, Long userId, String ip) {
        jdbcTemplate.update("INSERT INTO report_export_log (task_id, org_id, report_code, report_name,"
                        + " from_date, to_date, campus_id, campus_name, status, progress, row_count, file_size,"
                        + " expire_at, exported_by, exported_name, ip, created_at, updated_at)"
                        + " VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                taskId, orgId, report.code(), report.title(), Date.valueOf(start), Date.valueOf(end),
                campusId, campusName, status, progress, rowCount, 0L,
                Timestamp.valueOf(LocalDateTime.now().plusDays(retentionDays)),
                userId, exporter, truncate(ip, 64), Timestamp.valueOf(LocalDateTime.now()),
                Timestamp.valueOf(LocalDateTime.now()));
    }

    private void updateProgress(String taskId, String status, int progress) {
        try {
            jdbcTemplate.update("UPDATE report_export_log SET status = ?, progress = ?, updated_at = ? WHERE task_id = ?",
                    status, progress, Timestamp.valueOf(LocalDateTime.now()), taskId);
        } catch (Exception e) {
            log.debug("update task progress failed: {}", e.getMessage());
        }
    }

    private void updateLog(String taskId, String status, int progress, int rowCount, long fileSize,
                           String fileName, String filePath, String error) {
        try {
            jdbcTemplate.update("UPDATE report_export_log SET status = ?, progress = ?, row_count = ?,"
                            + " file_size = ?, file_name = ?, file_path = ?, error_message = ?, updated_at = ?"
                            + " WHERE task_id = ?",
                    status, progress, rowCount, fileSize, fileName, filePath, error,
                    Timestamp.valueOf(LocalDateTime.now()), taskId);
        } catch (Exception e) {
            log.warn("update report export log failed: {}", e.getMessage());
        }
    }

    private Map<String, Object> findRunning(Long orgId, Long userId, String code,
                                            LocalDate start, LocalDate end, Long campusId) {
        String sql = "SELECT task_id FROM report_export_log WHERE org_id = ? AND exported_by = ?"
                + " AND report_code = ? AND from_date = ? AND to_date = ?"
                + (campusId == null ? " AND campus_id IS NULL" : " AND campus_id = ?")
                + " AND status IN ('PENDING','RUNNING') AND created_at > ? ORDER BY id DESC LIMIT 1";
        List<Object> args = new ArrayList<>(List.of(orgId, userId, code, Date.valueOf(start), Date.valueOf(end)));
        if (campusId != null) {
            args.add(campusId);
        }
        args.add(Timestamp.valueOf(LocalDateTime.now().minusMinutes(10)));
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql, args.toArray());
        return rows.isEmpty() ? null : rows.get(0);
    }

    private Map<String, Object> taskRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        Map<String, Object> row = new LinkedHashMap<>();
        String taskId = rs.getString("task_id");
        String status = rs.getString("status");
        row.put("taskId", taskId);
        row.put("reportCode", rs.getString("report_code"));
        row.put("reportName", rs.getString("report_name"));
        Date from = rs.getDate("from_date");
        Date to = rs.getDate("to_date");
        row.put("from", from == null ? null : from.toLocalDate().toString());
        row.put("to", to == null ? null : to.toLocalDate().toString());
        row.put("campusName", rs.getString("campus_name"));
        row.put("status", status);
        row.put("statusLabel", statusLabel(status));
        row.put("progress", rs.getInt("progress"));
        row.put("rowCount", rs.getInt("row_count"));
        row.put("fileSize", rs.getLong("file_size"));
        row.put("fileName", rs.getString("file_name"));
        Timestamp expire = rs.getTimestamp("expire_at");
        row.put("expireAt", expire == null ? null : expire.toLocalDateTime().format(SHOW));
        Timestamp created = rs.getTimestamp("created_at");
        row.put("createdAt", created == null ? null : created.toLocalDateTime().format(SHOW));
        try {
            row.put("exportedBy", rs.getLong("exported_by"));
        } catch (Exception ignored) {
            row.put("exportedBy", null);
        }
        try {
            row.put("exportedName", rs.getString("exported_name"));
        } catch (Exception ignored) {
            row.put("exportedName", null);
        }
        try {
            row.put("errorMessage", rs.getString("error_message"));
        } catch (Exception ignored) {
            row.put("errorMessage", null);
        }
        if ("SUCCESS".equals(status)) {
            row.put("fileUrl", "/api/reports/export/tasks/" + taskId + "/file");
        }
        return row;
    }

    private boolean isExpired(Object expireAt) {
        if (expireAt == null) {
            return false;
        }
        try {
            LocalDateTime time = LocalDateTime.parse(String.valueOf(expireAt), SHOW);
            return time.isBefore(LocalDateTime.now());
        } catch (Exception e) {
            return false;
        }
    }

    private String statusLabel(String status) {
        return switch (String.valueOf(status)) {
            case "PENDING" -> "排队中";
            case "RUNNING" -> "生成中";
            case "SUCCESS" -> "已完成";
            case "FAILED" -> "失败";
            case "EXPIRED" -> "已过期";
            default -> status;
        };
    }

    private String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }
}
