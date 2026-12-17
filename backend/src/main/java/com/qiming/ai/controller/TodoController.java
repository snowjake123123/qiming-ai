package com.qiming.ai.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.PageSlice;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.Campus;
import com.qiming.ai.entity.SysTodo;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.CampusMapper;
import com.qiming.ai.mapper.SysUserMapper;
import com.qiming.ai.service.ApprovalTodoSyncService;
import com.qiming.ai.service.TodoService;
import com.qiming.ai.service.TodoTargetService;
import com.qiming.ai.service.WorkbenchSummaryService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 统一待办：AI 转人工、低分回访、家长会跟进都汇总到这里
 */
@RestController
@RequestMapping("/api/todos")
@RequiredArgsConstructor
public class TodoController {

    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final TodoService todoService;
    private final ApprovalTodoSyncService approvalTodoSyncService;
    private final WorkbenchSummaryService summaryService;
    private final ScopeService scopeService;
    private final SysUserMapper userMapper;
    private final CampusMapper campusMapper;

    /**
     * 待办列表：审批类待办在这里与业务单据同源（读取时自动同步一次），
     * 每行返回 category（四个 Tab 归属）与 target（统一跳转落点）。
     */
    @GetMapping
    public Result<List<Map<String, Object>>> list(@RequestParam(required = false) String status,
                                                  @RequestParam(required = false) String category,
                                                  @RequestParam(required = false) Integer page,
                                                  @RequestParam(required = false) Integer size) {
        if (status != null && !status.isBlank() && !"ALL".equalsIgnoreCase(status)
                && !List.of("PENDING", "DONE").contains(status.trim().toUpperCase())) {
            throw new BizException(400, "待办状态只能是 PENDING、DONE 或 ALL");
        }
        if (category != null && !category.isBlank() && !"ALL".equalsIgnoreCase(category)
                && !TodoService.CATEGORIES.contains(category.trim().toUpperCase())) {
            throw new BizException(400, "待办分类只能是 APPROVAL、TEACHING、FINANCE、CONTRACT 或 ALL");
        }
        PageSlice.validate(page, size, 200);
        // 校长 / 平台管理员打开待办或工作台时，把待审批业务单同步成待办
        if (scopeService.isBoss() || scopeService.isPlatformAdmin()) {
            approvalTodoSyncService.syncIfDue(UserContext.orgId());
        }
        List<SysTodo> todos = todoService.list(status);
        String categoryFilter = category == null ? "" : category.trim().toUpperCase();
        if (!categoryFilter.isBlank() && !"ALL".equals(categoryFilter)) {
            todos = todos.stream()
                    .filter(todo -> categoryFilter.equals(TodoService.categoryOf(todo.getType())))
                    .toList();
        }
        Map<Long, SysUser> users = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getOrgId, UserContext.orgId())).stream()
                .collect(Collectors.toMap(SysUser::getId, Function.identity(), (a, b) -> a));
        Map<Long, String> campuses = campusMapper.selectList(new LambdaQueryWrapper<Campus>()
                        .eq(Campus::getOrgId, UserContext.orgId())).stream()
                .collect(Collectors.toMap(Campus::getId, Campus::getName, (a, b) -> a));
        LocalDateTime now = LocalDateTime.now();
        List<Map<String, Object>> rows = todos.stream().map(todo -> {
            SysUser assignee = todo.getAssigneeId() == null ? null : users.get(todo.getAssigneeId());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", todo.getId());
            row.put("type", todo.getType());
            row.put("category", TodoService.categoryOf(todo.getType()));
            row.put("title", todo.getTitle());
            row.put("content", todo.getContent());
            row.put("refType", todo.getRefType());
            row.put("refId", todo.getRefId());
            row.put("target", TodoTargetService.target(todo.getType(), todo.getRefId()));
            row.put("campusId", todo.getCampusId());
            row.put("campusName", todo.getCampusId() == null ? "" : campuses.getOrDefault(todo.getCampusId(), ""));
            row.put("assigneeId", todo.getAssigneeId());
            row.put("assigneeName", assignee == null ? "" : assignee.getName());
            row.put("dueAt", todo.getDueAt());
            row.put("status", todo.getStatus());
            row.put("overdueNotified", todo.getOverdueNotified());
            row.put("createdAt", todo.getCreatedAt());
            row.put("doneAt", todo.getDoneAt());
            boolean overdue = "PENDING".equals(todo.getStatus()) && todo.getDueAt() != null
                    && todo.getDueAt().isBefore(now);
            row.put("overdue", overdue);
            row.put("overdueHours", overdue
                    ? Math.max(1, Duration.between(todo.getDueAt(), now).toHours()) : 0);
            return row;
        }).toList();
        return Result.ok(PageSlice.slice(rows, page, size));
    }

    public record CreateRequest(String title, String content, Long assigneeId, String dueAt) {
    }

    @PostMapping
    public Result<SysTodo> create(@RequestBody CreateRequest request) {
        if (request.title() == null || request.title().isBlank()) {
            throw new BizException("请填写待办标题");
        }
        LocalDateTime dueAt = null;
        if (request.dueAt() != null && !request.dueAt().isBlank()) {
            try {
                dueAt = LocalDateTime.parse(request.dueAt().trim(), DATE_TIME);
            } catch (Exception e) {
                throw new BizException("截止时间格式应为 yyyy-MM-dd HH:mm");
            }
        }
        return Result.ok(todoService.create(UserContext.orgId(), null, "MANUAL",
                request.title().trim(), request.content(), "MANUAL", null,
                request.assigneeId(), dueAt));
    }

    @PutMapping("/{id}/done")
    public Result<SysTodo> done(@PathVariable Long id) {
        SysTodo todo = todoService.done(id);
        // 待办完成后 badge 立刻减 1，不等 30 秒缓存过期
        summaryService.invalidate(UserContext.orgId());
        return Result.ok(todo);
    }
}
