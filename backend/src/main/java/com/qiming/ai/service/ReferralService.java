package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.Lead;
import com.qiming.ai.entity.Referral;
import com.qiming.ai.entity.Student;
import com.qiming.ai.mapper.LeadMapper;
import com.qiming.ai.mapper.ReferralMapper;
import com.qiming.ai.mapper.StudentMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 老带新转介绍闭环：发起推荐 → 自动建线索 → 签约回写 → 校长发放奖励（课时 / 礼金 / 礼品）
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReferralService {

    private static final Map<String, String> STATUS_LABELS = Map.of(
            "PENDING", "待跟进",
            "ARRIVED", "已到访",
            "SIGNED", "已签约待奖励",
            "REWARDED", "已发奖励",
            "INVALID", "已失效");

    private final ReferralMapper referralMapper;
    private final StudentMapper studentMapper;
    private final LeadMapper leadMapper;
    private final EnrollmentService enrollmentService;
    private final SettingService settingService;
    private final ScopeService scopeService;
    private final CampusService campusService;
    private final NotificationService notificationService;
    private final com.qiming.ai.wecom.WecomReadService readService;

    public record Draft(Long referrerStudentId, String referrerName, String referrerPhone,
                        String friendName, String friendPhone, String remark, String rewardType) {
    }

    public record RewardRequest(String rewardType, Integer rewardHours, BigDecimal rewardAmount, String rewardRemark) {
    }

    /**
     * 学员推荐码：单个学员唯一，签约 / 建档后立即生成，家长可直接分享
     */
    public void ensureReferralCode(Student student) {
        if (student == null || student.getId() == null) {
            return;
        }
        if (student.getReferralCode() != null && !student.getReferralCode().isBlank()) {
            return;
        }
        String code = "R" + student.getId();
        student.setReferralCode(code);
        studentMapper.updateById(student);
    }

    /**
     * 发起转介绍：写入推荐记录，同时自动建一条线索进入公海/私海跟进
     */
    @Transactional
    public Referral create(Draft draft) {
        if (draft.friendName() == null || draft.friendName().isBlank()) {
            throw new BizException("请填写被推荐学员姓名");
        }
        if (draft.friendPhone() == null || draft.friendPhone().isBlank()) {
            throw new BizException("请填写被推荐家长手机号");
        }
        Long orgId = UserContext.orgId();
        Student referrer = null;
        if (draft.referrerStudentId() != null) {
            referrer = studentMapper.selectById(draft.referrerStudentId());
            if (referrer == null || !Objects.equals(referrer.getOrgId(), orgId)) {
                throw new BizException("推荐学员不存在");
            }
            ensureReferralCode(referrer);
        }
        String referrerName = firstNotBlank(
                referrer == null ? null : referrer.getParentName(),
                draft.referrerName(),
                referrer == null ? null : referrer.getName());
        String referrerPhone = firstNotBlank(
                referrer == null ? null : referrer.getParentPhone(), draft.referrerPhone());
        Long campusId = referrer != null && referrer.getCampusId() != null
                ? referrer.getCampusId() : campusService.currentCampusId();

        Lead lead = new Lead();
        lead.setOrgId(orgId);
        lead.setCampusId(campusId);
        lead.setChildName(draft.friendName().trim());
        lead.setParentName(referrerName);
        lead.setPhone(draft.friendPhone().trim());
        lead.setSource("REFERRAL");
        lead.setStage("NEW");
        lead.setIntentLevel("B");
        lead.setIntentScore(65);
        lead.setOwnerId(UserContext.userId());
        lead.setChannelCode(referrer == null ? null : referrer.getReferralCode());
        lead.setRemark("转介绍：" + (referrerName == null ? "" : referrerName + " ")
                + (referrerPhone == null ? "" : referrerPhone));
        lead.setDeleted(0);
        lead.setCreatedAt(LocalDateTime.now());
        lead.setUpdatedAt(LocalDateTime.now());
        leadMapper.insert(lead);
        // 转介绍线索首次挂负责人：客户已有企微会话时补交接基线
        readService.onOwnerChanged(orgId, lead.getExternalUserId(), lead.getOwnerId(), "REFERRAL",
                LocalDateTime.now());

        Referral referral = new Referral();
        referral.setOrgId(orgId);
        referral.setCampusId(campusId);
        referral.setReferrerType(referrer == null ? "OTHER" : "STUDENT");
        referral.setReferrerStudentId(referrer == null ? null : referrer.getId());
        referral.setReferrerName(referrerName);
        referral.setReferrerPhone(referrerPhone);
        referral.setFriendName(draft.friendName().trim());
        referral.setFriendPhone(draft.friendPhone().trim());
        referral.setLeadId(lead.getId());
        referral.setStatus("PENDING");
        String rewardType = draft.rewardType() == null || draft.rewardType().isBlank()
                ? "HOURS" : draft.rewardType().trim().toUpperCase();
        referral.setRewardType(rewardType);
        referral.setRewardHours(settingService.referralRewardHours(orgId));
        referral.setRewardAmount(settingService.referralRewardAmount(orgId));
        referral.setRemark(draft.remark());
        referral.setCreatedBy(UserContext.userId());
        referral.setCreatedAt(LocalDateTime.now());
        referralMapper.insert(referral);
        return referral;
    }

    /**
     * 线索签约时回写：推荐记录关联被推荐学员，状态进入「已签约待奖励」
     */
    public void markSigned(Lead lead, Long studentId) {
        if (lead == null || lead.getId() == null) {
            return;
        }
        List<Referral> referrals = referralMapper.selectList(new LambdaQueryWrapper<Referral>()
                .eq(Referral::getOrgId, lead.getOrgId())
                .eq(Referral::getLeadId, lead.getId()));
        for (Referral referral : referrals) {
            referral.setStudentId(studentId);
            if (!"REWARDED".equals(referral.getStatus())) {
                referral.setStatus("SIGNED");
            }
            referralMapper.updateById(referral);
        }
    }

    /**
     * 发放奖励：课时直接打到推荐学员账户，现金 / 礼品记入转介绍台账
     */
    @Transactional
    public Map<String, Object> reward(Long id, RewardRequest request) {
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin()) {
            throw new BizException(403, "仅校长或平台管理员可发放转介绍奖励");
        }
        Referral referral = require(id);
        if ("REWARDED".equals(referral.getStatus())) {
            throw new BizException("该转介绍已经发过奖励");
        }
        if ("INVALID".equals(referral.getStatus())) {
            throw new BizException("已失效的转介绍不能发放奖励");
        }
        if (referral.getStudentId() == null) {
            throw new BizException("被推荐学员还没签约，签约后才能发放奖励");
        }
        Long orgId = UserContext.orgId();
        String type = request == null || request.rewardType() == null || request.rewardType().isBlank()
                ? (referral.getRewardType() == null ? "HOURS" : referral.getRewardType())
                : request.rewardType().trim().toUpperCase();
        if ("HOURS".equals(type)) {
            int hours = request == null || request.rewardHours() == null
                    ? nz(referral.getRewardHours()) : request.rewardHours();
            if (hours <= 0) {
                throw new BizException("请填写奖励课时数");
            }
            if (referral.getReferrerStudentId() == null) {
                throw new BizException("推荐人不是在校学员，无法发放课时，请改为礼金或礼品");
            }
            Student referrer = studentMapper.selectById(referral.getReferrerStudentId());
            if (referrer == null) {
                throw new BizException("推荐学员不存在");
            }
            enrollmentService.applyHours(referrer, hours, "REFERRAL",
                    "转介绍奖励：" + referral.getFriendName() + " 报名", null);
            referral.setRewardHours(hours);
            referral.setRewardAmount(BigDecimal.ZERO);
        } else if ("CASH".equals(type)) {
            BigDecimal amount = request == null || request.rewardAmount() == null
                    ? nzMoney(referral.getRewardAmount()) : request.rewardAmount();
            if (amount.compareTo(BigDecimal.ZERO) <= 0) {
                throw new BizException("请填写礼金金额");
            }
            referral.setRewardAmount(amount);
            referral.setRewardHours(0);
        } else if ("GIFT".equals(type)) {
            referral.setRewardHours(0);
            referral.setRewardAmount(BigDecimal.ZERO);
        } else {
            throw new BizException("奖励类型不合法");
        }
        String remark = request == null || request.rewardRemark() == null || request.rewardRemark().isBlank()
                ? "转介绍奖励 · " + referral.getFriendName() : request.rewardRemark().trim();
        referral.setRewardType(type);
        referral.setRewardRemark(remark);
        referral.setStatus("REWARDED");
        referral.setRewardedAt(LocalDateTime.now());
        referralMapper.updateById(referral);
        notifyReward(referral);
        return view(referral);
    }

    /**
     * 奖励到账通知：给推荐人家长推一条站内消息（微信/短信按触达配置兜底），并记录通知时间
     */
    private void notifyReward(Referral referral) {
        if (referral.getReferrerStudentId() == null) {
            return;
        }
        try {
            String type = referral.getRewardType() == null ? "HOURS" : referral.getRewardType();
            String detail;
            if ("CASH".equals(type)) {
                detail = "现金红包 " + nzMoney(referral.getRewardAmount()) + " 元";
            } else if ("GIFT".equals(type)) {
                detail = "礼品一份";
            } else {
                detail = nz(referral.getRewardHours()) + " 课时";
            }
            notificationService.notifyStudent(referral.getOrgId(), referral.getReferrerStudentId(), "REFERRAL",
                    "转介绍奖励已到账",
                    "你推荐的好友 " + (referral.getFriendName() == null ? "朋友" : referral.getFriendName())
                            + " 已报名，奖励已到账：" + detail + "，感谢你的推荐！",
                    "REFERRAL", referral.getId());
            referral.setRewardNoticeAt(LocalDateTime.now());
            referralMapper.updateById(referral);
        } catch (Exception e) {
            // 通知失败不影响奖励发放结果
            log.warn("referral reward notice failed id={}, reason={}", referral.getId(), e.getMessage());
        }
    }

    /**
     * 手工改状态：到访 / 失效（发奖励走 reward 接口）
     */
    public Map<String, Object> updateStatus(Long id, String status) {
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin() && !scopeService.isSales()) {
            throw new BizException(403, "无权修改转介绍状态");
        }
        if (status == null || status.isBlank()) {
            throw new BizException("请选择要变更的状态");
        }
        String target = status.trim().toUpperCase();
        if (!List.of("PENDING", "ARRIVED", "INVALID").contains(target)) {
            throw new BizException("只能手工标记为待跟进、已到访或已失效");
        }
        Referral referral = require(id);
        if ("REWARDED".equals(referral.getStatus())) {
            throw new BizException("已发奖励的转介绍不能再改状态");
        }
        referral.setStatus(target);
        referralMapper.updateById(referral);
        return view(referral);
    }

    public Map<String, Object> list(String status, String keyword) {
        Long orgId = UserContext.orgId();
        LambdaQueryWrapper<Referral> query = new LambdaQueryWrapper<Referral>()
                .eq(Referral::getOrgId, orgId);
        Long campus = scopeService.campusFilter();
        if (campus != null) {
            query.eq(Referral::getCampusId, campus);
        }
        if (status != null && !status.isBlank() && !"ALL".equalsIgnoreCase(status)) {
            query.eq(Referral::getStatus, status.trim().toUpperCase());
        }
        if (keyword != null && !keyword.isBlank()) {
            query.and(w -> w.like(Referral::getFriendName, keyword)
                    .or().like(Referral::getFriendPhone, keyword)
                    .or().like(Referral::getReferrerName, keyword));
        }
        query.orderByDesc(Referral::getCreatedAt).orderByDesc(Referral::getId);
        List<Referral> referrals = referralMapper.selectList(query);

        Map<Long, Student> students = new LinkedHashMap<>();
        List<Long> ids = referrals.stream()
                .flatMap(r -> java.util.stream.Stream.of(r.getReferrerStudentId(), r.getStudentId()))
                .filter(Objects::nonNull).distinct().toList();
        if (!ids.isEmpty()) {
            studentMapper.selectBatchIds(ids).forEach(s -> students.put(s.getId(), s));
        }
        List<Map<String, Object>> items = referrals.stream()
                .map(r -> view(r, students)).toList();

        long pending = referrals.stream().filter(r -> "PENDING".equals(r.getStatus())).count();
        long arrived = referrals.stream().filter(r -> "ARRIVED".equals(r.getStatus())).count();
        long signed = referrals.stream().filter(r -> "SIGNED".equals(r.getStatus())).count();
        long rewarded = referrals.stream().filter(r -> "REWARDED".equals(r.getStatus())).count();
        int rewardedHours = referrals.stream().filter(r -> "REWARDED".equals(r.getStatus()))
                .mapToInt(r -> nz(r.getRewardHours())).sum();
        BigDecimal rewardedAmount = referrals.stream().filter(r -> "REWARDED".equals(r.getStatus()))
                .map(r -> nzMoney(r.getRewardAmount())).reduce(BigDecimal.ZERO, BigDecimal::add);

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("total", referrals.size());
        summary.put("pending", pending);
        summary.put("arrived", arrived);
        summary.put("signed", signed);
        summary.put("rewarded", rewarded);
        summary.put("rewardedHours", rewardedHours);
        summary.put("rewardedAmount", rewardedAmount);
        summary.put("defaultRewardHours", settingService.referralRewardHours(orgId));
        summary.put("defaultRewardAmount", settingService.referralRewardAmount(orgId));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("summary", summary);
        result.put("items", items);
        return result;
    }

    private Map<String, Object> view(Referral referral) {
        Map<Long, Student> students = new LinkedHashMap<>();
        List<Long> ids = java.util.stream.Stream.of(referral.getReferrerStudentId(), referral.getStudentId())
                .filter(Objects::nonNull).distinct().toList();
        if (!ids.isEmpty()) {
            studentMapper.selectBatchIds(ids).forEach(s -> students.put(s.getId(), s));
        }
        return view(referral, students);
    }

    private Map<String, Object> view(Referral referral, Map<Long, Student> students) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", referral.getId());
        view.put("campusId", referral.getCampusId());
        view.put("referrerType", referral.getReferrerType());
        view.put("referrerStudentId", referral.getReferrerStudentId());
        Student referrer = students.get(referral.getReferrerStudentId());
        view.put("referrerName", referral.getReferrerName() == null
                ? (referrer == null ? "" : referrer.getName()) : referral.getReferrerName());
        view.put("referrerPhone", referral.getReferrerPhone());
        view.put("referrerCode", referrer == null ? null : referrer.getReferralCode());
        view.put("friendName", referral.getFriendName());
        view.put("friendPhone", referral.getFriendPhone());
        view.put("leadId", referral.getLeadId());
        view.put("studentId", referral.getStudentId());
        Student signed = students.get(referral.getStudentId());
        view.put("studentName", signed == null ? null : signed.getName());
        view.put("status", referral.getStatus());
        view.put("statusLabel", STATUS_LABELS.getOrDefault(referral.getStatus(), referral.getStatus()));
        view.put("rewardType", referral.getRewardType());
        view.put("rewardHours", nz(referral.getRewardHours()));
        view.put("rewardAmount", nzMoney(referral.getRewardAmount()));
        view.put("rewardRemark", referral.getRewardRemark());
        view.put("rewardedAt", referral.getRewardedAt());
        view.put("remark", referral.getRemark());
        view.put("createdAt", referral.getCreatedAt());
        view.put("canReward", "SIGNED".equals(referral.getStatus()));
        view.put("rewardStudentId", referral.getReferrerStudentId());
        return view;
    }

    private Referral require(Long id) {
        Referral referral = referralMapper.selectById(id);
        if (referral == null || !Objects.equals(referral.getOrgId(), UserContext.orgId())) {
            throw new BizException("转介绍记录不存在");
        }
        return referral;
    }

    private String firstNotBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return null;
    }

    private int nz(Integer value) {
        return value == null ? 0 : value;
    }

    private BigDecimal nzMoney(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }
}
