package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.CrmCommunication;
import com.qiming.ai.entity.Lead;
import com.qiming.ai.entity.Student;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.entity.WecomConversation;
import com.qiming.ai.entity.WecomMessage;
import com.qiming.ai.mapper.CrmCommunicationMapper;
import com.qiming.ai.mapper.LeadMapper;
import com.qiming.ai.mapper.StudentMapper;
import com.qiming.ai.mapper.SysUserMapper;
import com.qiming.ai.mapper.WecomConversationMapper;
import com.qiming.ai.mapper.WecomMessageMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 学员档案沟通记录：学员家长绑定企微客户后，把企微聊天沉淀成沟通记录，支持自动同步与手动补录
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class StudentCommunicationService {

    private static final int SYNC_LIMIT = 500;

    private final CrmCommunicationMapper communicationMapper;
    private final StudentMapper studentMapper;
    private final LeadMapper leadMapper;
    private final WecomMessageMapper messageMapper;
    private final WecomConversationMapper conversationMapper;
    private final SysUserMapper userMapper;
    private final ScopeService scopeService;

    public Map<String, Object> list(Long studentId) {
        Student student = requireStudent(studentId);
        List<Long> leadIds = linkedLeadIds(student);
        LambdaQueryWrapper<CrmCommunication> query = new LambdaQueryWrapper<CrmCommunication>()
                .eq(CrmCommunication::getOrgId, UserContext.orgId())
                .and(w -> {
                    w.eq(CrmCommunication::getStudentId, student.getId());
                    if (!leadIds.isEmpty()) {
                        w.or().in(CrmCommunication::getLeadId, leadIds);
                    }
                })
                .orderByAsc(CrmCommunication::getHappenedAt)
                .orderByAsc(CrmCommunication::getId)
                .last("limit 200");
        List<CrmCommunication> records = communicationMapper.selectList(query);
        Map<Long, SysUser> users = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getOrgId, UserContext.orgId())).stream()
                .collect(Collectors.toMap(SysUser::getId, Function.identity()));

        List<Map<String, Object>> items = new ArrayList<>();
        for (CrmCommunication record : records) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", record.getId());
            row.put("channel", record.getChannel());
            row.put("channelLabel", channelLabel(record.getChannel()));
            row.put("direction", record.getDirection());
            row.put("directionLabel", directionLabel(record.getDirection()));
            row.put("source", record.getSource());
            row.put("sourceLabel", sourceLabel(record.getSource()));
            row.put("msgType", record.getMsgType());
            row.put("content", record.getContent());
            row.put("senderName", record.getSenderName());
            row.put("happenedAt", record.getHappenedAt());
            SysUser creator = record.getCreatedBy() == null ? null : users.get(record.getCreatedBy());
            row.put("createdByName", creator == null ? "" : creator.getName());
            items.add(row);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", items);
        result.put("bound", notBlank(student.getWecomExternalUserId()));
        result.put("externalUserId", student.getWecomExternalUserId());
        result.put("nickname", nickname(student));
        result.put("chatCount", items.stream().filter(i -> "WECOM".equals(i.get("channel"))).count());
        return result;
    }

    /**
     * 从企微客服消息里同步聊天记录到学员沟通记录，按 msgid 去重
     */
    public Map<String, Object> sync(Long studentId) {
        Student student = requireStudent(studentId);
        if (!notBlank(student.getWecomExternalUserId())) {
            throw new BizException("该学员还没有关联家长企微微信，请先关联再同步聊天");
        }
        int added = syncMessages(student);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("added", added);
        result.put("nickname", nickname(student));
        return result;
    }

    /**
     * 手动补录学员沟通记录（电话、面谈等线下沟通）
     */
    public Map<String, Object> manual(Long studentId, Map<String, Object> body) {
        Student student = requireStudent(studentId);
        String content = text(body.get("content"));
        if (content.isBlank()) {
            throw new BizException("请填写沟通内容");
        }
        String channel = text(body.get("channel"));
        List<Long> leadIds = linkedLeadIds(student);
        CrmCommunication record = new CrmCommunication();
        record.setOrgId(student.getOrgId());
        record.setStudentId(student.getId());
        record.setLeadId(leadIds.isEmpty() ? 0L : leadIds.get(0));
        record.setChannel(channel.isBlank() ? "MANUAL" : channel);
        record.setDirection("NOTE");
        record.setSource("MANUAL");
        record.setMsgType("text");
        record.setContent(content.length() > 2000 ? content.substring(0, 2000) : content);
        record.setSenderName("我");
        record.setCreatedBy(UserContext.userId());
        record.setHappenedAt(parseTime(body.get("happenedAt")));
        record.setCreatedAt(LocalDateTime.now());
        communicationMapper.insert(record);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", record.getId());
        result.put("happenedAt", record.getHappenedAt());
        return result;
    }

    /**
     * 删除一条手动补录的学员沟通记录
     */
    public Map<String, Object> delete(Long studentId, Long commId) {
        Student student = requireStudent(studentId);
        CrmCommunication record = communicationMapper.selectById(commId);
        if (record == null || !Objects.equals(record.getOrgId(), student.getOrgId())
                || !Objects.equals(record.getStudentId(), student.getId())) {
            throw new BizException("沟通记录不存在");
        }
        communicationMapper.deleteById(commId);
        return Map.of("id", commId);
    }

    private int syncMessages(Student student) {
        String externalUserId = student.getWecomExternalUserId();
        List<WecomMessage> messages = messageMapper.selectList(new LambdaQueryWrapper<WecomMessage>()
                .eq(WecomMessage::getOrgId, student.getOrgId())
                .eq(WecomMessage::getExternalUserId, externalUserId)
                .orderByAsc(WecomMessage::getId)
                .last("limit " + SYNC_LIMIT));
        if (messages.isEmpty()) {
            return 0;
        }
        // 同一客户的历史聊天可能已由线索同步生成，以 org + msg_id 为准判重并补挂学员，避免触发唯一索引冲突
        Map<String, CrmCommunication> existing = new LinkedHashMap<>();
        communicationMapper.selectList(new LambdaQueryWrapper<CrmCommunication>()
                        .eq(CrmCommunication::getOrgId, student.getOrgId())
                        .eq(CrmCommunication::getExternalUserId, externalUserId)
                        .isNotNull(CrmCommunication::getMsgId))
                .forEach(row -> existing.put(row.getMsgId(), row));
        List<Long> leadIds = linkedLeadIds(student);
        Long leadId = leadIds.isEmpty() ? 0L : leadIds.get(0);
        String nickname = nickname(student);
        int added = 0;
        for (WecomMessage message : messages) {
            String msgId = message.getMsgId() == null || message.getMsgId().isBlank()
                    ? "wm-" + message.getId() : message.getMsgId();
            CrmCommunication existed = existing.get(msgId);
            if (existed != null) {
                boolean attachStudent = !Objects.equals(existed.getStudentId(), student.getId());
                boolean attachLead = existed.getLeadId() == null || existed.getLeadId() == 0L;
                if (attachStudent || (attachLead && leadId != 0L)) {
                    LambdaUpdateWrapper<CrmCommunication> update = new LambdaUpdateWrapper<CrmCommunication>()
                            .eq(CrmCommunication::getId, existed.getId());
                    if (attachStudent) {
                        update.set(CrmCommunication::getStudentId, student.getId());
                    }
                    if (attachLead && leadId != 0L) {
                        update.set(CrmCommunication::getLeadId, leadId);
                    }
                    communicationMapper.update(null, update);
                }
                continue;
            }
            CrmCommunication record = new CrmCommunication();
            record.setOrgId(student.getOrgId());
            record.setLeadId(leadId);
            record.setStudentId(student.getId());
            record.setChannel("WECOM");
            record.setDirection("IN".equals(message.getDirection()) ? "IN" : "OUT");
            record.setSource("CHAT_SYNC");
            record.setMsgType(message.getMsgType());
            record.setContent(contentOf(message));
            record.setExternalUserId(message.getExternalUserId());
            record.setOpenKfId(message.getOpenKfId());
            record.setMsgId(msgId);
            record.setSenderName("IN".equals(message.getDirection()) ? nickname : "我");
            record.setHappenedAt(message.getSendTime() == null ? message.getCreatedAt() : message.getSendTime());
            record.setCreatedAt(LocalDateTime.now());
            communicationMapper.insert(record);
            existing.put(msgId, record);
            added++;
        }
        return added;
    }

    private List<Long> linkedLeadIds(Student student) {
        List<Lead> leads = leadMapper.selectList(new LambdaQueryWrapper<Lead>()
                .eq(Lead::getOrgId, UserContext.orgId())
                .eq(Lead::getDeleted, 0)
                .eq(Lead::getStudentId, student.getId()));
        return leads.stream().map(Lead::getId).toList();
    }

    private Student requireStudent(Long id) {
        Student student = studentMapper.selectById(id);
        if (student == null || !Objects.equals(student.getOrgId(), UserContext.orgId())) {
            throw new BizException("学员不存在");
        }
        if (!scopeService.canAccessStudent(student)) {
            throw new BizException(403, "该学员不在你负责的班级");
        }
        return student;
    }

    private String nickname(Student student) {
        String externalUserId = student.getWecomExternalUserId();
        if (!notBlank(externalUserId)) {
            return "";
        }
        WecomConversation conversation = conversationMapper.selectOne(
                new LambdaQueryWrapper<WecomConversation>()
                        .eq(WecomConversation::getOrgId, student.getOrgId())
                        .eq(WecomConversation::getExternalUserId, externalUserId)
                        .last("limit 1"));
        return conversation == null || conversation.getNickname() == null
                || conversation.getNickname().isBlank()
                ? "微信客户 " + tail(externalUserId) : conversation.getNickname();
    }

    private String contentOf(WecomMessage message) {
        if (message.getContent() != null && !message.getContent().isBlank()) {
            return message.getContent();
        }
        String type = message.getMsgType() == null ? "text" : message.getMsgType();
        return switch (type) {
            case "image" -> "[图片]";
            case "voice" -> "[语音]";
            case "video" -> "[视频]";
            case "file" -> "[文件]";
            case "link" -> "[链接]";
            default -> "[消息]";
        };
    }

    private String channelLabel(String channel) {
        if (channel == null) {
            return "其他";
        }
        return switch (channel) {
            case "WECOM" -> "企业微信";
            case "MANUAL" -> "手动记录";
            case "PHONE" -> "电话";
            case "VISIT" -> "到店面谈";
            default -> "其他";
        };
    }

    private String directionLabel(String direction) {
        if (direction == null) {
            return "记录";
        }
        return switch (direction) {
            case "IN" -> "家长";
            case "OUT" -> "我方";
            default -> "备注";
        };
    }

    private String sourceLabel(String source) {
        if (source == null) {
            return "手动";
        }
        return switch (source) {
            case "CHAT_SYNC" -> "聊天同步";
            case "AI_SEND" -> "AI 回复";
            default -> "手动";
        };
    }

    private LocalDateTime parseTime(Object raw) {
        if (raw == null || String.valueOf(raw).isBlank()) {
            return LocalDateTime.now();
        }
        try {
            return LocalDateTime.parse(String.valueOf(raw).replace(" ", "T"));
        } catch (Exception e) {
            return LocalDateTime.now();
        }
    }

    private String tail(String value) {
        if (value == null) {
            return "";
        }
        return value.length() <= 6 ? value : value.substring(value.length() - 6);
    }

    private boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    private String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }
}
