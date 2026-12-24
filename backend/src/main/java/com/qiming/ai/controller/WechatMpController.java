package com.qiming.ai.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.Notice;
import com.qiming.ai.entity.Student;
import com.qiming.ai.entity.SysSmsLog;
import com.qiming.ai.entity.SysWechatMpConfig;
import com.qiming.ai.mapper.NoticeMapper;
import com.qiming.ai.mapper.StudentMapper;
import com.qiming.ai.mapper.SysSmsLogMapper;
import com.qiming.ai.service.SmsService;
import com.qiming.ai.service.WechatMpService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 家校触达：服务号模板消息配置、测试发送、发送日志，以及把提醒中心的上课提醒推到家长微信
 */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class WechatMpController {

    private final WechatMpService wechatMpService;
    private final SmsService smsService;
    private final SysSmsLogMapper smsLogMapper;
    private final NoticeMapper noticeMapper;
    private final StudentMapper studentMapper;
    private final ScopeService scopeService;
    private final com.qiming.ai.service.TodoService todoService;

    @GetMapping("/wechat-mp/config")
    public Result<Map<String, Object>> config() {
        requireManager("查看家校触达配置");
        return Result.ok(wechatMpService.view(UserContext.orgId()));
    }

    @PutMapping("/wechat-mp/config")
    public Result<Map<String, Object>> save(@RequestBody Map<String, Object> body) {
        requireManager("修改家校触达配置");
        return Result.ok(wechatMpService.save(UserContext.orgId(), body));
    }

    @PostMapping("/wechat-mp/test")
    public Result<Map<String, Object>> test() {
        requireManager("测试家校触达");
        return Result.ok(wechatMpService.test(UserContext.orgId()));
    }

    @GetMapping("/wechat-mp/logs")
    public Result<List<Map<String, Object>>> logs(@RequestParam(required = false) Integer limit) {
        requireManager("查看微信发送日志");
        return Result.ok(wechatMpService.logs(UserContext.orgId(), limit == null ? 50 : limit));
    }

    public record TestSmsRequest(String phone) {
    }

    /**
     * 短信触达测试：填手机号直接发一条，验证 AccessKey、签名与模板 CODE 是否正确
     */
    @PostMapping("/wechat-mp/test-sms")
    public Result<Map<String, Object>> testSms(@RequestBody(required = false) TestSmsRequest request) {
        requireManager("测试短信触达");
        String phone = request == null ? null : request.phone();
        if (phone == null || phone.isBlank()) {
            phone = wechatMpService.view(UserContext.orgId()).getOrDefault("testPhone", "").toString();
        }
        return Result.ok(smsService.test(UserContext.orgId(), phone));
    }

    @GetMapping("/wechat-mp/sms-logs")
    public Result<List<Map<String, Object>>> smsLogs(@RequestParam(required = false) Integer limit) {
        requireManager("查看短信发送日志");
        int size = Math.max(1, Math.min(limit == null ? 50 : limit, 200));
        return Result.ok(smsLogMapper.selectList(new LambdaQueryWrapper<SysSmsLog>()
                        .eq(SysSmsLog::getOrgId, UserContext.orgId())
                        .orderByDesc(SysSmsLog::getId)
                        .last("limit " + size))
                .stream().map(item -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("id", item.getId());
                    row.put("phone", item.getPhone());
                    row.put("title", item.getTitle());
                    row.put("status", item.getStatus());
                    row.put("error", item.getError());
                    row.put("createdAt", item.getCreatedAt());
                    return row;
                }).toList());
    }

    public record SendNoticeRequest(List<Long> ids) {
    }

    /**
     * 把提醒中心待发送的上课提醒推到家长服务号：
     * 家长没关注 / 没登记 openid 的会跳过并说明，不会影响其他家长
     */
    @PostMapping("/wechat-mp/send-notices")
    public Result<Map<String, Object>> sendNotices(@RequestBody(required = false) SendNoticeRequest request) {
        if (scopeService.isParent() || (!scopeService.hasMenu("/pc/wechat-mp") && !scopeService.isTeacher())) {
            throw new BizException(403, "当前角色未开通家校触达菜单权限，请联系校长在「系统设置 · 角色与权限」中开启");
        }
        SysWechatMpConfig config = wechatMpService.requireUsable(UserContext.orgId());
        if (config.getEnabled() == null || config.getEnabled() != 1) {
            throw new BizException("微信模板消息未启用，请先在「家校触达」里打开启用开关");
        }
        if (config.getLessonTemplateId() == null || config.getLessonTemplateId().isBlank()) {
            throw new BizException("请先填写上课提醒的模板 ID");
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
        List<Notice> notices = noticeMapper.selectList(query.orderByAsc(Notice::getId).last("limit 100"));
        if (notices.isEmpty()) {
            return Result.ok(Map.of("total", 0, "sent", 0, "skipped", 0, "failed", 0,
                    "message", "没有待发送的提醒，先到「上课提醒」页生成上课提醒"));
        }
        String token;
        try {
            token = wechatMpService.accessToken(config);
        } catch (BizException e) {
            throw new BizException(e.getMessage());
        }
        int sent = 0;
        int skipped = 0;
        int failed = 0;
        List<String> details = new ArrayList<>();
        for (Notice notice : notices) {
            Student student = notice.getStudentId() == null ? null : studentMapper.selectById(notice.getStudentId());
            if (student == null || student.getWechatOpenid() == null || student.getWechatOpenid().isBlank()) {
                skipped++;
                details.add(notice.getTitle() + "：家长还没有绑定服务号 openid，已跳过");
                continue;
            }
            try {
                wechatMpService.sendTemplate(config, student.getId(), student.getWechatOpenid(),
                        config.getLessonTemplateId(), notice.getTitle(), notice.getContent(), null, token);
                notice.setStatus("SENT");
                notice.setChannel("WECHAT_MP");
                notice.setDeliverError(null);
                notice.setSentAt(LocalDateTime.now());
                noticeMapper.updateById(notice);
                sent++;
            } catch (Exception e) {
                failed++;
                String failReason = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                // 外部渠道失败如实落到提醒上，并生成待办，避免提醒静默失败没人发现
                notice.setStatus("FAILED");
                notice.setChannel("WECHAT_MP");
                notice.setDeliverError(clip(failReason, 480));
                noticeMapper.updateById(notice);
                createSendFailedTodo(notice, "微信服务号", failReason);
                details.add(notice.getTitle() + "：" + failReason);
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", notices.size());
        result.put("sent", sent);
        result.put("skipped", skipped);
        result.put("failed", failed);
        result.put("details", details.size() > 20 ? details.subList(0, 20) : details);
        if (sent == 0 && skipped > 0 && failed == 0) {
            result.put("message", "家长还没有绑定服务号 openid，可先在学员档案里填写家长 openid");
        }
        return Result.ok(result);
    }

    /**
     * 微信发送失败：留下待办，老师能直接看到哪条提醒没送达
     */
    private void createSendFailedTodo(Notice notice, String channelName, String reason) {
        Student student = notice.getStudentId() == null ? null : studentMapper.selectById(notice.getStudentId());
        String name = student == null || student.getName() == null || student.getName().isBlank()
                ? "学员" : student.getName();
        todoService.createIfAbsent(notice.getOrgId(), student == null ? null : student.getCampusId(),
                "NOTICE_SEND_FAILED", "提醒发送失败：" + name,
                (notice.getTitle() == null ? "提醒" : notice.getTitle()) + " 通过" + channelName
                        + "发送失败：" + clip(reason, 200) + "，请改用站内提醒或人工联系家长。",
                "NOTICE", notice.getId(), UserContext.userId(), LocalDateTime.now().plusDays(1));
    }

    private static String clip(String value, int max) {
        String text = value == null ? "" : value;
        return text.length() <= max ? text : text.substring(0, max);
    }

    private void requireManager(String action) {
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin() && !scopeService.hasMenu("/pc/wechat-mp")) {
            throw new BizException(403, "仅校长、平台管理员或已开通家校触达菜单的角色可" + action);
        }
    }

    @SuppressWarnings("unused")
    private static boolean same(Long a, Long b) {
        return Objects.equals(a, b);
    }
}
