package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.qiming.ai.entity.Lead;
import com.qiming.ai.entity.Student;
import com.qiming.ai.entity.WecomConversation;
import com.qiming.ai.mapper.LeadMapper;
import com.qiming.ai.mapper.StudentMapper;
import com.qiming.ai.mapper.WecomConversationMapper;
import com.qiming.ai.wecom.WecomService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 家长端自助绑定企微：绑定关系复用 edu_student.wecom_external_user_id（与 PC 学员档案、
 * 提醒触达降级链同一份数据），这里只负责展示绑定状态、生成客服二维码链接并做「我已添加」后的匹配。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ParentBindService {

    /** 客服链接缓存：add_contact_way 会新建一条客服联系方式，按机构缓存避免家长每次进页面都生成 */
    private static final long LINK_TTL_MS = 30 * 60 * 1000L;
    private static final long LINK_FAIL_TTL_MS = 60 * 1000L;
    private static final int CANDIDATE_LIMIT = 300;

    private final StudentMapper studentMapper;
    private final WecomConversationMapper conversationMapper;
    private final LeadMapper leadMapper;
    private final WecomService wecomService;

    private final Map<Long, CachedLink> linkCache = new ConcurrentHashMap<>();

    private record CachedLink(String url, long expireAt) {
    }

    /**
     * 家长微信绑定状态：已绑定返回绑定时间与微信昵称；未绑定返回客服二维码链接或不可用原因
     */
    public Map<String, Object> status(Long orgId, Student student) {
        boolean bound = bound(student);
        boolean channelReady = wecomService.chatReady(orgId);
        String link = bound ? null : kfLink(orgId);

        Map<String, Object> view = new LinkedHashMap<>();
        view.put("bound", bound);
        view.put("boundAt", bound ? boundAt(orgId, student) : null);
        view.put("nickname", bound ? nickname(orgId, student.getWecomExternalUserId()) : "");
        view.put("channelReady", channelReady);
        view.put("kfLink", link == null ? "" : link);
        view.put("qrAvailable", !bound && link != null);
        view.put("message", message(bound, channelReady, link));
        return view;
    }

    /**
     * 家长确认已添加客服后刷新：按已有会话匹配家长微信，命中就写绑定并返回最新状态
     */
    public Map<String, Object> refresh(Long orgId, Student student) {
        Map<String, Object> view;
        if (bound(student)) {
            view = status(orgId, student);
            view.put("matched", true);
            return view;
        }
        String externalUserId = matchConversation(orgId, student);
        if (externalUserId == null) {
            view = status(orgId, student);
            view.put("matched", false);
            return view;
        }
        LocalDateTime now = LocalDateTime.now();
        studentMapper.update(null, new LambdaUpdateWrapper<Student>()
                .eq(Student::getId, student.getId())
                .set(Student::getWecomExternalUserId, externalUserId)
                .set(Student::getWecomBoundAt, now));
        student.setWecomExternalUserId(externalUserId);
        student.setWecomBoundAt(now);
        view = status(orgId, student);
        view.put("matched", true);
        return view;
    }

    /**
     * 匹配家长微信：优先档案/线索里已有关联，其次按微信昵称包含孩子姓名、家长姓名或手机号精确匹配，
     * 只有唯一命中才自动绑定，多个命中交给校区人工关联，避免提醒发错家长
     */
    private String matchConversation(Long orgId, Student student) {
        Set<String> occupied = occupiedExternalUserIds(orgId);
        String mapped = leadBinding(orgId, student.getId());
        if (mapped != null && !occupied.contains(mapped) && conversationExists(orgId, mapped)) {
            return mapped;
        }
        List<String> tokens = matchTokens(student);
        if (tokens.isEmpty()) {
            return null;
        }
        List<WecomConversation> conversations = conversationMapper.selectList(
                new LambdaQueryWrapper<WecomConversation>()
                        .eq(WecomConversation::getOrgId, orgId)
                        .isNotNull(WecomConversation::getExternalUserId)
                        .ne(WecomConversation::getExternalUserId, "")
                        .orderByDesc(WecomConversation::getLastMessageTime)
                        .last("limit " + CANDIDATE_LIMIT));
        Set<String> hits = new LinkedHashSet<>();
        for (WecomConversation conversation : conversations) {
            String externalUserId = conversation.getExternalUserId();
            if (externalUserId == null || externalUserId.isBlank() || occupied.contains(externalUserId)) {
                continue;
            }
            if (nicknameMatches(conversation.getNickname(), tokens)) {
                hits.add(externalUserId);
            }
        }
        return hits.size() == 1 ? hits.iterator().next() : null;
    }

    private List<String> matchTokens(Student student) {
        List<String> tokens = new ArrayList<>();
        if (student.getName() != null && student.getName().trim().length() >= 2) {
            tokens.add(student.getName().trim());
        }
        if (student.getParentName() != null && student.getParentName().trim().length() >= 2) {
            tokens.add(student.getParentName().trim());
        }
        if (student.getParentPhone() != null && student.getParentPhone().trim().length() >= 11) {
            tokens.add(student.getParentPhone().trim());
        }
        return tokens;
    }

    private boolean nicknameMatches(String nickname, List<String> tokens) {
        if (nickname == null || nickname.isBlank()) {
            return false;
        }
        String text = nickname.replaceAll("\\s", "");
        for (String token : tokens) {
            if (text.contains(token.replaceAll("\\s", ""))) {
                return true;
            }
        }
        return false;
    }

    /**
     * 已被其他学员占用的微信客户：同一个家长微信只允许绑定一个孩子，避免提醒串号
     */
    private Set<String> occupiedExternalUserIds(Long orgId) {
        Set<String> occupied = new LinkedHashSet<>();
        for (Student student : studentMapper.selectList(new LambdaQueryWrapper<Student>()
                .eq(Student::getOrgId, orgId)
                .isNotNull(Student::getWecomExternalUserId)
                .ne(Student::getWecomExternalUserId, ""))) {
            occupied.add(student.getWecomExternalUserId());
        }
        return occupied;
    }

    private String leadBinding(Long orgId, Long studentId) {
        Lead lead = leadMapper.selectOne(new LambdaQueryWrapper<Lead>()
                .eq(Lead::getOrgId, orgId)
                .eq(Lead::getStudentId, studentId)
                .isNotNull(Lead::getExternalUserId)
                .ne(Lead::getExternalUserId, "")
                .orderByDesc(Lead::getId)
                .last("limit 1"));
        return lead == null ? null : lead.getExternalUserId();
    }

    private boolean conversationExists(Long orgId, String externalUserId) {
        Long count = conversationMapper.selectCount(new LambdaQueryWrapper<WecomConversation>()
                .eq(WecomConversation::getOrgId, orgId)
                .eq(WecomConversation::getExternalUserId, externalUserId));
        return count != null && count > 0;
    }

    private boolean bound(Student student) {
        return student.getWecomExternalUserId() != null && !student.getWecomExternalUserId().isBlank();
    }

    /**
     * 绑定时间：家长自助绑定有明确时间；老师早期在档案里关联的没有，用首次会话时间兜底
     */
    private LocalDateTime boundAt(Long orgId, Student student) {
        if (student.getWecomBoundAt() != null) {
            return student.getWecomBoundAt();
        }
        WecomConversation conversation = conversationMapper.selectOne(new LambdaQueryWrapper<WecomConversation>()
                .eq(WecomConversation::getOrgId, orgId)
                .eq(WecomConversation::getExternalUserId, student.getWecomExternalUserId())
                .orderByAsc(WecomConversation::getId)
                .last("limit 1"));
        return conversation == null ? null : conversation.getCreatedAt();
    }

    private String nickname(Long orgId, String externalUserId) {
        WecomConversation conversation = conversationMapper.selectOne(new LambdaQueryWrapper<WecomConversation>()
                .eq(WecomConversation::getOrgId, orgId)
                .eq(WecomConversation::getExternalUserId, externalUserId)
                .orderByDesc(WecomConversation::getLastMessageTime)
                .last("limit 1"));
        return conversation == null || conversation.getNickname() == null ? "" : conversation.getNickname();
    }

    /**
     * 客服链接：企微客服通道未配置或接口不可用时返回 null，由前端提示联系机构
     */
    private String kfLink(Long orgId) {
        if (orgId == null || !wecomService.chatReady(orgId)) {
            return null;
        }
        long now = System.currentTimeMillis();
        CachedLink cached = linkCache.get(orgId);
        if (cached != null && cached.expireAt() > now) {
            return cached.url();
        }
        try {
            String url = wecomService.contactWay(orgId, null, "qiming");
            if (url == null || url.isBlank()) {
                linkCache.put(orgId, new CachedLink(null, now + LINK_FAIL_TTL_MS));
                return null;
            }
            linkCache.put(orgId, new CachedLink(url, now + LINK_TTL_MS));
            return url;
        } catch (Exception e) {
            log.warn("parent bind kf link failed org={}: {}", orgId, e.getMessage());
            linkCache.put(orgId, new CachedLink(null, now + LINK_FAIL_TTL_MS));
            return null;
        }
    }

    private String message(boolean bound, boolean channelReady, String link) {
        if (bound) {
            return "已绑定微信，上课提醒、课后反馈会优先通过企微消息发送给你。";
        }
        if (!channelReady) {
            return "校区还未开通企业微信消息通道，暂时无法自助绑定，请联系机构老师。";
        }
        if (link == null) {
            return "客服二维码暂时不可用，请联系机构老师帮你绑定微信。";
        }
        return "用微信扫描下方二维码添加校区客服，添加后点「我已添加，刷新状态」即可完成绑定。";
    }
}
