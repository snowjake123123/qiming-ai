package com.qiming.ai.service;

import com.qiming.ai.common.UserContext;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 工作台汇总：待办与消息的统一出数口。
 *
 * <p>侧栏 / 顶栏 badge、工作台概览卡、待办页 Tab 计数、消息未读、移动端底栏都读这里，
 * 保证同一个业务事件在四个位置数字一致（以前各查各表，出现 3 / 2 / 0 / 1 四种口径）。</p>
 *
 * <p>5 秒缓存，写操作（完成待办 / 新建待办 / 标记已读 / 审批）后主动失效。</p>
 */
@Service
@RequiredArgsConstructor
public class WorkbenchSummaryService {

    /**
     * 缓存 5 秒：既挡住工作台 / 侧栏 / 移动底栏的重复请求，又保证业务终态（如合同作废）
     * 在验收要求的 5 秒内反映到 badge；完成待办、标记已读、审批等写操作会立即失效缓存。
     */
    private static final long CACHE_TTL_MS = 5_000L;

    private final TodoService todoService;
    private final MessageService messageService;
    private final ApprovalTodoSyncService approvalTodoSyncService;

    private final Map<String, Entry> cache = new ConcurrentHashMap<>();

    public Map<String, Object> summary() {
        String role = UserContext.get().role();
        Long orgId = UserContext.orgId();
        Long userId = UserContext.userId();
        String key = orgId + ":" + userId + ":" + role;
        Entry cached = cache.get(key);
        long now = System.currentTimeMillis();
        if (cached != null && now - cached.at < CACHE_TTL_MS) {
            return cached.data;
        }

        Map<String, Object> todo;
        if ("PARENT".equals(role)) {
            // 家长没有内部待办，只有与孩子相关的通知
            Map<String, Object> empty = new LinkedHashMap<>();
            empty.put("total", 0L);
            empty.put("overdue", 0L);
            empty.put("byCategory", Map.of());
            todo = empty;
        } else {
            // 待办列表 / 汇总读取时把待审批业务单同步成待办，保证审批 Tab 有数
            approvalTodoSyncService.syncIfDue(orgId);
            todo = todoService.pendingStats();
        }

        Map<String, Object> message = new LinkedHashMap<>();
        if ("PARENT".equals(role)) {
            message.put("unread", messageService.inbox(orgId, MessageService.RECEIVER_PARENT, null, 1, 1)
                    .getOrDefault("unread", 0));
        } else {
            message.put("unread", messageService.unreadStaff(orgId, userId));
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("todo", todo);
        data.put("message", message);
        data.put("cachedAt", now);
        cache.put(key, new Entry(now, data));
        return data;
    }

    /** 写操作后让该企业的汇总缓存失效，badge 立刻反映最新数字 */
    public void invalidate(Long orgId) {
        if (orgId == null) {
            return;
        }
        String prefix = orgId + ":";
        cache.keySet().removeIf(key -> key.startsWith(prefix));
    }

    private record Entry(long at, Map<String, Object> data) {
    }
}
