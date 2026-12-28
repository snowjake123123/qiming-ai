package com.qiming.ai.job;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.entity.OAuthBindInvite;
import com.qiming.ai.entity.OAuthLoginTicket;
import com.qiming.ai.entity.OAuthState;
import com.qiming.ai.mapper.OAuthBindInviteMapper;
import com.qiming.ai.mapper.OAuthLoginTicketMapper;
import com.qiming.ai.mapper.OAuthStateMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/**
 * 登录模块过期数据清理：OAuth state / 一次性票据 / 历史绑定邀请，避免表无限增长。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OAuthCleanupJob {

    private final OAuthStateMapper stateMapper;
    private final OAuthLoginTicketMapper ticketMapper;
    private final OAuthBindInviteMapper inviteMapper;

    @Scheduled(cron = "0 25 3 * * ?")
    public void cleanup() {
        try {
            LocalDateTime now = LocalDateTime.now();
            int states = stateMapper.delete(new LambdaQueryWrapper<OAuthState>()
                    .lt(OAuthState::getExpiresAt, now.minusDays(1)));
            int tickets = ticketMapper.delete(new LambdaQueryWrapper<OAuthLoginTicket>()
                    .lt(OAuthLoginTicket::getExpiresAt, now.minusDays(1)));
            // 邀请保留 30 天便于排查；已使用/已撤销/已过期的历史邀请超过 30 天清理
            int invites = inviteMapper.delete(new LambdaQueryWrapper<OAuthBindInvite>()
                    .lt(OAuthBindInvite::getExpiresAt, now.minusDays(30)));
            if (states > 0 || tickets > 0 || invites > 0) {
                log.info("oauth cleanup done states={} tickets={} invites={}", states, tickets, invites);
            }
        } catch (Exception e) {
            log.warn("oauth cleanup failed: {}", e.getMessage());
        }
    }
}
