package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.entity.Lead;
import com.qiming.ai.mapper.LeadMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 线索跟进任务口径与状态机。
 * <p>
 * 三类概念必须分开，不能都叫「逾期」：
 * 1) 跟进任务逾期：今天 &gt; nextFollowDate，且任务未完成；
 * 2) 超过 N 天未联系：属于线索活跃度指标，看 lastFollowAt；
 * 3) 公海待认领：没有负责人，不算任何顾问的个人逾期。
 * <p>
 * 关键业务动作（记跟进、约试听、改期、取消、到店、报名、流失、释放、认领）都会调用这里，
 * 保证旧任务被关闭或顺延，不会出现「已经到店了，12-11 的旧任务还挂着逾期」。
 */
@Service
@RequiredArgsConstructor
public class LeadFollowupService {

    public static final List<String> TERMINAL_STAGES = List.of("SIGNED", "LOST");
    /** 公海滞留：进入公海超过 3 天仍无人认领 */
    public static final int PUBLIC_STALE_DAYS = 3;

    private final LeadMapper leadMapper;
    private final LeadTestDataFilter leadTestDataFilter;

    public static boolean terminal(String stage) {
        return stage != null && TERMINAL_STAGES.contains(stage);
    }

    /** 未填下次跟进时按阶段给默认 SLA，避免留下空日期或永久沿用旧日期 */
    public LocalDate defaultFollowDate(String stage) {
        LocalDate today = LocalDate.now();
        if (terminal(stage)) {
            return null;
        }
        return switch (stage == null ? "" : stage) {
            case "NEW" -> today;                    // 新线索：当天首响
            case "BOOKED" -> today.plusDays(1);     // 已约试听：次日确认到场
            case "ARRIVED", "TRIAL" -> today.plusDays(1); // 已到店：次日做反馈与转化
            default -> today.plusDays(2);           // 已联系：2 天后回访
        };
    }

    /** 阶段变化时同步跟进任务：终态关闭；其余保证有一个不早于今天的截止日 */
    public void applyStage(Lead lead, String newStage, LocalDate explicitNext) {
        lead.setStage(newStage);
        if (terminal(newStage)) {
            lead.setNextFollowDate(null);
            return;
        }
        if (explicitNext != null) {
            lead.setNextFollowDate(explicitNext);
            return;
        }
        LocalDate current = lead.getNextFollowDate();
        if (current == null || current.isBefore(LocalDate.now())) {
            lead.setNextFollowDate(defaultFollowDate(newStage));
        }
    }

    /** 通话小结：按新时间重建任务，没填则按当前阶段 SLA */
    public void afterCall(Lead lead, LocalDate nextFollow) {
        if (terminal(lead.getStage())) {
            lead.setNextFollowDate(null);
            return;
        }
        lead.setNextFollowDate(nextFollow != null ? nextFollow : defaultFollowDate(lead.getStage()));
    }

    /** 释放回公海：关闭个人跟进任务，公海只留滞留口径 */
    public void onRelease(Lead lead) {
        lead.setOwnerId(null);
        lead.setNextFollowDate(null);
    }

    /** 认领：当天生成首响任务 */
    public void onClaim(Lead lead) {
        lead.setClaimedAt(LocalDateTime.now());
        if (!terminal(lead.getStage())) {
            lead.setNextFollowDate(LocalDate.now());
        }
    }

    /** 约试听 / 改期：跟进任务对齐到试听日，不再沿用旧的回访日期 */
    public void onTrialBooked(Lead lead, LocalDate trialDate) {
        if (terminal(lead.getStage())) {
            return;
        }
        if ("NEW".equals(lead.getStage()) || "CONTACTED".equals(lead.getStage())) {
            lead.setStage("BOOKED");
        }
        LocalDate today = LocalDate.now();
        lead.setNextFollowDate(trialDate == null || trialDate.isBefore(today) ? today : trialDate);
    }

    /** 试听取消 / 爽约：关闭旧试听任务，当天生成重新邀约任务 */
    public void onTrialCanceled(Lead lead) {
        if (terminal(lead.getStage())) {
            return;
        }
        lead.setNextFollowDate(LocalDate.now());
    }

    /** 试听完成（家长已到店）：阶段推进到已到店，次日做反馈与转化 */
    public void onTrialDone(Lead lead) {
        if (terminal(lead.getStage())) {
            return;
        }
        lead.setStage("ARRIVED");
        lead.setNextFollowDate(LocalDate.now().plusDays(1));
    }

    /**
     * 统一统计：个人（mine*）、公海（public*）、校区（team*）三个范围。
     * 待首响与今日/逾期互斥，避免同一个线索被两个角标重复计算。
     */
    public Map<String, Object> stats(Long orgId, Long campus, Long me) {
        LocalDate today = LocalDate.now();
        long mineToday = leadMapper.selectCount(notFirstResponse(base(orgId, campus)
                .eq(Lead::getOwnerId, me).eq(Lead::getNextFollowDate, today)));
        long mineOverdue = leadMapper.selectCount(notFirstResponse(base(orgId, campus)
                .eq(Lead::getOwnerId, me).lt(Lead::getNextFollowDate, today)));
        long mineFirst = leadMapper.selectCount(firstResponse(base(orgId, campus)
                .eq(Lead::getOwnerId, me)));
        long publicClaimable = leadMapper.selectCount(base(orgId, campus).isNull(Lead::getOwnerId));
        long publicStale = leadMapper.selectCount(base(orgId, campus).isNull(Lead::getOwnerId)
                .lt(Lead::getCreatedAt, today.minusDays(PUBLIC_STALE_DAYS - 1L).atStartOfDay()));
        long teamToday = leadMapper.selectCount(notFirstResponse(base(orgId, campus)
                .eq(Lead::getNextFollowDate, today)));
        long teamOverdue = leadMapper.selectCount(notFirstResponse(base(orgId, campus)
                .lt(Lead::getNextFollowDate, today)));
        long teamFirst = leadMapper.selectCount(firstResponse(base(orgId, campus)));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("mineTodayDue", mineToday);
        result.put("mineOverdue", mineOverdue);
        result.put("mineFirstResponsePending", mineFirst);
        result.put("minePending", mineToday + mineOverdue + mineFirst);
        result.put("publicClaimable", publicClaimable);
        result.put("publicStale", publicStale);
        result.put("teamTodayDue", teamToday);
        result.put("teamOverdue", teamOverdue);
        result.put("teamFirstResponsePending", teamFirst);
        result.put("teamPending", teamToday + teamOverdue + teamFirst);
        result.put("publicStaleDays", PUBLIC_STALE_DAYS);
        return result;
    }

    private LambdaQueryWrapper<Lead> base(Long orgId, Long campus) {
        LambdaQueryWrapper<Lead> query = new LambdaQueryWrapper<Lead>()
                .eq(Lead::getOrgId, orgId)
                .eq(Lead::getDeleted, 0)
                .eq(campus != null, Lead::getCampusId, campus)
                .notIn(Lead::getStage, TERMINAL_STAGES);
        leadTestDataFilter.exclude(query);
        return query;
    }

    private LambdaQueryWrapper<Lead> firstResponse(LambdaQueryWrapper<Lead> query) {
        return query.eq(Lead::getStage, "NEW").isNull(Lead::getLastFollowAt);
    }

    /** 今日到期 / 逾期只算已有跟进动作的任务，全新线索归入「待首响」 */
    private LambdaQueryWrapper<Lead> notFirstResponse(LambdaQueryWrapper<Lead> query) {
        return query.and(w -> w.ne(Lead::getStage, "NEW").or().isNotNull(Lead::getLastFollowAt));
    }
}
