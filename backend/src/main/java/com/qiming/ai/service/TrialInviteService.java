package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.entity.Course;
import com.qiming.ai.entity.TrialInvite;
import com.qiming.ai.mapper.CourseMapper;
import com.qiming.ai.mapper.TrialInviteMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.Objects;
import java.util.UUID;

/**
 * 试听邀约链接的创建：人工邀约与 AI 自动链接共用一张表，
 * 这里只负责 AI 场景（服务端绑定机构/校区/课程/顾问，有效期与使用次数受配置控制）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TrialInviteService {

    /** 来源标记：由企微 AI 自动生成并发送 */
    public static final String SOURCE_AI_KF = "AI_KF";

    private final TrialInviteMapper inviteMapper;
    private final CourseMapper courseMapper;
    private final CampusService campusService;

    /**
     * 创建 AI 试听链接：URL 不携带任何身份信息，校区/课程/顾问全部绑在记录上。
     * 默认 7 天有效、最多使用 3 次，均做范围夹紧，避免脏配置写出永久链接。
     */
    @Transactional
    public TrialInvite createAiInvite(Long orgId, Long campusId, Long ownerId, Long courseId,
                                      Long teacherId, Integer expireDays, Integer maxUses,
                                      String externalUserId) {
        Long effectiveCampus = campusId;
        if (effectiveCampus == null || effectiveCampus <= 0) {
            Long fallback = campusService.defaultCampusId(orgId);
            effectiveCampus = fallback == null || fallback <= 0 ? null : fallback;
        }
        Long effectiveCourse = null;
        if (courseId != null) {
            Course course = courseMapper.selectById(courseId);
            if (course != null && Objects.equals(course.getOrgId(), orgId)
                    && "ACTIVE".equalsIgnoreCase(course.getStatus())) {
                effectiveCourse = course.getId();
            }
        }
        int days = expireDays == null ? 7 : Math.max(1, Math.min(30, expireDays));
        int limit = maxUses == null ? 3 : Math.max(1, Math.min(5, maxUses));

        TrialInvite invite = new TrialInvite();
        invite.setOrgId(orgId);
        invite.setCampusId(effectiveCampus);
        invite.setToken(UUID.randomUUID().toString().replace("-", ""));
        invite.setTitle("免费试听课预约");
        invite.setCourseId(effectiveCourse);
        invite.setTeacherId(teacherId);
        invite.setSource(SOURCE_AI_KF);
        invite.setUsedLimit(limit);
        invite.setUsedCount(0);
        invite.setWecomExternalUserId(externalUserId);
        invite.setOwnerId(ownerId);
        invite.setExpireAt(LocalDateTime.now().plusDays(days).with(LocalTime.MAX));
        invite.setEnabled(1);
        invite.setCreatedBy(ownerId);
        invite.setCreatedAt(LocalDateTime.now());
        inviteMapper.insert(invite);
        log.info("ai trial invite created org={} campus={} owner={} expireDays={} maxUses={} token={}",
                orgId, effectiveCampus, ownerId, days, limit,
                invite.getToken() == null ? "" : invite.getToken().substring(0, 6));
        return invite;
    }

    /** 按 token 查机构，公开接口专用：只按 token 定位，不接受 org 参数，防止枚举 */
    public TrialInvite findByToken(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        return inviteMapper.selectOne(new LambdaQueryWrapper<TrialInvite>()
                .eq(TrialInvite::getToken, token.trim()).last("limit 1"));
    }
}
