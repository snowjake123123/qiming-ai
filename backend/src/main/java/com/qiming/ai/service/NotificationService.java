package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.EduClass;
import com.qiming.ai.entity.MsgNotification;
import com.qiming.ai.entity.Student;
import com.qiming.ai.mapper.EduClassMapper;
import com.qiming.ai.mapper.MsgNotificationMapper;
import com.qiming.ai.mapper.StudentMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 家长消息中心：老师产出内容后统一在这里生成一条消息，家长端有未读和已读
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class NotificationService {

    /** 微信/短信触达失败后的最大重试次数 */
    private static final int MAX_RETRY = 3;

    private final MsgNotificationMapper notificationMapper;
    private final StudentMapper studentMapper;
    private final EduClassMapper classMapper;
    private final ScopeService scopeService;
    private final WechatMpService wechatMpService;
    private final SmsService smsService;

    public void notifyStudent(Long orgId, Long studentId, String type, String title, String content,
                              String refType, Long refId) {
        if (studentId == null) {
            return;
        }
        MsgNotification message = new MsgNotification();
        message.setOrgId(orgId);
        message.setStudentId(studentId);
        message.setType(type);
        message.setTitle(title == null ? "新的家校消息" : title);
        message.setContent(content);
        message.setRefType(refType);
        message.setRefId(refId);
        message.setDeliverStatus("PENDING");
        message.setRetryCount(0);
        message.setCreatedAt(LocalDateTime.now());
        notificationMapper.insert(message);
        // 站内消息落库后再走微信（模板/客服消息）与短信兜底，送达结果回写到消息上，便于排查与重试
        deliver(message);
    }

    /**
     * 家长触达：微信优先、短信兜底，无论成功失败都回写送达状态，失败交给重试任务
     */
    private boolean deliver(MsgNotification message) {
        try {
            Student student = studentMapper.selectById(message.getStudentId());
            if (student == null) {
                markFailed(message, "学员不存在，无法触达家长");
                return false;
            }
            boolean wechatDelivered = wechatMpService.deliverToParent(message.getOrgId(), message.getStudentId(),
                    student.getWechatOpenid(), message.getType(), message.getTitle(), message.getContent());
            boolean smsDelivered = smsService.notifyParent(message.getOrgId(), message.getStudentId(),
                    student.getParentPhone(), message.getTitle(), message.getContent(), wechatDelivered);
            if (wechatDelivered || smsDelivered) {
                message.setDeliverStatus("SENT");
                message.setDeliverChannel(wechatDelivered ? "WECHAT" : "SMS");
                message.setDeliveredAt(LocalDateTime.now());
                notificationMapper.updateById(message);
                return true;
            }
            markFailed(message, "微信与短信均未送达，请检查触达配置与家长绑定情况");
            return false;
        } catch (Exception e) {
            markFailed(message, e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            return false;
        }
    }

    private void markFailed(MsgNotification message, String error) {
        message.setDeliverStatus("FAILED");
        message.setDeliverError(clip(error, 300));
        message.setRetryCount((message.getRetryCount() == null ? 0 : message.getRetryCount()) + 1);
        try {
            notificationMapper.updateById(message);
        } catch (Exception e) {
            log.warn("notification deliver status update failed id={}, reason={}",
                    message.getId(), e.getMessage());
        }
    }

    /**
     * 触达失败重试：只捞 FAILED 且未超过重试上限的消息，逐条再推一次，返回本次送达成功数
     */
    public int retryFailed(int limit) {
        int size = Math.max(1, Math.min(limit, 200));
        List<MsgNotification> messages = notificationMapper.selectList(new LambdaQueryWrapper<MsgNotification>()
                .eq(MsgNotification::getDeliverStatus, "FAILED")
                .and(w -> w.isNull(MsgNotification::getRetryCount)
                        .or().lt(MsgNotification::getRetryCount, MAX_RETRY))
                .orderByAsc(MsgNotification::getId)
                .last("limit " + size));
        int delivered = 0;
        for (MsgNotification message : messages) {
            if (deliver(message)) {
                delivered++;
            }
        }
        return delivered;
    }

    private static String clip(String value, int max) {
        String text = value == null ? "" : value;
        return text.length() <= max ? text : text.substring(0, max);
    }

    public void notifyClass(Long orgId, Long classId, String type, String title, String content,
                            String refType, Long refId) {
        if (classId == null) {
            return;
        }
        List<Student> students = studentMapper.selectList(new LambdaQueryWrapper<Student>()
                .eq(Student::getOrgId, orgId)
                .eq(Student::getClassId, classId)
                .eq(Student::getStatus, "ACTIVE"));
        students.forEach(s -> notifyStudent(orgId, s.getId(), type, title, content, refType, refId));
    }

    /**
     * 家长消息列表：支持按孩子筛选与分页，孩子下拉直接由后端返回，避免前端再猜
     */
    public Map<String, Object> parentList(Long studentId, Integer page, Integer size) {
        Map<String, Object> result = new LinkedHashMap<>();
        List<Long> visible = scopeService.visibleStudentIds();
        if (visible == null || visible.isEmpty()) {
            result.put("items", List.of());
            result.put("total", 0);
            result.put("page", 1);
            result.put("size", 0);
            result.put("unread", 0);
            result.put("children", List.of());
            return result;
        }
        Map<Long, Student> students = studentMapper.selectList(new LambdaQueryWrapper<Student>()
                        .eq(Student::getOrgId, UserContext.orgId())
                        .in(Student::getId, visible)).stream()
                .collect(Collectors.toMap(Student::getId, Function.identity()));
        Map<Long, String> classes = classMapper.selectList(new LambdaQueryWrapper<EduClass>()
                        .eq(EduClass::getOrgId, UserContext.orgId())).stream()
                .collect(Collectors.toMap(EduClass::getId, EduClass::getName));
        List<Map<String, Object>> children = students.values().stream().map(s -> {
            Map<String, Object> child = new LinkedHashMap<>();
            child.put("id", s.getId());
            child.put("name", s.getName());
            return child;
        }).toList();

        List<Long> scope = studentId != null && visible.contains(studentId) ? List.of(studentId) : visible;
        int pageNo = page == null || page < 1 ? 1 : page;
        int pageSize = size == null ? 20 : Math.min(Math.max(size, 1), 100);
        Long total = notificationMapper.selectCount(new LambdaQueryWrapper<MsgNotification>()
                .eq(MsgNotification::getOrgId, UserContext.orgId())
                .in(MsgNotification::getStudentId, scope));
        List<MsgNotification> messages = notificationMapper.selectList(new LambdaQueryWrapper<MsgNotification>()
                .eq(MsgNotification::getOrgId, UserContext.orgId())
                .in(MsgNotification::getStudentId, scope)
                .orderByDesc(MsgNotification::getId)
                .last("limit " + pageSize + " offset " + ((long) (pageNo - 1) * pageSize)));
        List<Map<String, Object>> items = messages.stream().map(m -> {
            Student student = students.get(m.getStudentId());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", m.getId());
            row.put("type", m.getType());
            row.put("title", m.getTitle());
            row.put("content", m.getContent());
            row.put("studentId", m.getStudentId());
            row.put("studentName", student == null ? "" : student.getName());
            row.put("className", student == null || student.getClassId() == null
                    ? "" : classes.getOrDefault(student.getClassId(), ""));
            row.put("refType", m.getRefType());
            row.put("refId", m.getRefId());
            row.put("read", m.getReadAt() != null);
            row.put("deliverStatus", m.getDeliverStatus());
            row.put("createdAt", m.getCreatedAt());
            return row;
        }).toList();
        result.put("items", items);
        result.put("total", total == null ? 0 : total);
        result.put("page", pageNo);
        result.put("size", pageSize);
        result.put("unread", unreadCount());
        result.put("children", children);
        return result;
    }

    public long unreadCount() {
        List<Long> visible = scopeService.visibleStudentIds();
        if (visible == null || visible.isEmpty()) {
            return 0;
        }
        Long count = notificationMapper.selectCount(new LambdaQueryWrapper<MsgNotification>()
                .eq(MsgNotification::getOrgId, UserContext.orgId())
                .in(MsgNotification::getStudentId, visible)
                .isNull(MsgNotification::getReadAt));
        return count == null ? 0 : count;
    }

    public void markRead(Long id) {
        MsgNotification message = notificationMapper.selectById(id);
        if (message == null || !Objects.equals(message.getOrgId(), UserContext.orgId())) {
            throw new BizException("消息不存在");
        }
        List<Long> visible = scopeService.visibleStudentIds();
        if (visible == null || !visible.contains(message.getStudentId())) {
            throw new BizException(403, "只能查看自己孩子的消息");
        }
        if (message.getReadAt() == null) {
            message.setReadAt(LocalDateTime.now());
            notificationMapper.updateById(message);
        }
    }

    public int markAllRead() {
        List<Long> visible = scopeService.visibleStudentIds();
        if (visible == null || visible.isEmpty()) {
            return 0;
        }
        List<MsgNotification> unread = notificationMapper.selectList(new LambdaQueryWrapper<MsgNotification>()
                .eq(MsgNotification::getOrgId, UserContext.orgId())
                .in(MsgNotification::getStudentId, visible)
                .isNull(MsgNotification::getReadAt));
        LocalDateTime now = LocalDateTime.now();
        unread.forEach(m -> {
            m.setReadAt(now);
            notificationMapper.updateById(m);
        });
        return unread.size();
    }
}
