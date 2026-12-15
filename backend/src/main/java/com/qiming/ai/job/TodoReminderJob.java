package com.qiming.ai.job;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.entity.SysTodo;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.SysTodoMapper;
import com.qiming.ai.mapper.SysUserMapper;
import com.qiming.ai.service.TodoService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 待办到期提醒与超时升级：
 * 到期后标记一次（前端展示逾期），超过 24 小时仍未完成则升级给校长，避免待办躺着没人管
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TodoReminderJob {

    private final SysTodoMapper todoMapper;
    private final SysUserMapper userMapper;
    private final TodoService todoService;

    @Scheduled(cron = "0 */10 * * * ?")
    public void run() {
        LocalDateTime now = LocalDateTime.now();
        markOverdue(now);
        escalateStale(now);
    }

    private void markOverdue(LocalDateTime now) {
        List<SysTodo> due = todoMapper.selectList(new LambdaQueryWrapper<SysTodo>()
                .eq(SysTodo::getStatus, "PENDING")
                .le(SysTodo::getDueAt, now)
                .and(w -> w.isNull(SysTodo::getOverdueNotified).or().eq(SysTodo::getOverdueNotified, 0))
                .last("limit 200"));
        for (SysTodo todo : due) {
            todo.setOverdueNotified(1);
            todoMapper.updateById(todo);
        }
        if (!due.isEmpty()) {
            log.info("todo overdue marked count={}", due.size());
        }
    }

    private void escalateStale(LocalDateTime now) {
        List<SysTodo> stale = todoMapper.selectList(new LambdaQueryWrapper<SysTodo>()
                .eq(SysTodo::getStatus, "PENDING")
                .le(SysTodo::getDueAt, now.minusHours(24))
                .last("limit 200"));
        for (SysTodo todo : stale) {
            Long exists = todoMapper.selectCount(new LambdaQueryWrapper<SysTodo>()
                    .eq(SysTodo::getType, "TODO_ESCALATED")
                    .eq(SysTodo::getRefType, "TODO")
                    .eq(SysTodo::getRefId, todo.getId()));
            if (exists != null && exists > 0) {
                continue;
            }
            Long bossId = bossOf(todo.getOrgId());
            if (bossId == null || bossId.equals(todo.getAssigneeId())) {
                continue;
            }
            todoService.create(todo.getOrgId(), todo.getCampusId(), "TODO_ESCALATED",
                    "超时未处理：" + todo.getTitle(),
                    "该待办已超过 24 小时未完成，请督促跟进。原截止时间 " + todo.getDueAt()
                            + "，内容：" + (todo.getContent() == null ? "" : todo.getContent()),
                    "TODO", todo.getId(), bossId, now.plusDays(1));
            log.info("todo escalated todoId={}, bossId={}", todo.getId(), bossId);
        }
    }

    private Long bossOf(Long orgId) {
        SysUser boss = userMapper.selectOne(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getOrgId, orgId)
                .eq(SysUser::getRole, "BOSS")
                .last("limit 1"));
        return boss == null ? null : boss.getId();
    }
}
