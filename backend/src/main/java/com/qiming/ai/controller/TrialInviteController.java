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
import com.qiming.ai.mapper.CampusMapper;
import com.qiming.ai.mapper.CourseMapper;
import com.qiming.ai.mapper.LeadMapper;
import com.qiming.ai.mapper.OrgMapper;
import com.qiming.ai.mapper.SysUserMapper;
import com.qiming.ai.mapper.TrialInviteMapper;
import com.qiming.ai.mapper.TrialMapper;
import com.qiming.ai.service.CampusService;
import com.qiming.ai.service.LessonConflictService;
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
        view.put("expired", invite.getExpireAt() != null && invite.getExpireAt().isBefore(LocalDateTime.now()));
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
        // 家长自助预约也要占老师的时段：落库前按老师走一次冲突校验（课次 / 已排补课 / 其它试听），
        // 否则家长约上的时间会和老师已排的课撞车。公开接口没有登录上下文，这里按邀约所属机构临时
        // 建立上下文供校验取数，校验完立即清理；邀约没指定老师时没有可校验的维度，直接跳过。
        if (invite.getTeacherId() != null) {
            try {
                UserContext.set(new LoginUser(invite.getCreatedBy(), invite.getOrgId(), "家长自助预约", "INVITE"));
                lessonConflictService.checkTrialConflict(null, invite.getTeacherId(), null, date, start, end, null);
            } catch (BizException e) {
                // 公开页面不回显其它孩子的姓名，冲突统一提示换个时间
                throw new BizException("该时段老师已有其它安排，请换个时间预约或直接联系老师");
            } finally {
                UserContext.clear();
            }
        }

        Trial trial = new Trial();
        trial.setOrgId(invite.getOrgId());
        trial.setCampusId(invite.getCampusId());
        trial.setCreatedBy(invite.getCreatedBy());
        trial.setChildName(childName);
        trial.setPhone(phone);
        trial.setCourseId(invite.getCourseId());
        trial.setCourseName(course == null ? null : course.getName());
        trial.setTeacherId(invite.getTeacherId());
        trial.setTrialDate(date);
        trial.setStartTime(start);
        trial.setEndTime(end);
        trial.setStatus("BOOKED");
        String remark = request.remark() == null ? "" : request.remark().trim();
        trial.setFeedback(remark.isEmpty() ? "邀约链接自助预约" : "邀约链接预约：" + remark);
        trial.setCreatedAt(LocalDateTime.now());
        trialMapper.insert(trial);

        invite.setUsedCount((invite.getUsedCount() == null ? 0 : invite.getUsedCount()) + 1);
        inviteMapper.updateById(invite);

        // 邀约预约自动接线索：顾问能在线索池看到，渠道/来源也能统计
        Lead lead = leadMapper.selectOne(new LambdaQueryWrapper<Lead>()
                .eq(Lead::getOrgId, invite.getOrgId())
                .eq(Lead::getPhone, phone)
                .eq(Lead::getDeleted, 0)
                .last("limit 1"));
        if (lead == null) {
            lead = new Lead();
            lead.setOrgId(invite.getOrgId());
            lead.setCampusId(invite.getCampusId());
            lead.setChildName(childName);
            lead.setParentName("家长");
            lead.setPhone(phone);
            lead.setSource("试听邀约");
            lead.setStage("TRIAL");
            lead.setIntentLevel("B");
            lead.setIntentScore(60);
            lead.setOwnerId(invite.getCreatedBy());
            // 家长自助约上试听：当天跟进任务对齐到试听日，顾问上线就能在待办里看到
            lead.setNextFollowDate(date.isBefore(LocalDate.now()) ? LocalDate.now() : date);
            if (!blank(invite.getChannelCode())) {
                lead.setChannelCode(invite.getChannelCode());
            }
            lead.setRemark("通过试听邀约链接预约 " + date + " " + start
                    + (blank(invite.getChannelCode()) ? "" : "；渠道：" + invite.getChannelCode())
                    + (remark.isEmpty() ? "" : "；留言：" + remark));
            lead.setDeleted(0);
            lead.setCreatedAt(LocalDateTime.now());
            lead.setUpdatedAt(LocalDateTime.now());
            leadMapper.insert(lead);
            // 邀约链接首次挂负责人：客户已有企微会话时补交接基线
            readService.onOwnerChanged(lead.getOrgId(), lead.getExternalUserId(), lead.getOwnerId(),
                    "TRIAL_INVITE", LocalDateTime.now());
        } else {
            boolean ownerChanged = false;
            if (lead.getOwnerId() == null && invite.getCreatedBy() != null) {
                lead.setOwnerId(invite.getCreatedBy());
                ownerChanged = true;
            }
            if (lead.getCampusId() == null) {
                lead.setCampusId(invite.getCampusId());
            }
            if (blank(lead.getChannelCode()) && !blank(invite.getChannelCode())) {
                lead.setChannelCode(invite.getChannelCode());
            }
            String extra = "再次通过邀约链接预约 " + date + " " + start
                    + (blank(invite.getChannelCode()) ? "" : "（渠道 " + invite.getChannelCode() + "）");
            lead.setRemark((lead.getRemark() == null || lead.getRemark().isBlank())
                    ? extra : lead.getRemark() + "；" + extra);
            if ("NEW".equals(lead.getStage())) {
                lead.setStage("TRIAL");
            }
            // 改到更晚的试听时段时，跟进任务跟着顺延，不再挂着旧日期的逾期
            lead.setNextFollowDate(date.isBefore(LocalDate.now()) ? LocalDate.now() : date);
            lead.setLastFollowAt(LocalDateTime.now());
            lead.setUpdatedAt(LocalDateTime.now());
            leadMapper.updateById(lead);
            // 老线索原本没负责人、这次归到邀约顾问名下：补交接基线
            if (ownerChanged) {
                readService.onOwnerChanged(lead.getOrgId(), lead.getExternalUserId(), lead.getOwnerId(),
                        "TRIAL_INVITE", LocalDateTime.now());
            }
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

    private String plusHour(String start) {
        try {
            LocalTime time = LocalTime.parse(start);
            return time.plusHours(1).toString().substring(0, 5);
        } catch (Exception e) {
            return "19:00";
        }
    }

    private boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
