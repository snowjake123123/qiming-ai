package com.qiming.ai.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.LoginUser;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.Campus;
import com.qiming.ai.entity.Course;
import com.qiming.ai.entity.Lead;
import com.qiming.ai.entity.Org;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.entity.Trial;
import com.qiming.ai.entity.TrialInvite;
import com.qiming.ai.entity.WecomAiLink;
import com.qiming.ai.entity.WecomConversation;
import com.qiming.ai.mapper.CampusMapper;
import com.qiming.ai.mapper.CourseMapper;
import com.qiming.ai.mapper.LeadMapper;
import com.qiming.ai.mapper.OrgMapper;
import com.qiming.ai.mapper.SysUserMapper;
import com.qiming.ai.mapper.TrialInviteMapper;
import com.qiming.ai.mapper.TrialMapper;
import com.qiming.ai.mapper.WecomAiLinkMapper;
import com.qiming.ai.mapper.WecomConversationMapper;
import com.qiming.ai.service.CampusService;
import com.qiming.ai.service.LessonConflictService;
import com.qiming.ai.service.TodoService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 试听邀约链接：内部生成对外分享的预约链接，家长免登录自助预约，提交后直接落在试听列表
 */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class TrialInviteController {

    private final TrialInviteMapper inviteMapper;
    private final TrialMapper trialMapper;
    private final CourseMapper courseMapper;
    private final LeadMapper leadMapper;
    private final SysUserMapper userMapper;
    private final OrgMapper orgMapper;
    private final CampusMapper campusMapper;
    private final com.qiming.ai.mapper.MktChannelMapper channelMapper;
    private final ScopeService scopeService;
    private final CampusService campusService;
    private final LessonConflictService lessonConflictService;
    private final com.qiming.ai.wecom.WecomReadService readService;
    private final WecomAiLinkMapper aiLinkMapper;
    private final WecomConversationMapper conversationMapper;
    private final TodoService todoService;

    /** AI 自动生成链接的来源标记 */
    private static final String AI_SOURCE = "AI_KF";
    /** AI 回复配置里试聊预览生成的短期链接 */
    private static final String AI_PREVIEW_SOURCE = "AI_PREVIEW";

    @GetMapping("/trial-invites")
    public Result<List<Map<String, Object>>> list() {
        if (scopeService.isParent()) {
            throw new BizException(403, "家长账号不可访问试听邀约");
        }
        List<TrialInvite> invites = inviteMapper.selectList(new LambdaQueryWrapper<TrialInvite>()
                .eq(TrialInvite::getOrgId, UserContext.orgId())
                .orderByDesc(TrialInvite::getId).last("limit 100"));
        Long campus = scopeService.campusFilter();
        Long me = UserContext.userId();
        if (campus != null) {
            invites = invites.stream()
                    .filter(i -> Objects.equals(campus, i.getCampusId()) || Objects.equals(me, i.getCreatedBy()))
                    .toList();
        }
        Map<Long, Course> courses = courseMapper.selectList(new LambdaQueryWrapper<Course>()
                        .eq(Course::getOrgId, UserContext.orgId())).stream()
                .collect(Collectors.toMap(Course::getId, Function.identity()));
        Map<Long, SysUser> users = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getOrgId, UserContext.orgId())).stream()
                .collect(Collectors.toMap(SysUser::getId, Function.identity()));
        LocalDateTime now = LocalDateTime.now();
        return Result.ok(invites.stream().map(invite -> {
            Map<String, Object> view = new LinkedHashMap<>();
            Course course = invite.getCourseId() == null ? null : courses.get(invite.getCourseId());
            SysUser teacher = invite.getTeacherId() == null ? null : users.get(invite.getTeacherId());
            view.put("id", invite.getId());
            view.put("token", invite.getToken());
            view.put("title", invite.getTitle());
            view.put("courseId", invite.getCourseId());
            view.put("courseName", course == null ? "" : course.getName());
            view.put("teacherId", invite.getTeacherId());
            view.put("teacherName", teacher == null ? "" : teacher.getName());
            view.put("channelCode", invite.getChannelCode());
            view.put("expireAt", invite.getExpireAt());
            view.put("enabled", invite.getEnabled());
            view.put("usedCount", invite.getUsedCount() == null ? 0 : invite.getUsedCount());
            view.put("usedLimit", invite.getUsedLimit());
            view.put("source", invite.getSource());
            view.put("createdAt", invite.getCreatedAt());
            view.put("expired", invite.getExpireAt() != null && invite.getExpireAt().isBefore(now));
            return view;
        }).toList());
    }

    public record InviteRequest(String title, Long courseId, Long teacherId, Integer expireDays,
                                String channelCode) {
    }

    @PostMapping("/trial-invites")
    public Result<Map<String, Object>> create(@RequestBody InviteRequest request) {
        if (scopeService.isParent()) {
            throw new BizException(403, "家长账号不可创建试听邀约");
        }
        TrialInvite invite = new TrialInvite();
        invite.setOrgId(UserContext.orgId());
        invite.setCampusId(campusService.currentCampusId());
        invite.setToken(UUID.randomUUID().toString().replace("-", ""));
        invite.setTitle(blank(request.title()) ? "免费试听课预约" : request.title().trim());
        if (!blank(request.channelCode())) {
            String code = request.channelCode().trim().toUpperCase();
            long exists = channelMapper.selectCount(new LambdaQueryWrapper<com.qiming.ai.entity.MktChannel>()
                    .eq(com.qiming.ai.entity.MktChannel::getOrgId, UserContext.orgId())
                    .eq(com.qiming.ai.entity.MktChannel::getCode, code));
            if (exists == 0) {
                throw new BizException("渠道码不存在，请先在「渠道活码」里创建");
            }
            invite.setChannelCode(code);
        }
        if (request.courseId() != null) {
            Course course = courseMapper.selectById(request.courseId());
            if (course == null || !Objects.equals(course.getOrgId(), UserContext.orgId())) {
                throw new BizException("课程不存在");
            }
            invite.setCourseId(course.getId());
        }
        if (request.teacherId() != null) {
            SysUser teacher = userMapper.selectById(request.teacherId());
            if (teacher == null || !Objects.equals(teacher.getOrgId(), UserContext.orgId())) {
                throw new BizException("老师不存在");
            }
            invite.setTeacherId(teacher.getId());
        }
        int days = request.expireDays() == null ? 30 : Math.max(1, Math.min(365, request.expireDays()));
        invite.setExpireAt(LocalDateTime.now().plusDays(days).with(LocalTime.MAX));
        invite.setEnabled(1);
        invite.setUsedCount(0);
        invite.setCreatedBy(UserContext.userId());
        invite.setCreatedAt(LocalDateTime.now());
        inviteMapper.insert(invite);
        return Result.ok(Map.of("id", invite.getId(), "token", invite.getToken()));
    }

    public record InviteUpdateRequest(Integer enabled) {
    }

    @PutMapping("/trial-invites/{id}")
    public Result<Map<String, Object>> update(@PathVariable Long id, @RequestBody InviteUpdateRequest request) {
        TrialInvite invite = requireInvite(id);
        if (request.enabled() != null) {
            invite.setEnabled(request.enabled() == 1 ? 1 : 0);
        }
        inviteMapper.updateById(invite);
        return Result.ok(Map.of("id", invite.getId(), "enabled", invite.getEnabled()));
    }

    @GetMapping("/public/trial-invite/{token}")
    public Result<Map<String, Object>> publicInfo(@PathVariable String token) {
        TrialInvite invite = inviteMapper.selectOne(new LambdaQueryWrapper<TrialInvite>()
                .eq(TrialInvite::getToken, token).last("limit 1"));
        if (invite == null) {
            throw new BizException("预约链接不存在或已失效");
        }
        Org org = orgMapper.selectById(invite.getOrgId());
        Campus campus = invite.getCampusId() == null ? null : campusMapper.selectById(invite.getCampusId());
        Course course = invite.getCourseId() == null ? null : courseMapper.selectById(invite.getCourseId());
        SysUser teacher = invite.getTeacherId() == null ? null : userMapper.selectById(invite.getTeacherId());
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("title", invite.getTitle());
        view.put("orgName", org == null ? "" : org.getName());
        view.put("campusName", campus == null ? "" : campus.getName());
        view.put("campusAddress", campus == null ? "" : campus.getAddress());
        view.put("campusPhone", campus == null ? "" : campus.getPhone());
        view.put("courseName", course == null ? "" : course.getName());
        view.put("teacherName", teacher == null ? "" : teacher.getName());
        view.put("channelCode", invite.getChannelCode());
        view.put("expireAt", invite.getExpireAt());
        view.put("enabled", invite.getEnabled());
        view.put("usedLimit", invite.getUsedLimit());
        view.put("usedCount", invite.getUsedCount() == null ? 0 : invite.getUsedCount());
        view.put("expired", invite.getExpireAt() != null && invite.getExpireAt().isBefore(LocalDateTime.now()));
        // AI 链接：页面打开即上报点击，仅当来源为 AI_KF，避免人工邀约产生噪音
        if (AI_SOURCE.equalsIgnoreCase(invite.getSource())) {
            aiLinkMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<
                    WecomAiLink>()
                    .eq(WecomAiLink::getOrgId, invite.getOrgId())
                    .eq(WecomAiLink::getToken, invite.getToken())
                    .eq(WecomAiLink::getKind, WecomAiLink.KIND_TRIAL)
                    .eq(WecomAiLink::getStatus, WecomAiLink.STATUS_SENT)
                    .isNull(WecomAiLink::getClickedAt)
                    .set(WecomAiLink::getClickedAt, LocalDateTime.now())
                    .set(WecomAiLink::getStatus, WecomAiLink.STATUS_CLICKED));
        }
        return Result.ok(view);
    }

    public record BookingRequest(String childName, String phone, String trialDate, String startTime, String remark) {
    }

    @PostMapping("/public/trial-invite/{token}")
    public Result<Map<String, Object>> book(@PathVariable String token, @RequestBody BookingRequest request) {
        TrialInvite invite = inviteMapper.selectOne(new LambdaQueryWrapper<TrialInvite>()
                .eq(TrialInvite::getToken, token).last("limit 1"));
        if (invite == null) {
            throw new BizException("预约链接不存在或已失效");
        }
        if (invite.getEnabled() == null || invite.getEnabled() != 1) {
            throw new BizException("该预约链接已停用，请联系老师重新获取");
        }
        if (invite.getExpireAt() != null && invite.getExpireAt().isBefore(LocalDateTime.now())) {
            throw new BizException("该预约链接已过期，请联系老师重新获取");
        }
        String childName = request.childName() == null ? "" : request.childName().trim();
        if (childName.isEmpty()) {
            throw new BizException("请填写孩子姓名");
        }
        String phone = request.phone() == null ? "" : request.phone().trim();
        if (!phone.matches("^1\\d{10}$")) {
            throw new BizException("请填写正确的手机号，方便老师联系你");
        }
        LocalDate date;
        try {
            date = LocalDate.parse(request.trialDate() == null ? "" : request.trialDate().trim());
        } catch (Exception e) {
            throw new BizException("请选择试听日期");
        }
        if (date.isBefore(LocalDate.now())) {
            throw new BizException("试听日期不能早于今天");
        }
        String start = blank(request.startTime()) ? "18:00" : request.startTime().trim();
        if (!start.matches("^\\d{2}:\\d{2}$")) {
            throw new BizException("请选择试听时间");
        }
        Course course = invite.getCourseId() == null ? null : courseMapper.selectById(invite.getCourseId());
        String end = plusHour(start);

        LocalDateTime now = LocalDateTime.now();
        int usedLimit = invite.getUsedLimit() == null ? 0 : invite.getUsedLimit();
        int usedCount = invite.getUsedCount() == null ? 0 : invite.getUsedCount();
        boolean aiLink = AI_SOURCE.equalsIgnoreCase(invite.getSource());
        boolean previewLink = AI_PREVIEW_SOURCE.equalsIgnoreCase(invite.getSource());
        String nickname = "";
        if (aiLink && !blank(invite.getWecomExternalUserId())) {
            com.qiming.ai.entity.WecomConversation conversation = conversationMapper.selectOne(
                    new LambdaQueryWrapper<com.qiming.ai.entity.WecomConversation>()
                            .eq(com.qiming.ai.entity.WecomConversation::getOrgId, invite.getOrgId())
                            .eq(com.qiming.ai.entity.WecomConversation::getExternalUserId,
                                    invite.getWecomExternalUserId())
                            .last("limit 1"));
            nickname = conversation == null || blank(conversation.getNickname())
                    ? "微信家长" : conversation.getNickname();
        }
        String remark = request.remark() == null ? "" : request.remark().trim();

        // 同链接改期：同一孩子用同一链接再约，只更新日期时间，不新建试听与线索，归属不变
        if (aiLink) {
            com.qiming.ai.entity.WecomAiLink link = aiLinkMapper.selectOne(
                    new LambdaQueryWrapper<com.qiming.ai.entity.WecomAiLink>()
                            .eq(com.qiming.ai.entity.WecomAiLink::getOrgId, invite.getOrgId())
                            .eq(com.qiming.ai.entity.WecomAiLink::getToken, invite.getToken())
                            .eq(com.qiming.ai.entity.WecomAiLink::getKind,
                                    com.qiming.ai.entity.WecomAiLink.KIND_TRIAL)
                            .orderByDesc(com.qiming.ai.entity.WecomAiLink::getId).last("limit 1"));
            if (link != null && link.getTrialId() != null) {
                Trial existing = trialMapper.selectById(link.getTrialId());
                if (existing != null && "BOOKED".equals(existing.getStatus())
                        && Objects.equals(existing.getChildName(), childName)) {
                    // 改期只允许原预约手机号：避免拿到链接的人改别人孩子的预约
                    if (!blank(existing.getPhone()) && !existing.getPhone().equals(phone)) {
                        throw new BizException("该链接已为「" + childName + "」预约，改期请使用原手机号（尾号 "
                                + phoneTail(existing.getPhone()) + "），或联系老师重新获取链接");
                    }
                    // 改期也要避开老师冲突，排除当前这条试听本身
                    checkTrialConflict(invite, existing.getId(), date, start, end);
                    existing.setTrialDate(date);
                    existing.setStartTime(start);
                    existing.setEndTime(end);
                    trialMapper.updateById(existing);
                    if (existing.getLeadId() != null) {
                        Lead lead = leadMapper.selectById(existing.getLeadId());
                        if (lead != null) {
                            lead.setNextFollowDate(date.isBefore(LocalDate.now()) ? LocalDate.now() : date);
                            lead.setLastFollowAt(now);
                            lead.setUpdatedAt(now);
                            leadMapper.updateById(lead);
                        }
                    }
                    Map<String, Object> changed = new LinkedHashMap<>();
                    changed.put("id", existing.getId());
                    changed.put("leadId", existing.getLeadId());
                    changed.put("trialDate", existing.getTrialDate());
                    changed.put("startTime", existing.getStartTime());
                    changed.put("endTime", existing.getEndTime());
                    changed.put("changed", true);
                    return Result.ok(changed);
                }
            }
        }

        // 重复提交：同手机号 + 同日期 + 同时间 24 小时内已有 BOOKED，直接返回原记录，不重复计数
        Trial duplicate = trialMapper.selectOne(new LambdaQueryWrapper<Trial>()
                .eq(Trial::getOrgId, invite.getOrgId())
                .eq(Trial::getPhone, phone)
                .eq(Trial::getTrialDate, date)
                .eq(Trial::getStartTime, start)
                .eq(Trial::getStatus, "BOOKED")
                .ge(Trial::getCreatedAt, now.minusHours(24))
                .orderByDesc(Trial::getId).last("limit 1"));
        if (duplicate != null) {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("id", duplicate.getId());
            result.put("leadId", duplicate.getLeadId());
            result.put("trialDate", duplicate.getTrialDate());
            result.put("startTime", duplicate.getStartTime());
            result.put("endTime", duplicate.getEndTime());
            result.put("duplicate", true);
            return Result.ok(result);
        }

        // 改期与重复提交优先返回；确实要新建预约时才校验使用上限，避免家长改期被误拦
        if (usedLimit > 0 && usedCount >= usedLimit) {
            throw new BizException("该预约链接已达使用上限，请联系老师重新获取");
        }
        // 新建预约前校验老师冲突：公开接口没有登录上下文，按邀约所属机构临时建上下文，校验完立即清理
        checkTrialConflict(invite, null, date, start, end);

        // 线索：AI 链接优先按 external_user_id 命中（以会话线索为准），再按手机号兜底
        Lead lead = null;
        if (aiLink && !blank(invite.getWecomExternalUserId())) {
            lead = leadMapper.selectOne(new LambdaQueryWrapper<Lead>()
                    .eq(Lead::getOrgId, invite.getOrgId())
                    .eq(Lead::getExternalUserId, invite.getWecomExternalUserId())
                    .eq(Lead::getDeleted, 0)
                    .orderByDesc(Lead::getId).last("limit 1"));
        }
        if (lead == null) {
            lead = leadMapper.selectOne(new LambdaQueryWrapper<Lead>()
                    .eq(Lead::getOrgId, invite.getOrgId())
                    .eq(Lead::getPhone, phone)
                    .eq(Lead::getDeleted, 0)
                    .orderByDesc(Lead::getId).last("limit 1"));
        }
        if (lead == null) {
            lead = new Lead();
            lead.setOrgId(invite.getOrgId());
            lead.setCampusId(invite.getCampusId());
            lead.setChildName(childName);
            lead.setParentName("家长");
            lead.setPhone(phone);
            lead.setSource(aiLink ? "企微AI试听" : previewLink ? "企微AI试聊预览" : "试听邀约");
            lead.setStage("TRIAL");
            lead.setIntentLevel("B");
            lead.setIntentScore(aiLink ? 70 : 60);
            Long owner = aiLink && invite.getOwnerId() != null ? invite.getOwnerId() : invite.getCreatedBy();
            lead.setOwnerId(owner);
            if (aiLink) {
                // 必须写 external_user_id，否则会话与线索断链
                lead.setExternalUserId(invite.getWecomExternalUserId());
            }
            lead.setNextFollowDate(date.isBefore(LocalDate.now()) ? LocalDate.now() : date);
            if (!blank(invite.getChannelCode())) {
                lead.setChannelCode(invite.getChannelCode());
            }
            if (aiLink) {
                lead.setRemark("AI 接待识别试听意向并发送报名链接；家长自助预约 " + date + " " + start
                        + "；会话 " + nickname);
            } else if (previewLink) {
                // 试聊预览属于配置验证：来源单独标记，避免混入真实 AI 发送转化
                lead.setRemark("AI 试聊预览链接自助预约 " + date + " " + start + "（预览来源，非正式外发）");
            } else {
                lead.setRemark("通过试听邀约链接预约 " + date + " " + start
                        + (blank(invite.getChannelCode()) ? "" : "；渠道：" + invite.getChannelCode())
                        + (remark.isEmpty() ? "" : "；留言：" + remark));
            }
            lead.setDeleted(0);
            lead.setCreatedAt(now);
            lead.setUpdatedAt(now);
            leadMapper.insert(lead);
            readService.onOwnerChanged(lead.getOrgId(), lead.getExternalUserId(), lead.getOwnerId(),
                    aiLink ? "AI_TRIAL_BOOKED" : "TRIAL_INVITE", now);
        } else {
            boolean ownerChanged = false;
            if (lead.getOwnerId() == null) {
                Long owner = aiLink && invite.getOwnerId() != null ? invite.getOwnerId() : invite.getCreatedBy();
                if (owner != null) {
                    // 不抢单：只在原本没有负责人时补，已归属线索保持不变
                    lead.setOwnerId(owner);
                    ownerChanged = true;
                }
            }
            if (lead.getCampusId() == null) {
                lead.setCampusId(invite.getCampusId());
            }
            if (aiLink && blank(lead.getExternalUserId())) {
                lead.setExternalUserId(invite.getWecomExternalUserId());
            }
            if (blank(lead.getChannelCode()) && !blank(invite.getChannelCode())) {
                lead.setChannelCode(invite.getChannelCode());
            }
            String extra = aiLink
                    ? "AI 链接自助预约 " + date + " " + start + "；会话 " + nickname
                    : previewLink
                    ? "AI 试聊预览链接自助预约 " + date + " " + start + "（预览来源）"
                    : "再次通过邀约链接预约 " + date + " " + start
                    + (blank(invite.getChannelCode()) ? "" : "（渠道 " + invite.getChannelCode() + "）");
            lead.setRemark((lead.getRemark() == null || lead.getRemark().isBlank())
                    ? extra : lead.getRemark() + "；" + extra);
            if ("NEW".equals(lead.getStage())) {
                lead.setStage("TRIAL");
            }
            if (aiLink) {
                // AI 对话有明确意向证据，意向分按 70 记录；只升不降
                lead.setIntentLevel("B");
                if (lead.getIntentScore() == null || lead.getIntentScore() < 70) {
                    lead.setIntentScore(70);
                }
            }
            lead.setNextFollowDate(date.isBefore(LocalDate.now()) ? LocalDate.now() : date);
            lead.setLastFollowAt(now);
            lead.setUpdatedAt(now);
            leadMapper.updateById(lead);
            if (ownerChanged) {
                readService.onOwnerChanged(lead.getOrgId(), lead.getExternalUserId(), lead.getOwnerId(),
                        aiLink ? "AI_TRIAL_BOOKED" : "TRIAL_INVITE", now);
            }
        }

        Trial trial = new Trial();
        trial.setOrgId(invite.getOrgId());
        trial.setCampusId(invite.getCampusId());
        trial.setCreatedBy(aiLink && invite.getOwnerId() != null ? invite.getOwnerId() : invite.getCreatedBy());
        trial.setLeadId(lead.getId());
        trial.setChildName(childName);
        trial.setPhone(phone);
        trial.setCourseId(invite.getCourseId());
        trial.setCourseName(course == null ? null : course.getName());
        trial.setTeacherId(invite.getTeacherId());
        trial.setTrialDate(date);
        trial.setStartTime(start);
        trial.setEndTime(end);
        trial.setStatus("BOOKED");
        if (aiLink) {
            String summary = nickname;
            trial.setFeedback("AI 企微自助预约：" + (summary.length() > 40 ? summary.substring(0, 40) : summary)
                    + (remark.isEmpty() ? "" : "；留言：" + remark));
            trial.setSource(AI_SOURCE);
            trial.setWecomExternalUserId(invite.getWecomExternalUserId());
        } else if (previewLink) {
            trial.setFeedback("AI 试聊预览自助预约" + (remark.isEmpty() ? "" : "；留言：" + remark));
            trial.setSource(AI_PREVIEW_SOURCE);
        } else {
            trial.setFeedback(remark.isEmpty() ? "邀约链接自助预约" : "邀约链接预约：" + remark);
        }
        trial.setCreatedAt(now);
        trialMapper.insert(trial);

        invite.setUsedCount(usedCount + 1);
        inviteMapper.updateById(invite);

        if (aiLink) {
            // 回填链接台账，家长打开/预约可统计；同时把会话阶段推进到「已约试听」
            aiLinkMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<
                    com.qiming.ai.entity.WecomAiLink>()
                    .eq(com.qiming.ai.entity.WecomAiLink::getOrgId, invite.getOrgId())
                    .eq(com.qiming.ai.entity.WecomAiLink::getToken, invite.getToken())
                    .eq(com.qiming.ai.entity.WecomAiLink::getKind, com.qiming.ai.entity.WecomAiLink.KIND_TRIAL)
                    .set(com.qiming.ai.entity.WecomAiLink::getBookedAt, now)
                    .set(com.qiming.ai.entity.WecomAiLink::getTrialId, trial.getId())
                    .set(com.qiming.ai.entity.WecomAiLink::getStatus,
                            com.qiming.ai.entity.WecomAiLink.STATUS_BOOKED)
                    .set(com.qiming.ai.entity.WecomAiLink::getLeadId, lead.getId()));
            if (!blank(invite.getWecomExternalUserId())) {
                conversationMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<
                        com.qiming.ai.entity.WecomConversation>()
                        .eq(com.qiming.ai.entity.WecomConversation::getOrgId, invite.getOrgId())
                        .eq(com.qiming.ai.entity.WecomConversation::getExternalUserId,
                                invite.getWecomExternalUserId())
                        .set(com.qiming.ai.entity.WecomConversation::getAiStage, "已约试听"));
            }
            todoService.createIfAbsent(invite.getOrgId(), invite.getCampusId(), "AI_TRIAL_BOOKED",
                    "家长已自助预约试听",
                    "家长 " + childName + " 预约 " + date + " " + start + "，请电话确认",
                    "TRIAL", trial.getId(), lead.getOwnerId(), now.plusHours(2));
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", trial.getId());
        result.put("leadId", lead.getId());
        result.put("trialDate", trial.getTrialDate());
        result.put("startTime", trial.getStartTime());
        result.put("endTime", trial.getEndTime());
        return Result.ok(result);
    }

    private TrialInvite requireInvite(Long id) {
        TrialInvite invite = inviteMapper.selectById(id);
        if (invite == null || !Objects.equals(invite.getOrgId(), UserContext.orgId())) {
            throw new BizException("邀约链接不存在");
        }
        Long campus = scopeService.campusFilter();
        if (campus != null && invite.getCampusId() != null && !Objects.equals(campus, invite.getCampusId())
                && !Objects.equals(UserContext.userId(), invite.getCreatedBy())) {
            throw new BizException(403, "该链接不属于你负责的校区");
        }
        return invite;
    }

    /**
     * 家长自助预约的老师时段校验：课次 / 已排补课 / 其它试听。
     * 公开接口没有登录上下文，按邀约所属机构临时建立上下文，校验完立即清理；
     * excludeTrialId 用于同链接改期，排除当前这条试听自身。
     */
    private void checkTrialConflict(TrialInvite invite, Long excludeTrialId, LocalDate date,
                                    String start, String end) {
        if (invite.getTeacherId() == null) {
            return;
        }
        try {
            UserContext.set(new LoginUser(invite.getCreatedBy(), invite.getOrgId(), "家长自助预约", "INVITE"));
            lessonConflictService.checkTrialConflict(excludeTrialId, invite.getTeacherId(), null,
                    date, start, end, null);
        } catch (BizException e) {
            // 公开页面不回显其它孩子的姓名，冲突统一提示换个时间
            throw new BizException("该时段老师已有其它安排，请换个时间预约或直接联系老师");
        } finally {
            UserContext.clear();
        }
    }

    private String plusHour(String start) {
        try {
            LocalTime time = LocalTime.parse(start);
            return time.plusHours(1).toString().substring(0, 5);
        } catch (Exception e) {
            return "19:00";
        }
    }

    /** 只暴露手机号后四位，用于改期校验提示 */
    private String phoneTail(String phone) {
        return phone == null || phone.length() < 4 ? "" : phone.substring(phone.length() - 4);
    }

    private boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
