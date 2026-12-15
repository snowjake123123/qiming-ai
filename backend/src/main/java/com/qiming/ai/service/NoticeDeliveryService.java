package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qiming.ai.entity.Lead;
import com.qiming.ai.entity.Notice;
import com.qiming.ai.entity.Student;
import com.qiming.ai.entity.SysWechatMpConfig;
import com.qiming.ai.entity.WecomMessage;
import com.qiming.ai.mapper.LeadMapper;
import com.qiming.ai.mapper.NoticeMapper;
import com.qiming.ai.mapper.StudentMapper;
import com.qiming.ai.wecom.WecomService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 提醒触达降级链：微信模板消息 → 企微客服消息 → 短信，逐级尝试。
 * 某个通道未配置、家长未绑定或发送失败，都把原因记进通道尝试链再切下一个；
 * 全部通道都失败才判定整体失败并落失败待办，避免提醒静默失败没人发现。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class NoticeDeliveryService {

    public static final String CHANNEL_WECHAT_MP = "WECHAT_MP";
    public static final String CHANNEL_WECOM = "WECOM";
    public static final String CHANNEL_SMS = "SMS";

    public static final String STATUS_SENT = "SENT";
    public static final String STATUS_FAILED = "FAILED";
    /** 本次没有任何通道真正尝试发送（未配置 / 家长未绑定），不算发送失败 */
    public static final String STATUS_SKIPPED = "SKIPPED";

    /** 提醒发送失败待办类型，沿用已有类型，不新增待办种类 */
    public static final String TODO_TYPE = "NOTICE_SEND_FAILED";

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final int REASON_MAX = 140;
    private static final int TRACE_MAX = 1400;

    private final NoticeMapper noticeMapper;
    private final StudentMapper studentMapper;
    private final LeadMapper leadMapper;
    private final WechatMpService wechatMpService;
    private final SmsService smsService;
    private final WecomService wecomService;
    private final TodoService todoService;
    private final ObjectMapper objectMapper;

    /**
     * @param status   SENT 已送达 / FAILED 全部通道失败 / SKIPPED 没有可用通道
     * @param channel  最终送达的通道
     * @param attempts 通道尝试链
     */
    public record Outcome(String status, String channel, List<Map<String, Object>> attempts) {
    }

    /**
     * 家长企微绑定：家长端自助绑定与学员档案关联都写 edu_student.wecom_external_user_id，
     * 一次批量查好避免逐条查库；线索上的 external_user_id 只作为早期数据的兜底，不覆盖档案绑定
     */
    public Map<Long, String> wecomBindings(Long orgId) {
        Map<Long, String> bindings = new LinkedHashMap<>();
        if (orgId == null) {
            return bindings;
        }
        for (Student student : studentMapper.selectList(new LambdaQueryWrapper<Student>()
                .eq(Student::getOrgId, orgId)
                .isNotNull(Student::getWecomExternalUserId)
                .ne(Student::getWecomExternalUserId, ""))) {
            bindings.putIfAbsent(student.getId(), student.getWecomExternalUserId());
        }
        for (Lead lead : leadMapper.selectList(new LambdaQueryWrapper<Lead>()
                .eq(Lead::getOrgId, orgId)
                .isNotNull(Lead::getStudentId)
                .isNotNull(Lead::getExternalUserId))) {
            if (lead.getExternalUserId() != null && !lead.getExternalUserId().isBlank()
                    && !bindings.containsKey(lead.getStudentId())) {
                bindings.put(lead.getStudentId(), lead.getExternalUserId());
            }
        }
        return bindings;
    }

    /**
     * 按「模板消息 → 客服消息 → 短信」发送一条提醒，并把结果与整条尝试链回写到提醒上
     */
    public Outcome deliver(Notice notice, Map<Long, String> wecomBindings, Long operatorId) {
        if (notice == null || notice.getId() == null) {
            return new Outcome(STATUS_SKIPPED, null, List.of());
        }
        Student student = notice.getStudentId() == null ? null : studentMapper.selectById(notice.getStudentId());
        List<Map<String, Object>> attempts = new ArrayList<>();
        String[] msgId = {null};

        String channel = attemptTemplate(notice, student, attempts);
        if (channel == null) {
            channel = attemptWecom(notice, wecomBindings, attempts, msgId);
        }
        if (channel == null) {
            channel = attemptSms(notice, student, attempts);
        }

        notice.setChannelTrace(trace(attempts));
        LocalDateTime now = LocalDateTime.now();
        if (channel != null) {
            notice.setStatus("SENT");
            notice.setChannel(channel);
            notice.setDeliverStatus(STATUS_SENT);
            notice.setSentAt(now);
            notice.setDeliveredAt(now);
            notice.setExternalMsgId(msgId[0]);
            persistDelivered(notice);
            // 之前失败留下的待办，这次送达了就关掉，避免老师继续看到过期提醒
            todoService.closePendingByRef(notice.getOrgId(), TODO_TYPE, "NOTICE", notice.getId(), operatorId);
            return new Outcome(STATUS_SENT, channel, attempts);
        }

        boolean anyFailed = attempts.stream().anyMatch(row -> STATUS_FAILED.equals(row.get("status")));
        if (anyFailed) {
            String summary = summary(attempts);
            notice.setStatus("FAILED");
            notice.setDeliverStatus(STATUS_FAILED);
            notice.setDeliverError(clip(summary, 480));
            persistFailed(notice);
            createFailedTodo(notice, student, summary, operatorId);
            return new Outcome(STATUS_FAILED, null, attempts);
        }
        // 所有通道都没配置或家长没绑定：只记尝试链，保持原有状态与失败原因，老师可复制文案人工发送
        persistTrace(notice);
        return new Outcome(STATUS_SKIPPED, null, attempts);
    }

    /**
     * 第一步：微信服务号模板消息，家长需绑定 openid 且配置了模板 ID
     */
    private String attemptTemplate(Notice notice, Student student, List<Map<String, Object>> attempts) {
        SysWechatMpConfig config = wechatMpService.config(notice.getOrgId());
        if (config == null || config.getEnabled() == null || config.getEnabled() != 1
                || !notBlank(config.getAppId()) || !notBlank(config.getAppSecret())) {
            attempts.add(attempt(CHANNEL_WECHAT_MP, STATUS_SKIPPED, "未配置或未启用微信服务号", null));
            return null;
        }
        String templateId = firstNotBlank(config.getLessonTemplateId(), config.getFeedbackTemplateId(),
                config.getSurveyTemplateId());
        if (!notBlank(templateId)) {
            attempts.add(attempt(CHANNEL_WECHAT_MP, STATUS_SKIPPED, "未配置提醒模板 ID", null));
            return null;
        }
        String openid = student == null ? null : student.getWechatOpenid();
        if (!notBlank(openid)) {
            attempts.add(attempt(CHANNEL_WECHAT_MP, STATUS_SKIPPED, "家长未绑定服务号 openid", null));
            return null;
        }
        try {
            String token = wechatMpService.accessToken(config);
            wechatMpService.sendTemplate(config, student.getId(), openid, templateId,
                    notice.getTitle(), notice.getContent(), null, token);
            attempts.add(attempt(CHANNEL_WECHAT_MP, STATUS_SENT, null, null));
            return CHANNEL_WECHAT_MP;
        } catch (Exception e) {
            attempts.add(attempt(CHANNEL_WECHAT_MP, STATUS_FAILED, message(e), null));
            return null;
        }
    }

    /**
     * 第二步：企微客服消息，家长需通过线索绑定家长微信（external_user_id）
     */
    private String attemptWecom(Notice notice, Map<Long, String> wecomBindings,
                                List<Map<String, Object>> attempts, String[] msgId) {
        if (!wecomService.chatReady(notice.getOrgId())) {
            attempts.add(attempt(CHANNEL_WECOM, STATUS_SKIPPED, "未配置企业微信客服", null));
            return null;
        }
        String externalUserId = notice.getStudentId() == null || wecomBindings == null
                ? null : wecomBindings.get(notice.getStudentId());
        if (!notBlank(externalUserId)) {
            attempts.add(attempt(CHANNEL_WECOM, STATUS_SKIPPED, "家长未绑定企微微信", null));
            return null;
        }
        try {
            WecomMessage message = wecomService.send(notice.getOrgId(), externalUserId, notice.getContent(), null);
            msgId[0] = message == null ? null : message.getMsgId();
            attempts.add(attempt(CHANNEL_WECOM, STATUS_SENT, null, msgId[0]));
            return CHANNEL_WECOM;
        } catch (Exception e) {
            attempts.add(attempt(CHANNEL_WECOM, STATUS_FAILED, message(e), null));
            return null;
        }
    }

    /**
     * 第三步：短信兜底，需要开启短信并配齐 AccessKey / 签名 / 模板，家长手机号合法
     */
    private String attemptSms(Notice notice, Student student, List<Map<String, Object>> attempts) {
        SysWechatMpConfig config = wechatMpService.config(notice.getOrgId());
        if (config == null || config.getSmsEnabled() == null || config.getSmsEnabled() != 1) {
            attempts.add(attempt(CHANNEL_SMS, STATUS_SKIPPED, "短信触达未启用", null));
            return null;
        }
        if (!notBlank(config.getSmsAccessKey()) || !notBlank(config.getSmsAccessSecret())
                || !notBlank(config.getSmsSignName()) || !notBlank(config.getSmsTemplateCode())) {
            attempts.add(attempt(CHANNEL_SMS, STATUS_SKIPPED, "短信 AccessKey / 签名 / 模板未配置完整", null));
            return null;
        }
        String phone = student == null ? null : student.getParentPhone();
        if (phone == null || !phone.matches("^1\\d{10}$")) {
            attempts.add(attempt(CHANNEL_SMS, STATUS_SKIPPED, "家长手机号缺失或格式不正确", null));
            return null;
        }
        try {
            boolean sent = smsService.notifyParent(notice.getOrgId(), student.getId(), phone,
                    notice.getTitle(), notice.getContent(), false);
            if (sent) {
                attempts.add(attempt(CHANNEL_SMS, STATUS_SENT, null, null));
                return CHANNEL_SMS;
            }
            attempts.add(attempt(CHANNEL_SMS, STATUS_FAILED, "短信服务返回失败，请查看短信发送日志", null));
        } catch (Exception e) {
            attempts.add(attempt(CHANNEL_SMS, STATUS_FAILED, message(e), null));
        }
        return null;
    }

    /**
     * 全部通道失败：沿用已有的「提醒发送失败」待办，一条提醒只留一条待办
     */
    private void createFailedTodo(Notice notice, Student student, String reason, Long operatorId) {
        String name = student == null || !notBlank(student.getName()) ? "学员" : student.getName();
        String title = notice.getTitle() == null ? "提醒" : notice.getTitle();
        todoService.createIfAbsent(notice.getOrgId(), student == null ? null : student.getCampusId(),
                TODO_TYPE, "提醒发送失败：" + name,
                title + " 所有触达通道均未送达：" + clip(reason, 200) + "，请改用站内提醒或人工联系家长。",
                "NOTICE", notice.getId(), operatorId, LocalDateTime.now().plusDays(1));
    }

    /**
     * 送达回写：显式 set 失败原因为 null，避免上一次的失败原因留在提醒上
     */
    private void persistDelivered(Notice notice) {
        try {
            noticeMapper.update(null, new LambdaUpdateWrapper<Notice>()
                    .eq(Notice::getId, notice.getId())
                    .set(Notice::getStatus, "SENT")
                    .set(Notice::getChannel, notice.getChannel())
                    .set(Notice::getDeliverStatus, STATUS_SENT)
                    .set(Notice::getDeliverError, null)
                    .set(Notice::getSentAt, notice.getSentAt())
                    .set(Notice::getDeliveredAt, notice.getDeliveredAt())
                    .set(Notice::getExternalMsgId, notice.getExternalMsgId())
                    .set(Notice::getChannelTrace, notice.getChannelTrace()));
        } catch (Exception e) {
            log.warn("notice delivered status update failed id={}, reason={}", notice.getId(), e.getMessage());
        }
    }

    private void persistFailed(Notice notice) {
        try {
            noticeMapper.update(null, new LambdaUpdateWrapper<Notice>()
                    .eq(Notice::getId, notice.getId())
                    .set(Notice::getStatus, "FAILED")
                    // 没有送达就不写最终通道，前端显示「未发送」，具体尝试过程看通道明细
                    .set(Notice::getChannel, null)
                    .set(Notice::getDeliverStatus, STATUS_FAILED)
                    .set(Notice::getDeliverError, notice.getDeliverError())
                    .set(Notice::getChannelTrace, notice.getChannelTrace()));
        } catch (Exception e) {
            log.warn("notice failed status update failed id={}, reason={}", notice.getId(), e.getMessage());
        }
    }

    private void persistTrace(Notice notice) {
        try {
            noticeMapper.update(null, new LambdaUpdateWrapper<Notice>()
                    .eq(Notice::getId, notice.getId())
                    .set(Notice::getChannelTrace, notice.getChannelTrace()));
        } catch (Exception e) {
            log.warn("notice channel trace update failed id={}, reason={}", notice.getId(), e.getMessage());
        }
    }

    private Map<String, Object> attempt(String channel, String status, String reason, String messageId) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("channel", channel);
        row.put("channelName", channelLabel(channel));
        row.put("status", status);
        row.put("reason", reason == null ? "" : clip(reason, REASON_MAX));
        row.put("messageId", messageId == null ? "" : messageId);
        row.put("at", LocalDateTime.now().format(TIME));
        return row;
    }

    private String summary(List<Map<String, Object>> attempts) {
        List<String> parts = new ArrayList<>();
        for (Map<String, Object> row : attempts) {
            String reason = String.valueOf(row.getOrDefault("reason", ""));
            parts.add(row.get("channelName") + "：" + (reason.isBlank()
                    ? statusLabel(String.valueOf(row.get("status"))) : reason));
        }
        return String.join("；", parts);
    }

    private String trace(List<Map<String, Object>> attempts) {
        try {
            String json = objectMapper.writeValueAsString(attempts);
            return json.length() <= TRACE_MAX ? json : json.substring(0, TRACE_MAX);
        } catch (Exception e) {
            log.warn("notice channel trace serialize failed: {}", e.getMessage());
            return null;
        }
    }

    /**
     * 列表 / 详情页解析通道尝试链，历史数据没有链时返回空列表
     */
    public List<Map<String, Object>> parseTrace(String trace) {
        if (trace == null || trace.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(trace, new TypeReference<List<Map<String, Object>>>() {
            });
        } catch (Exception e) {
            return List.of();
        }
    }

    public static String channelLabel(String channel) {
        return switch (channel == null ? "" : channel) {
            case CHANNEL_WECHAT_MP -> "微信模板消息";
            case CHANNEL_WECOM -> "企微客服消息";
            case CHANNEL_SMS -> "短信";
            case "INAPP" -> "站内提醒";
            default -> "未发送";
        };
    }

    public static String statusLabel(String status) {
        return switch (status == null ? "" : status) {
            case STATUS_SENT -> "已送达";
            case STATUS_FAILED -> "发送失败";
            case "DELIVERED" -> "已送达";
            case "CLICKED" -> "已点击";
            default -> "未发送";
        };
    }

    private static String message(Exception e) {
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    }

    private static String clip(String value, int max) {
        String text = value == null ? "" : value;
        return text.length() <= max ? text : text.substring(0, max);
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    private static String firstNotBlank(String... values) {
        for (String value : values) {
            if (notBlank(value)) {
                return value;
            }
        }
        return "";
    }
}
