package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.qiming.ai.ai.AiService;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.CrmCommunication;
import com.qiming.ai.entity.Lead;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.entity.WecomConversation;
import com.qiming.ai.entity.WecomMessage;
import com.qiming.ai.mapper.CrmCommunicationMapper;
import com.qiming.ai.mapper.LeadMapper;
import com.qiming.ai.mapper.SysUserMapper;
import com.qiming.ai.mapper.WecomConversationMapper;
import com.qiming.ai.mapper.WecomMessageMapper;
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
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 线索沟通记录：企微聊天同步、微信客户绑定、沟通记录沉淀、AI 回复建议与一键发送
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LeadCommunicationService {

    private static final int SYNC_LIMIT = 500;
    private static final int SUGGEST_LIMIT = 20;

    private final CrmCommunicationMapper communicationMapper;
    private final LeadMapper leadMapper;
    private final WecomMessageMapper messageMapper;
    private final WecomConversationMapper conversationMapper;
    private final SysUserMapper userMapper;
    private final ScopeService scopeService;
    private final WecomService wecomService;
    private final AiService aiService;

    public Map<String, Object> list(Long leadId) {
        Lead lead = requireLead(leadId);
        List<CrmCommunication> records = communicationMapper.selectList(new LambdaQueryWrapper<CrmCommunication>()
                .eq(CrmCommunication::getOrgId, UserContext.orgId())
                .eq(CrmCommunication::getLeadId, lead.getId())
                .orderByAsc(CrmCommunication::getHappenedAt)
                .orderByAsc(CrmCommunication::getId)
                .last("limit 200"));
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
        result.put("bound", lead.getExternalUserId() != null && !lead.getExternalUserId().isBlank());
        result.put("externalUserId", lead.getExternalUserId());
        result.put("nickname", nickname(lead));
        result.put("chatCount", items.stream().filter(i -> "WECOM".equals(i.get("channel"))).count());
        return result;
    }

    /**
     * 从企微客服消息里同步聊天记录，按 msgid 去重后沉淀成跟进记录
     */
    public Map<String, Object> sync(Long leadId) {
        Lead lead = requireLead(leadId);
        if (lead.getExternalUserId() == null || lead.getExternalUserId().isBlank()) {
            throw new BizException("该线索还没有绑定微信客户，请先绑定再同步聊天");
        }
        int added = syncMessages(lead);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("added", added);
        result.put("nickname", nickname(lead));
        return result;
    }

    /**
     * 手动补录沟通记录（电话、面谈、微信语音等线下沟通）
     */
    public Map<String, Object> manual(Long leadId, Map<String, Object> body) {
        Lead lead = requireLead(leadId);
        String content = text(body.get("content"));
        if (content.isBlank()) {
            throw new BizException("请填写沟通内容");
        }
        String channel = text(body.get("channel"));
        CrmCommunication record = new CrmCommunication();
        record.setOrgId(lead.getOrgId());
        record.setLeadId(lead.getId());
        record.setStudentId(lead.getStudentId());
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
        touchLead(lead);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", record.getId());
        result.put("happenedAt", record.getHappenedAt());
        return result;
    }

    /**
     * 删除一条手动补录 / AI 发送的沟通记录
     */
    public Map<String, Object> delete(Long leadId, Long commId) {
        Lead lead = requireLead(leadId);
        CrmCommunication record = communicationMapper.selectById(commId);
        if (record == null || !Objects.equals(record.getLeadId(), lead.getId())
                || !Objects.equals(record.getOrgId(), lead.getOrgId())) {
            throw new BizException("沟通记录不存在");
        }
        communicationMapper.deleteById(commId);
        return Map.of("id", commId);
    }

    /**
     * 绑定线索与企微微信客户：一个微信客户只能绑定一条线索
     */
    public Map<String, Object> bind(Long leadId, String externalUserId) {
        Lead lead = requireLead(leadId);
        if (externalUserId == null || externalUserId.isBlank()) {
            throw new BizException("请选择要绑定的微信客户");
        }
        WecomConversation conversation = conversationMapper.selectOne(new LambdaQueryWrapper<WecomConversation>()
                .eq(WecomConversation::getOrgId, UserContext.orgId())
                .eq(WecomConversation::getExternalUserId, externalUserId)
                .last("limit 1"));
        if (conversation == null) {
            throw new BizException("该微信客户不存在，请先在微信客服会话里同步消息");
        }
        Lead other = leadMapper.selectOne(new LambdaQueryWrapper<Lead>()
                .eq(Lead::getOrgId, UserContext.orgId())
                .eq(Lead::getDeleted, 0)
                .eq(Lead::getExternalUserId, externalUserId)
                .ne(Lead::getId, lead.getId())
                .last("limit 1"));
        if (other != null) {
            throw new BizException("该微信客户已绑定线索「" + safeName(other) + "」，请先解绑");
        }
        lead.setExternalUserId(externalUserId);
        lead.setUpdatedAt(LocalDateTime.now());
        leadMapper.updateById(lead);
        int added = syncMessages(lead);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("externalUserId", externalUserId);
        result.put("nickname", nickname(lead));
        result.put("added", added);
        return result;
    }

    public Map<String, Object> unbind(Long leadId) {
        Lead lead = requireLead(leadId);
        // updateById 会忽略 null 字段，解绑必须显式 set 成 null
        leadMapper.update(null, new LambdaUpdateWrapper<Lead>()
                .eq(Lead::getId, lead.getId())
                .set(Lead::getExternalUserId, null)
                .set(Lead::getUpdatedAt, LocalDateTime.now()));
        return Map.of("externalUserId", "");
    }

    /**
     * 还没有绑定微信客户的线索，供聊天窗口里做关联选择
     */
    public List<Map<String, Object>> unboundLeads(String keyword) {
        String key = keyword == null ? "" : keyword.trim();
        LambdaQueryWrapper<Lead> query = new LambdaQueryWrapper<Lead>()
                .eq(Lead::getOrgId, UserContext.orgId())
                .eq(Lead::getDeleted, 0)
                .and(w -> w.isNull(Lead::getExternalUserId).or().eq(Lead::getExternalUserId, ""))
                .ne(Lead::getStage, "LOST")
                .orderByDesc(Lead::getCreatedAt)
                .last("limit 50");
        Long owner = scopeService.leadOwnerFilter();
        if (owner != null) {
            query.eq(Lead::getOwnerId, owner);
        }
        List<Lead> leads = leadMapper.selectList(query);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Lead lead : leads) {
            String name = safeName(lead);
            String parent = lead.getParentName() == null ? "" : lead.getParentName();
            String phone = lead.getPhone() == null ? "" : lead.getPhone();
            if (!key.isEmpty() && !name.contains(key) && !parent.contains(key) && !phone.contains(key)) {
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", lead.getId());
            row.put("childName", name);
            row.put("parentName", parent);
            row.put("phone", phone);
            row.put("stage", lead.getStage());
            row.put("stageLabel", stageLabel(lead.getStage()));
            row.put("intentLevel", lead.getIntentLevel());
            row.put("intentScore", lead.getIntentScore());
            row.put("createdAt", lead.getCreatedAt());
            rows.add(row);
        }
        return rows;
    }

    /**
     * 可绑定的微信客户：企微会话列表，标注是否已被线索占用
     */
    public List<Map<String, Object>> candidates(String keyword) {
        String key = keyword == null ? "" : keyword.trim();
        List<WecomConversation> conversations = conversationMapper.selectList(
                new LambdaQueryWrapper<WecomConversation>()
                        .eq(WecomConversation::getOrgId, UserContext.orgId())
                        .isNotNull(WecomConversation::getExternalUserId)
                        .ne(WecomConversation::getExternalUserId, "")
                        .orderByDesc(WecomConversation::getLastMessageTime)
                        .last("limit 100"));
        Map<String, Lead> bound = leadMapper.selectList(new LambdaQueryWrapper<Lead>()
                        .eq(Lead::getOrgId, UserContext.orgId())
                        .eq(Lead::getDeleted, 0)
                        .isNotNull(Lead::getExternalUserId)
                        .ne(Lead::getExternalUserId, "")).stream()
                .collect(Collectors.toMap(Lead::getExternalUserId, Function.identity(), (a, b) -> a));
        Set<String> seen = new LinkedHashSet<>();
        List<Map<String, Object>> rows = new ArrayList<>();
        for (WecomConversation conversation : conversations) {
            String externalUserId = conversation.getExternalUserId();
            if (externalUserId == null || externalUserId.isBlank() || !seen.add(externalUserId)) {
                continue;
            }
            String name = conversation.getNickname() == null || conversation.getNickname().isBlank()
                    ? "微信客户 " + tail(externalUserId) : conversation.getNickname();
            Lead owner = bound.get(externalUserId);
            if (!key.isEmpty() && !name.contains(key) && !externalUserId.contains(key)
                    && (owner == null || !safeName(owner).contains(key))) {
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("externalUserId", externalUserId);
            row.put("nickname", name);
            row.put("lastMessage", conversation.getLastMessage());
            row.put("lastMessageTime", conversation.getLastMessageTime());
            row.put("leadId", owner == null ? null : owner.getId());
            row.put("leadName", owner == null ? "" : safeName(owner));
            rows.add(row);
        }
        return rows;
    }

    /**
     * AI 回复建议：基于最近沟通记录生成可直接发送给家长的话术
     */
    public Map<String, Object> suggestion(Long leadId) {
        Lead lead = requireLead(leadId);
        List<CrmCommunication> records = recent(lead.getId(), SUGGEST_LIMIT);
        if (records.isEmpty()) {
            throw new BizException("还没有沟通记录，请先同步企微聊天或补录一条");
        }
        List<String> lines = new ArrayList<>();
        for (CrmCommunication record : records) {
            String who = "IN".equals(record.getDirection()) ? "家长"
                    : "OUT".equals(record.getDirection()) ? "我方" : "跟进";
            lines.add(who + "：" + record.getContent());
        }
        return aiService.replySuggestion(lead, lines);
    }

    /**
     * 一键把回复发回企微，并把这次发送留痕到沟通记录
     */
    public Map<String, Object> sendReply(Long leadId, String content, String openKfId) {
        Lead lead = requireLead(leadId);
        String text = content == null ? "" : content.trim();
        if (text.isEmpty()) {
            throw new BizException("回复内容不能为空");
        }
        if (lead.getExternalUserId() == null || lead.getExternalUserId().isBlank()) {
            throw new BizException("该线索还没有绑定微信客户，无法发送");
        }
        WecomMessage sent = wecomService.send(lead.getOrgId(), lead.getExternalUserId(), text, openKfId);
        CrmCommunication record = new CrmCommunication();
        record.setOrgId(lead.getOrgId());
        record.setLeadId(lead.getId());
        record.setStudentId(lead.getStudentId());
        record.setChannel("WECOM");
        record.setDirection("OUT");
        record.setSource("AI_SEND");
        record.setMsgType("text");
        record.setContent(text);
        record.setExternalUserId(lead.getExternalUserId());
        record.setOpenKfId(sent.getOpenKfId());
        record.setMsgId(sent.getMsgId());
        record.setSenderName("我");
        record.setCreatedBy(UserContext.userId());
        record.setHappenedAt(sent.getSendTime() == null ? LocalDateTime.now() : sent.getSendTime());
        record.setCreatedAt(LocalDateTime.now());
        try {
            communicationMapper.insert(record);
        } catch (Exception e) {
            log.warn("communication record duplicated for msg {}: {}", sent.getMsgId(), e.getMessage());
        }
        touchLead(lead);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("msgId", sent.getMsgId());
        result.put("sentAt", record.getHappenedAt());
        return result;
    }

    private int syncMessages(Lead lead) {
        List<WecomMessage> messages = messageMapper.selectList(new LambdaQueryWrapper<WecomMessage>()
                .eq(WecomMessage::getOrgId, lead.getOrgId())
                .eq(WecomMessage::getExternalUserId, lead.getExternalUserId())
                .orderByAsc(WecomMessage::getId)
                .last("limit " + SYNC_LIMIT));
        if (messages.isEmpty()) {
            return 0;
        }
        // 以 org + msg_id 判重：学员档案的自动同步可能先把同一客户聊天沉淀为学员记录，
        // 线索同步时复用并补挂 lead_id，避免触发 uk_comm_msg 唯一索引冲突
        Map<String, CrmCommunication> existing = new LinkedHashMap<>();
        communicationMapper.selectList(new LambdaQueryWrapper<CrmCommunication>()
                        .eq(CrmCommunication::getOrgId, lead.getOrgId())
                        .eq(CrmCommunication::getExternalUserId, lead.getExternalUserId())
                        .isNotNull(CrmCommunication::getMsgId))
                .forEach(row -> existing.put(row.getMsgId(), row));
        String nickname = nickname(lead);
        int added = 0;
        for (WecomMessage message : messages) {
            String msgId = message.getMsgId() == null || message.getMsgId().isBlank()
                    ? "wm-" + message.getId() : message.getMsgId();
            CrmCommunication existed = existing.get(msgId);
            if (existed != null) {
                boolean attachLead = existed.getLeadId() == null || existed.getLeadId() == 0L;
                boolean attachStudent = lead.getStudentId() != null
                        && !Objects.equals(existed.getStudentId(), lead.getStudentId());
                if (attachLead || attachStudent) {
                    LambdaUpdateWrapper<CrmCommunication> update = new LambdaUpdateWrapper<CrmCommunication>()
                            .eq(CrmCommunication::getId, existed.getId());
                    if (attachLead) {
                        update.set(CrmCommunication::getLeadId, lead.getId());
                    }
                    if (attachStudent) {
                        update.set(CrmCommunication::getStudentId, lead.getStudentId());
                    }
                    communicationMapper.update(null, update);
                }
                continue;
            }
            CrmCommunication record = new CrmCommunication();
            record.setOrgId(lead.getOrgId());
            record.setLeadId(lead.getId());
            record.setStudentId(lead.getStudentId());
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
        if (added > 0) {
            touchLead(lead);
        }
        return added;
    }

    private List<CrmCommunication> recent(Long leadId, int limit) {
        List<CrmCommunication> desc = communicationMapper.selectList(new LambdaQueryWrapper<CrmCommunication>()
                .eq(CrmCommunication::getOrgId, UserContext.orgId())
                .eq(CrmCommunication::getLeadId, leadId)
                .orderByDesc(CrmCommunication::getHappenedAt)
                .orderByDesc(CrmCommunication::getId)
                .last("limit " + limit));
        List<CrmCommunication> asc = new ArrayList<>(desc);
        java.util.Collections.reverse(asc);
        return asc;
    }

    private Lead requireLead(Long id) {
        Lead lead = leadMapper.selectById(id);
        if (lead == null || !Objects.equals(lead.getOrgId(), UserContext.orgId())
                || Integer.valueOf(1).equals(lead.getDeleted())) {
            throw new BizException("线索不存在");
        }
        Long owner = scopeService.leadOwnerFilter();
        if (owner != null && lead.getOwnerId() != null && !Objects.equals(lead.getOwnerId(), owner)) {
            throw new BizException(403, "该线索由其他顾问负责");
        }
        return lead;
    }

    private String nickname(Lead lead) {
        if (lead.getExternalUserId() == null || lead.getExternalUserId().isBlank()) {
            return "";
        }
        WecomConversation conversation = conversationMapper.selectOne(
                new LambdaQueryWrapper<WecomConversation>()
                        .eq(WecomConversation::getOrgId, lead.getOrgId())
                        .eq(WecomConversation::getExternalUserId, lead.getExternalUserId())
                        .last("limit 1"));
        return conversation == null || conversation.getNickname() == null
                || conversation.getNickname().isBlank()
                ? "微信客户 " + tail(lead.getExternalUserId()) : conversation.getNickname();
    }

    private void touchLead(Lead lead) {
        lead.setLastFollowAt(LocalDateTime.now());
        lead.setUpdatedAt(LocalDateTime.now());
        leadMapper.updateById(lead);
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

    private String sourceLabel(String source) {        if (source == null) {
            return "手动";
        }
        return switch (source) {
            case "CHAT_SYNC" -> "聊天同步";
            case "AI_SEND" -> "AI 回复";
            default -> "手动";
        };
    }

    private String stageLabel(String stage) {
        if (stage == null) {
            return "新线索";
        }
        return switch (stage) {
            case "NEW" -> "新线索";
            case "CONTACTED" -> "已联系";
            case "BOOKED" -> "已约试听";
            case "ARRIVED" -> "已到店";
            case "TRIAL" -> "试听中";
            case "SIGNED" -> "已成交";
            case "LOST" -> "已流失";
            default -> stage;
        };
    }

    private String safeName(Lead lead) {
        return lead.getChildName() == null || lead.getChildName().isBlank()
                ? "未命名线索" : lead.getChildName();
    }

    private String tail(String value) {
        if (value == null) {
            return "";
        }
        return value.length() <= 6 ? value : value.substring(value.length() - 6);
    }

    private String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }
}
