package com.qiming.ai.job;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.common.LoginUser;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.Lesson;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.SysUserMapper;
import com.qiming.ai.service.AssessmentService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 结课测评兜底：已结束但还没生成测评的课次，每 10 分钟扫一遍补生成。
 * 结课写入口（LessonController#finish）已经做即时生成，这里只兜住「AI 出题失败 / 服务重启 / 历史课次没走过结课」的情况；
 * 生成复用 {@link AssessmentService#generateForLesson}，按「课次是否已有测评任务」判重，重复执行不会重复出题。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AssessmentBackfillJob {

    /** 只补最近多少小时内结束的课次，覆盖服务短时停机 */
    private static final int LOOKBACK_HOURS = 24;
    /** 单次最多补多少节课：AI 出题较慢，控制单轮耗时，避免压住下一轮扫描 */
    private static final int MAX_PER_RUN = 20;

    private final AssessmentService assessmentService;
    private final SysUserMapper userMapper;
    /** 上一轮还没跑完时跳过本次触发，避免 AI 出题慢导致同一条课次被两轮同时处理 */
    private final AtomicBoolean running = new AtomicBoolean(false);

    @Scheduled(cron = "0 */10 * * * ?")
    public void scheduled() {
        // 定时任务共用单线程调度器，AI 出题较慢：这里只派发，不阻塞待办提醒等其他定时任务
        if (!running.compareAndSet(false, true)) {
            log.info("课后测评兜底：上一轮仍在执行，本轮跳过");
            return;
        }
        Thread worker = new Thread(() -> {
            try {
                run();
            } catch (Exception e) {
                log.warn("assessment backfill job failed: {}", e.getMessage());
            } finally {
                running.set(false);
            }
        }, "assessment-backfill");
        worker.setDaemon(true);
        worker.start();
    }

    public Map<String, Object> run() {
        List<Lesson> lessons = assessmentService.finishedLessonsMissingAssessment(LOOKBACK_HOURS, MAX_PER_RUN);
        int generatedLessons = 0;
        int generatedTasks = 0;
        int failed = 0;
        Map<Long, Long> operatorCache = new LinkedHashMap<>();
        for (Lesson lesson : lessons) {
            Long operatorId = operatorCache.computeIfAbsent(lesson.getOrgId(), this::operatorOf);
            if (operatorId == null) {
                // 机构下没有可用账号：跳过，避免无登录态线程里取用户上下文报错
                log.warn("课后测评兜底跳过：机构 {} 没有可用账号，课次 {}", lesson.getOrgId(), lesson.getId());
                continue;
            }
            try {
                // AI 出题与调用日志依赖登录态，这里按「机构 + 系统任务」临时兜一个上下文
                UserContext.set(new LoginUser(operatorId, lesson.getOrgId(), "系统任务", "BOSS"));
                AssessmentService.GenerationResult result = assessmentService.generateForLesson(lesson);
                if (result.created() > 0) {
                    generatedLessons++;
                    generatedTasks += result.created();
                } else if (result.warning() != null) {
                    failed++;
                }
            } catch (Exception e) {
                failed++;
                log.warn("课后测评兜底生成失败：课次 {} {}", lesson.getId(), e.getMessage());
            } finally {
                UserContext.clear();
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("candidates", lessons.size());
        result.put("generatedLessons", generatedLessons);
        result.put("generatedTasks", generatedTasks);
        result.put("failed", failed);
        if (generatedLessons > 0 || failed > 0) {
            log.info("课后测评兜底：候选 {} 课次，生成 {} 课次 / {} 条任务，失败 {}",
                    lessons.size(), generatedLessons, generatedTasks, failed);
        }
        return result;
    }

    /**
     * 定时任务的操作人：优先校长，其次任一在职账号；都没有时返回 null 由调用方跳过
     */
    private Long operatorOf(Long orgId) {
        if (orgId == null) {
            return null;
        }
        SysUser boss = userMapper.selectOne(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getOrgId, orgId)
                .eq(SysUser::getRole, "BOSS")
                .orderByAsc(SysUser::getId)
                .last("limit 1"));
        if (boss != null) {
            return boss.getId();
        }
        SysUser any = userMapper.selectOne(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getOrgId, orgId)
                .eq(SysUser::getStatus, "ACTIVE")
                .orderByAsc(SysUser::getId)
                .last("limit 1"));
        return any == null ? null : any.getId();
    }
}
