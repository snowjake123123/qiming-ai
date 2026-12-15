package com.qiming.ai.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.Lesson;
import com.qiming.ai.entity.Notice;
import com.qiming.ai.entity.Student;
import com.qiming.ai.mapper.LessonMapper;
import com.qiming.ai.mapper.NoticeMapper;
import com.qiming.ai.mapper.StudentMapper;
import com.qiming.ai.service.LessonReminderService;
import com.qiming.ai.service.NoticeDeliveryService;
import com.qiming.ai.wecom.WecomService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 提醒中心：上课提醒等家校通知在这里生成、复制与标记已发送
 */
@Slf4j
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class NoticeController {

    private final NoticeMapper noticeMapper;
    private final LessonMapper lessonMapper;
    private final StudentMapper studentMapper;
    private final WecomService wecomService;
    private final ScopeService scopeService;
    private final LessonReminderService reminderService;
    private final com.qiming.ai.service.WechatMpService wechatMpService;
    private final com.qiming.ai.service.TodoService todoService;
    private final NoticeDeliveryService deliveryService;

    @GetMapping("/notices")
    public Result<Map<String, Object>> list(@RequestParam(required = false) String status,
                                            @RequestParam(required = false) String type) {
        if (scopeService.isParent()) {
            throw new BizException(403, "家长账号请使用家长端接口");
        }
        Long orgId = UserContext.orgId();
        LambdaQueryWrapper<Notice> base = new LambdaQueryWrapper<Notice>()
                .eq(Notice::getOrgId, orgId);
        if (type != null && !type.isBlank() && !"ALL".equals(type)) {
            base.eq(Notice::getType, type);
        }
        // 老师只看自己班级学员的提醒；校长切换校区后只看该校区学员的提醒
        List<Long> visible = scopeService.visibleStudentIds();
        if (visible != null) {
            if (visible.isEmpty()) {
                return Result.ok(emptyNoticeView());
            }
            base.in(Notice::getStudentId, visible);
        }
        // 统计与状态标签解耦：先算全量口径，再按标签过滤列表，避免「标签有数字列表没数据」或反过来
        List<Notice> scoped = noticeMapper.selectList(base.orderByDesc(Notice::getId));
        String target = status == null || status.isBlank() || "ALL".equalsIgnoreCase(status)
                ? "ALL" : status.trim().toUpperCase();
        List<Notice> notices = ("ALL".equals(target)
                ? scoped.stream()
                : scoped.stream().filter(n -> target.equals(n.getStatus())))
                .limit(200).toList();
        Map<Long, Student> students = studentMapper.selectList(new LambdaQueryWrapper<Student>()
                        .eq(Student::getOrgId, orgId)).stream()
                .collect(Collectors.toMap(Student::getId, Function.identity()));
        List<Map<String, Object>> items = notices.stream().map(notice -> {
            Student student = notice.getStudentId() == null ? null : students.get(notice.getStudentId());
            return noticeView(notice, student);
        }).toList();
        Map<String, Long> counts = new LinkedHashMap<>();
        counts.put("all", (long) scoped.size());
        counts.put("pending", scoped.stream().filter(n -> "PENDING".equals(n.getStatus())).count());
        counts.put("sent", scoped.stream().filter(n -> "SENT".equals(n.getStatus())).count());
        counts.put("failed", scoped.stream().filter(n -> "FAILED".equals(n.getStatus())).count());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("counts", counts);
        result.put("items", items);
        return Result.ok(result);
    }

    private Map<String, Object> emptyNoticeView() {
        Map<String, Long> counts = new LinkedHashMap<>();
        counts.put("all", 0L);
        counts.put("pending", 0L);
        counts.put("sent", 0L);
        counts.put("failed", 0L);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("counts", counts);
        result.put("items", List.of());
        return result;
    }

    /**
     * 提醒行视图：带上最终通道、送达状态与通道尝试链，失败行前端可展开看每个通道的原因与时间
     */
    private Map<String, Object> noticeView(Notice notice, Student student) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", notice.getId());
        item.put("type", notice.getType());
        item.put("typeLabel", typeLabel(notice.getType()));
        item.put("studentId", notice.getStudentId());
        item.put("studentName", student == null ? "" : student.getName());
        item.put("parentPhone", student == null ? "" : student.getParentPhone());
        item.put("lessonId", notice.getLessonId());
        item.put("title", notice.getTitle());
        item.put("content", notice.getContent());
        item.put("status", notice.getStatus());
        item.put("channel", notice.getChannel());
        item.put("channelLabel", NoticeDeliveryService.channelLabel(notice.getChannel()));
        item.put("deliverStatus", notice.getDeliverStatus());
        item.put("deliverError", notice.getDeliverError());
        item.put("externalMsgId", notice.getExternalMsgId());
        item.put("attempts", deliveryService.parseTrace(notice.getChannelTrace()));
        item.put("sentAt", notice.getSentAt());
        item.put("deliveredAt", notice.getDeliveredAt());
        item.put("clickedAt", notice.getClickedAt());
        item.put("createdAt", notice.getCreatedAt());
        return item;
    }

    /**
     * 单条提醒详情：最终通道、送达状态与每个通道的尝试结果都能查到
     */
    @GetMapping("/notices/{id}")
    public Result<Map<String, Object>> detail(@PathVariable Long id) {
        Notice notice = requireNotice(id);
        Student student = notice.getStudentId() == null ? null : studentMapper.selectById(notice.getStudentId());
        return Result.ok(noticeView(notice, student));
    }

    /**
     * 提醒渠道真实状态：微信、短信、企微客服是否配置好，决定这批提醒到底能发到哪些渠道
     */
    @GetMapping("/notices/channels")
    public Result<Map<String, Object>> channels() {
        if (scopeService.isParent()) {
            throw new BizException(403, "家长账号请使用家长端接口");
        }
        Long orgId = UserContext.orgId();
        Map<String, Object> mp = wechatMpService.view(orgId);
        Map<String, Object> wecom = wecomService.configView(orgId, null);
        boolean wechatMpReady = Boolean.TRUE.equals(mp.get("configured")) && Boolean.TRUE.equals(mp.get("enabled"))
                && (notBlank(mp.get("lessonTemplateId")) || notBlank(mp.get("feedbackTemplateId"))
                || notBlank(mp.get("surveyTemplateId")) || Boolean.TRUE.equals(mp.get("kfFallback")));
        boolean smsReady = Boolean.TRUE.equals(mp.get("smsEnabled"))
                && notBlank(mp.get("smsAccessKey")) && notBlank(mp.get("smsAccessSecretMasked"))
                && notBlank(mp.get("smsSignName")) && notBlank(mp.get("smsTemplateCode"));
        boolean wecomReady = Boolean.TRUE.equals(wecom.get("configured"))
                && Boolean.TRUE.equals(wecom.get("chatReady"));
        List<Map<String, Object>> channels = new ArrayList<>();
        channels.add(channelItem("INAPP", "站内提醒", true, "家长端消息中心直接可见"));
        channels.add(channelItem("WECOM", "企微客服", wecomReady,
                wecomReady ? "已配置，可发给已绑定企微的家长" : "未配置企微客服会话"));
        channels.add(channelItem("WECHAT_MP", "微信服务号", wechatMpReady,
                wechatMpReady ? "已配置，可发给已绑定 openid 的家长" : "未配置或未启用"));
        channels.add(channelItem("SMS", "短信", smsReady,
                smsReady ? "已配置，可作为兜底渠道" : "未配置"));
        boolean external = wecomReady || wechatMpReady || smsReady;
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("channels", channels);
        result.put("insiteOnly", !external);
        if (external) {
            List<String> names = channels.stream()
                    .filter(item -> Boolean.TRUE.equals(item.get("available")))
                    .map(item -> String.valueOf(item.get("name"))).toList();
            result.put("message", "可用渠道：" + String.join("、", names));
        } else {
            result.put("message", "当前仅站内提醒，微信/短信未配置");
        }
        return Result.ok(result);
    }

    private Map<String, Object> channelItem(String code, String name, boolean available, String detail) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("code", code);
        item.put("name", name);
        item.put("available", available);
        item.put("detail", detail);
        return item;
    }

    private boolean notBlank(Object value) {
        return value != null && !String.valueOf(value).isBlank();
    }

    /**
     * 生成未来 N 天的上课提醒（默认明天一天），重复执行不会重复生成：
     * 文案一律按课次当前的日期 / 时间 / 教室 / 老师 / 单元重算，
     * 同一课次已有提醒时回写文案（已发送的只改文案，不改发送状态），同一学员只保留一条
     */
    @PostMapping("/notices/generate")
    public Result<Map<String, Object>> generate(@RequestParam(required = false) Integer days) {
        if (scopeService.isParent() || scopeService.isSales()) {
            throw new BizException(403, "仅校长、老师或平台管理员可生成提醒");
        }
        int span = days == null ? 1 : Math.min(Math.max(1, days), 7);
        LocalDate from = LocalDate.now();
        LocalDate to = from.plusDays(span);
        Long campus = scopeService.campusFilter();
        List<Lesson> lessons = lessonMapper.selectList(new LambdaQueryWrapper<Lesson>()
                .eq(Lesson::getOrgId, UserContext.orgId())
                .eq(campus != null, Lesson::getCampusId, campus)
                .between(Lesson::getLessonDate, from, to)
                .ne(Lesson::getStatus, "CANCELED")
                .orderByAsc(Lesson::getLessonDate).orderByAsc(Lesson::getStartTime));
        if (scopeService.isTeacher()) {
            // 老师只给自己带的课生成提醒
            lessons = lessons.stream()
                    .filter(lesson -> Objects.equals(lesson.getTeacherId(), UserContext.userId()))
                    .toList();
        }

        int created = 0;
        int updated = 0;
        int removed = 0;
        int skipped = 0;
        int rosterTotal = 0;
        for (Lesson lesson : lessons) {
            LessonReminderService.SyncResult result = reminderService.syncLesson(lesson, true);
            created += result.created();
            updated += result.updated();
            removed += result.removed();
            skipped += result.skipped();
            rosterTotal += result.roster();
        }
        // 课次删除后残留的孤儿提醒不参与重建，这里一并置为失效
        int stale = reminderService.sweepOrphanNotices(UserContext.orgId());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("created", created);
        result.put("updated", updated);
        result.put("removed", removed);
        result.put("skipped", skipped);
        result.put("stale", stale);
        result.put("lessons", lessons.size());
        result.put("students", rosterTotal);
        // 生成 0 条时把原因说清楚，避免用户以为是功能坏了
        if (created > 0 || updated > 0) {
            result.put("message", "已生成 " + created + " 条上课提醒"
                    + (updated > 0 ? "，并按最新课次时间修正了 " + updated + " 条提醒文案" : ""));
        } else if (lessons.isEmpty()) {
            result.put("message", "未来 " + span + " 天内当前校区没有排课，请先到课表排课");
        } else if (rosterTotal == 0) {
            result.put("message", "已排课的班级还没有学员，请先给班级添加学员再生成提醒");
        } else {
            result.put("message", "这些课的提醒都已生成过且与课表一致，可在「待发送」里查看");
        }
        if (stale > 0) {
            result.put("message", result.get("message") + "；已把 " + stale + " 条课次已删除的提醒标记为失效");
        }
        return Result.ok(result);
    }

    @PutMapping("/notices/{id}/sent")
    public Result<Map<String, Object>> markSent(@PathVariable Long id) {
        Notice notice = requireNotice(id);
        // 课次已删除等失效提醒不允许再被标记为已发送，直接置为失效并说明原因
        String reason = reminderService.invalidReason(notice);
        if (reason != null) {
            reminderService.markStale(notice);
            throw new BizException("该提醒已失效：" + reason);
        }
        if (!"SENT".equals(notice.getStatus()) || notice.getDeliverError() != null) {
            // 站内提醒家长端消息中心已经能看到，人工标记即视为站内送达，失败原因一并清掉
            notice.setStatus("SENT");
            notice.setChannel("INAPP");
            notice.setDeliverStatus(NoticeDeliveryService.STATUS_SENT);
            notice.setDeliverError(null);
            notice.setSentAt(LocalDateTime.now());
            notice.setDeliveredAt(LocalDateTime.now());
            noticeMapper.updateById(notice);
            todoService.closePendingByRef(notice.getOrgId(), NoticeDeliveryService.TODO_TYPE,
                    "NOTICE", notice.getId(), UserContext.userId());
        }
        return Result.ok(Map.of("id", notice.getId(), "status", notice.getStatus()));
    }

    public record SendRequest(List<Long> ids) {
    }

    /**
     * 把提醒真实发给家长：按「微信模板消息 → 企微客服消息 → 短信」逐级降级，
     * 每个通道的结果都记到通道尝试链上，全部通道失败才判定失败并生成待办
     */
    @PostMapping("/notices/send")
    public Result<Map<String, Object>> send(@RequestBody(required = false) SendRequest request) {
        if (scopeService.isParent() || scopeService.isSales()) {
            throw new BizException(403, "仅校长、老师或平台管理员可发送提醒");
        }
        LambdaQueryWrapper<Notice> query = new LambdaQueryWrapper<Notice>()
                .eq(Notice::getOrgId, UserContext.orgId())
                // 上次发送失败的也一并重试，避免失败提醒卡在列表里没人管
                .in(Notice::getStatus, List.of("PENDING", "FAILED"));
        List<Long> visible = scopeService.visibleStudentIds();
        if (visible != null) {
            if (visible.isEmpty()) {
                return Result.ok(Map.of("total", 0, "sent", 0, "skipped", 0, "failed", 0,
                        "message", "当前范围没有待发送的提醒"));
            }
            query.in(Notice::getStudentId, visible);
        }
        if (request != null && request.ids() != null && !request.ids().isEmpty()) {
            query.in(Notice::getId, request.ids());
        }
        List<Notice> notices = noticeMapper.selectList(query.orderByAsc(Notice::getId).last("limit 200"));
        if (notices.isEmpty()) {
            return Result.ok(Map.of("total", 0, "sent", 0, "skipped", 0, "failed", 0,
                    "message", "没有待发送的提醒"));
        }
        Map<Long, String> wecomOfStudent = deliveryService.wecomBindings(UserContext.orgId());

        int sent = 0;
        int skipped = 0;
        int failed = 0;
        int stale = 0;
        List<String> details = new ArrayList<>();
        for (Notice notice : notices) {
            // 课次已删除 / 学员已调班退班 / 该课次已请假的提醒一律不发送，直接置为失效
            String reason = reminderService.invalidReason(notice);
            if (reason != null) {
                reminderService.markStale(notice);
                stale++;
                details.add(notice.getTitle() + "：" + reason + "，已置为失效");
                continue;
            }
            NoticeDeliveryService.Outcome outcome =
                    deliveryService.deliver(notice, wecomOfStudent, UserContext.userId());
            switch (outcome.status()) {
                case NoticeDeliveryService.STATUS_SENT -> sent++;
                case NoticeDeliveryService.STATUS_FAILED -> {
                    failed++;
                    details.add(notice.getTitle() + "：" + firstFailure(outcome));
                }
                default -> {
                    skipped++;
                    details.add(notice.getTitle() + "：家长未绑定或渠道未配置，未发送");
                }
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", notices.size());
        result.put("sent", sent);
        result.put("skipped", skipped);
        result.put("failed", failed);
        result.put("stale", stale);
        result.put("details", details.size() > 20 ? details.subList(0, 20) : details);
        result.put("message", "已送达 " + sent + " 条（按模板消息 → 客服消息 → 短信逐级降级）"
                + (failed > 0 ? "，" + failed + " 条全部通道失败并已生成待办" : "")
                + (skipped > 0 ? "，" + skipped + " 条家长未绑定或渠道未配置被跳过" : "")
                + (stale > 0 ? "，" + stale + " 条提醒已失效未发送" : ""));
        return Result.ok(result);
    }

    /**
     * 全部通道失败时把第一个失败原因带回前端，方便直接看到为什么没送达
     */
    private String firstFailure(NoticeDeliveryService.Outcome outcome) {
        return outcome.attempts().stream()
                .filter(row -> NoticeDeliveryService.STATUS_FAILED.equals(row.get("status")))
                .map(row -> String.valueOf(row.get("reason")))
                .findFirst().orElse("发送失败");
    }

    /**
     * 家长打开提醒：回写点击回执，送达状态从已送达升级为已点击
     */
    @PostMapping("/parent/notices/{id}/click")
    public Result<Map<String, Object>> parentNoticeClick(@PathVariable Long id) {
        List<Long> bound = scopeService.visibleStudentIds();
        Notice notice = noticeMapper.selectById(id);
        if (notice == null || !Objects.equals(notice.getOrgId(), UserContext.orgId())
                || notice.getStudentId() == null || bound == null || !bound.contains(notice.getStudentId())) {
            throw new BizException("提醒不存在");
        }
        if (notice.getClickedAt() == null) {
            notice.setClickedAt(LocalDateTime.now());
            // 只有真正送达过的提醒才把回执升级为已点击，未送达的仅记录打开时间
            if ("SENT".equals(notice.getStatus())
                    && !"CLICKED".equals(notice.getDeliverStatus())) {
                notice.setDeliverStatus("CLICKED");
            }
            noticeMapper.updateById(notice);
        }
        return Result.ok(Map.of("id", notice.getId(), "clickedAt", notice.getClickedAt(),
                "deliverStatus", notice.getDeliverStatus() == null ? "" : notice.getDeliverStatus()));
    }

    /**
     * 家长端：我的提醒
     */
    @GetMapping("/parent/notices")
    public Result<List<Map<String, Object>>> parentNotices() {
        List<Long> bound = scopeService.visibleStudentIds();
        if (bound == null || bound.isEmpty()) {
            return Result.ok(List.of());
        }
        List<Notice> notices = noticeMapper.selectList(new LambdaQueryWrapper<Notice>()
                .eq(Notice::getOrgId, UserContext.orgId())
                .in(Notice::getStudentId, bound)
                .orderByDesc(Notice::getId).last("limit 30"));
        List<Map<String, Object>> items = new ArrayList<>();
        for (Notice notice : notices) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", notice.getId());
            item.put("type", notice.getType());
            item.put("typeLabel", typeLabel(notice.getType()));
            item.put("title", notice.getTitle());
            item.put("content", notice.getContent());
            item.put("status", notice.getStatus());
            item.put("createdAt", notice.getCreatedAt());
            items.add(item);
        }
        return Result.ok(items);
    }

    private Notice requireNotice(Long id) {
        if (scopeService.isParent() || scopeService.isSales()) {
            throw new BizException(403, "仅校长、老师或平台管理员可处理提醒");
        }
        Notice notice = noticeMapper.selectById(id);
        if (notice == null || !Objects.equals(notice.getOrgId(), UserContext.orgId())) {
            throw new BizException("提醒不存在");
        }
        // 老师只能处理自己班级学员的提醒
        if (notice.getStudentId() != null
                && !scopeService.canAccessStudent(studentMapper.selectById(notice.getStudentId()))) {
            throw new BizException(403, "该提醒不属于你负责的班级");
        }
        return notice;
    }

    private String typeLabel(String type) {
        return switch (type == null ? "" : type) {
            case "LESSON_REMIND" -> "上课提醒";
            case "LEAVE_RESULT" -> "请假结果";
            case "TRIAL_REMIND" -> "试听提醒";
            case "CONFLICT" -> "排课冲突";
            default -> "通知";
        };
    }
}
