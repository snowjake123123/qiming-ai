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
    /** 来源标记：AI 回复配置里的试聊预览生成，短期有效且不进真实发送台账 */
    public static final String SOURCE_AI_PREVIEW = "AI_PREVIEW";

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
        int days = expireDays == null ? 7 : Math.max(1, Math.min(30, expireDays));
        int limit = maxUses == null ? 3 : Math.max(1, Math.min(5, maxUses));
        return persistInvite(orgId, campusId, ownerId, courseId, teacherId, "免费试听课预约",
                SOURCE_AI_KF, LocalDateTime.now().plusDays(days).with(LocalTime.MAX), limit,
                externalUserId);
    }

    /**
     * 试聊预览链接：2 小时有效、仅 1 次，来源单独标记，不绑定真实企微客户；
     * 家长若真打开并预约，按 AI_PREVIEW 来源落库，便于与真实发送数据区分。
     */
    @Transactional
    public TrialInvite createPreviewInvite(Long orgId, Long campusId, Long ownerId,
                                           Long courseId, Long teacherId) {
        return persistInvite(orgId, campusId, ownerId, courseId, teacherId,
                "免费试听课预约（试聊预览）", SOURCE_AI_PREVIEW,
                LocalDateTime.now().plusHours(2), 1, null);
    }

    private TrialInvite persistInvite(Long orgId, Long campusId, Long ownerId, Long courseId,
                                      Long teacherId, String title, String source,
                                      LocalDateTime expireAt, int usedLimit, String externalUserId) {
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

        TrialInvite invite = new TrialInvite();
        invite.setOrgId(orgId);
        invite.setCampusId(effectiveCampus);
        invite.setToken(UUID.randomUUID().toString().replace("-", ""));
        invite.setTitle(title);
        invite.setCourseId(effectiveCourse);
        invite.setTeacherId(teacherId);
        invite.setSource(source);
        invite.setUsedLimit(usedLimit);
        invite.setUsedCount(0);
        invite.setWecomExternalUserId(externalUserId);
        invite.setOwnerId(ownerId);
        invite.setExpireAt(expireAt);
        invite.setEnabled(1);
        invite.setCreatedBy(ownerId);
        invite.setCreatedAt(LocalDateTime.now());
        inviteMapper.insert(invite);
        log.info("trial invite created org={} campus={} owner={} source={} expireAt={} maxUses={} token={}",
                orgId, effectiveCampus, ownerId, source, expireAt, usedLimit,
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
