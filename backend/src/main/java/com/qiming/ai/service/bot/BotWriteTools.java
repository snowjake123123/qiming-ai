package com.qiming.ai.service.bot;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.controller.TrialController;
import com.qiming.ai.entity.Campus;
import com.qiming.ai.entity.EduClass;
import com.qiming.ai.entity.Lead;
import com.qiming.ai.entity.Student;
import com.qiming.ai.entity.SysTodo;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.entity.WecomQualityCheck;
import com.qiming.ai.mapper.CampusMapper;
import com.qiming.ai.mapper.EduClassMapper;
import com.qiming.ai.mapper.LeadMapper;
import com.qiming.ai.mapper.StudentMapper;
import com.qiming.ai.mapper.SysUserMapper;
import com.qiming.ai.mapper.WecomQualityCheckMapper;
import com.qiming.ai.service.CampusService;
import com.qiming.ai.service.LessonConflictService;
import com.qiming.ai.service.LeadTestDataFilter;
import com.qiming.ai.service.OutreachService;
import com.qiming.ai.service.PermissionService;
import com.qiming.ai.service.QualityService;
import com.qiming.ai.service.StudentWecomService;
import com.qiming.ai.service.TodoService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 写操作工具 A01-A08：只生成确认卡参数（preview）与确认后执行（execute），所有落库动作在用户确认后发生
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class BotWriteTools {

    private static final DateTimeFormatter DT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final DateTimeFormatter ISO = DateTimeFormatter.ISO_LOCAL_DATE_TIME;

    private final LeadMapper leadMapper;
    private final StudentMapper studentMapper;
    private final EduClassMapper classMapper;
    private final SysUserMapper userMapper;
    private final CampusMapper campusMapper;
    private final WecomQualityCheckMapper qualityCheckMapper;
    private final TodoService todoService;
    private final StudentWecomService studentWecomService;
    private final OutreachService outreachService;
    private final QualityService qualityService;
    private final ScopeService scopeService;
    private final PermissionService permissionService;
    private final CampusService campusService;
    private final TrialController trialController;
    private final LessonConflictService conflictService;
    private final LeadTestDataFilter leadTestDataFilter;

    public List<BotTool> tools() {
        return List.of(createTodo(), addLeadFollowup(), createLead(), bookTrial(),
                pushReminder(), sendInternalNotice(), createOutreachDraft(), createQualityTodo());
    }

    // ==================== A01 创建待办 ====================

    private BotTool createTodo() {
        String schema = "{\"type\":\"object\",\"properties\":{"
                + "\"title\":{\"type\":\"string\",\"description\":\"待办标题，如 回访乐乐妈妈\"},"
                + "\"content\":{\"type\":\"string\",\"description\":\"待办内容/说明\"},"
                + "\"dueAt\":{\"type\":\"string\",\"description\":\"截止时间 ISO 格式，如 2026-12-26T10:00:00\"},"
                + "\"assigneeId\":{\"type\":\"integer\",\"description\":\"指派给员工 id；仅校长可用，默认自己\"}},"
                + "\"required\":[\"title\"]}";
        return new ToolDef("create_todo", "创建待办", "创建一条跟进待办（写操作，会先生成确认卡，确认后写入待办中心）。",
                schema, false, "TODO", List.of("BOSS", "SALES", "TEACHER", "FINANCE"),
                (ctx, payload) -> {
                    Long orgId = ctx.orgId();
                    String title = BotReadTools.str(payload, "title");
                    String content = BotReadTools.str(payload, "content");
                    LocalDateTime dueAt = parseDueAt(BotReadTools.str(payload, "dueAt"));
                    Long assigneeId = BotReadTools.longVal(payload, "assigneeId");
                    SysUser assignee = ctx.user();
                    if (assigneeId != null && !Objects.equals(assigneeId, ctx.userId())) {
                        if (!ctx.boss()) {
                            throw new BizException(403, "普通员工只能给自己创建待办，指派他人需要校长权限");
                        }
                        SysUser target = userMapper.selectById(assigneeId);
                        if (target == null || !Objects.equals(target.getOrgId(), orgId) || "DISABLED".equalsIgnoreCase(target.getStatus())) {
                            throw new BizException(400, "指派对象不存在或已停用");
                        }
                        assignee = target;
                    }
                    Long campusId = assignee.getCampusId() != null ? assignee.getCampusId() : ctx.campusId();
                    SysTodo todo = todoService.create(orgId, campusId, "MANUAL", title,
                            content == null ? title : content, "BOT", null, assignee.getId(), dueAt);
                    Map<String, Object> result = new LinkedHashMap<>();
                    result.put("todoId", todo == null ? null : todo.getId());
                    result.put("title", title);
                    result.put("dueAt", DT.format(dueAt));
                    result.put("assigneeName", assignee.getName());
                    result.put("message", "已创建待办：" + title + "（" + DT.format(dueAt) + "），可在 PC 端「待办」查看");
                    return result;
                },
                (ctx, args) -> {
                    String title = BotReadTools.str(args, "title");
                    if (title == null || title.isBlank()) {
                        throw new BizException(400, "请提供待办标题");
                    }
                    if (title.length() > 80) {
                        title = title.substring(0, 80);
                    }
                    String content = BotReadTools.str(args, "content");
                    if (content != null && content.length() > 500) {
                        content = content.substring(0, 500);
                    }
                    LocalDateTime dueAt = parseDueAt(BotReadTools.str(args, "dueAt"));
                    Long assigneeId = BotReadTools.longVal(args, "assigneeId");
                    SysUser assignee = ctx.user();
                    if (assigneeId != null && !Objects.equals(assigneeId, ctx.userId())) {
                        if (!ctx.boss()) {
                            throw new BizException(403, "普通员工只能给自己创建待办，指派他人需要校长权限");
                        }
                        SysUser target = userMapper.selectById(assigneeId);
                        if (target == null || !Objects.equals(target.getOrgId(), ctx.orgId())
                                || "DISABLED".equalsIgnoreCase(target.getStatus())) {
                            throw new BizException(400, "指派对象不存在或已停用");
                        }
                        assignee = target;
                    }
                    Map<String, Object> payload = new LinkedHashMap<>();
                    payload.put("title", title);
                    payload.put("content", content);
                    payload.put("dueAt", dueAt.format(ISO));
                    payload.put("assigneeId", assignee.getId());
                    Map<String, Object> preview = new LinkedHashMap<>();
                    preview.put("title", "确认创建待办");
                    preview.put("previewText", "· 标题：" + title + "\n· 截止：" + DT.format(dueAt)
                            + "\n· 指派：" + (Objects.equals(assignee.getId(), ctx.userId())
                            ? "我自己（" + ctx.userName() + "）" : assignee.getName())
                            + "\n确认后将写入「待办中心」，可在 PC 端查看。");
                    preview.put("payload", payload);
                    return preview;
                });
    }

    // ==================== A02 记录线索跟进 ====================

    private BotTool addLeadFollowup() {
        String schema = "{\"type\":\"object\",\"properties\":{"
                + "\"leadId\":{\"type\":\"integer\"},\"keyword\":{\"type\":\"string\",\"description\":\"孩子/家长姓名\"},"
                + "\"content\":{\"type\":\"string\",\"description\":\"跟进内容\"},"
                + "\"nextFollowDate\":{\"type\":\"string\",\"description\":\"下次跟进日期 yyyy-MM-dd\"}},"
                + "\"required\":[\"content\"]}";
        return new ToolDef("add_lead_followup", "记录线索跟进", "给线索追加跟进备注、更新下次跟进日期并生成跟进待办（写操作，先出确认卡）。",
                schema, false, "LEAD", List.of("BOSS", "SALES"),
                (ctx, payload) -> {
                    Long leadId = BotReadTools.longVal(payload, "leadId");
                    String content = BotReadTools.str(payload, "content");
                    LocalDate nextDate = BotReadTools.parseDate(BotReadTools.str(payload, "nextFollowDate"));
                    Lead lead = requireWritableLead(ctx, leadId);
                    if (content == null || content.isBlank()) {
                        throw new BizException(400, "请提供跟进内容");
                    }
                    if (nextDate == null) {
                        nextDate = lead.getNextFollowDate() != null ? lead.getNextFollowDate() : LocalDate.now().plusDays(2);
                    }
                    LocalDateTime now = LocalDateTime.now();
                    String remark = lead.getRemark() == null ? "" : lead.getRemark();
                    String line = "[" + LocalDate.now().format(DateTimeFormatter.ofPattern("MM-dd")) + "] " + content;
                    String merged = remark.isBlank() ? line : remark + "\n" + line;
                    if (merged.length() > 500) {
                        merged = merged.substring(merged.length() - 500);
                    }
                    lead.setRemark(merged);
                    lead.setNextFollowDate(nextDate);
                    lead.setLastFollowAt(now);
                    if ("NEW".equals(lead.getStage())) {
                        lead.setStage("CONTACTED");
                    }
                    lead.setDormantFlag(0);
                    lead.setDormantType(null);
                    lead.setDormantAt(null);
                    lead.setUpdatedAt(now);
                    leadMapper.updateById(lead);
                    Long assigneeId = lead.getOwnerId() != null ? lead.getOwnerId() : ctx.userId();
                    SysTodo todo = todoService.create(ctx.orgId(), lead.getCampusId(), "MANUAL",
                            "跟进：" + lead.getChildName(), content, "LEAD", lead.getId(), assigneeId,
                            nextDate.atTime(9, 0));
                    Map<String, Object> result = new LinkedHashMap<>();
                    result.put("leadId", lead.getId());
                    result.put("nextFollowDate", nextDate.toString());
                    result.put("todoId", todo == null ? null : todo.getId());
                    result.put("message", "已记录跟进，下次跟进日期更新为 " + nextDate + "。可在 PC 端线索详情查看");
                    return result;
                },
                (ctx, args) -> {
                    Lead lead = resolveLeadByArgs(ctx, args);
                    if (!ctx.boss() && !Objects.equals(lead.getOwnerId(), ctx.userId())) {
                        throw new BizException(403, "该客户由其他顾问负责，当前账号无权记录跟进");
                    }
                    String content = BotReadTools.str(args, "content");
                    if (content == null || content.isBlank()) {
                        throw new BizException(400, "请提供跟进内容");
                    }
                    if (content.length() > 300) {
                        content = content.substring(0, 300);
                    }
                    LocalDate nextDate = BotReadTools.parseDate(BotReadTools.str(args, "nextFollowDate"));
                    if (nextDate == null) {
                        nextDate = lead.getNextFollowDate() != null ? lead.getNextFollowDate() : LocalDate.now().plusDays(2);
                    }
                    String campusName = campusName(ctx.orgId(), lead.getCampusId());
                    Map<String, Object> payload = new LinkedHashMap<>();
                    payload.put("leadId", lead.getId());
                    payload.put("content", content);
                    payload.put("nextFollowDate", nextDate.toString());
                    Map<String, Object> preview = new LinkedHashMap<>();
                    preview.put("title", "确认记录线索跟进");
                    preview.put("previewText", "· 客户：" + lead.getChildName()
                            + (campusName.isBlank() ? "" : "（" + campusName + "）")
                            + "\n· 内容：" + content + "\n· 下次跟进：" + nextDate
                            + "\n确认后将追加线索备注并生成跟进待办。");
                    preview.put("payload", payload);
                    return preview;
                });
    }

    private Lead requireWritableLead(BotContext ctx, Long leadId) {
        Lead lead = leadId == null ? null : leadMapper.selectById(leadId);
        if (lead == null || !Objects.equals(lead.getOrgId(), ctx.orgId()) || Integer.valueOf(1).equals(lead.getDeleted())) {
            throw new BizException(404, "线索不存在或已删除");
        }
        if (!ctx.boss() && !Objects.equals(lead.getOwnerId(), ctx.userId())) {
            throw new BizException(403, "该客户由其他顾问负责，当前账号无权操作");
        }
        return lead;
    }

    private Lead resolveLeadByArgs(BotContext ctx, Map<String, Object> args) {
        Long leadId = BotReadTools.longVal(args, "leadId");
        if (leadId != null) {
            return requireWritableLead(ctx, leadId);
        }
        String keyword = BotReadTools.str(args, "keyword");
        if (keyword == null || keyword.isBlank()) {
            throw new BizException(400, "请提供线索 id 或孩子/家长姓名");
        }
        LambdaQueryWrapper<Lead> query = new LambdaQueryWrapper<Lead>()
                .eq(Lead::getOrgId, ctx.orgId()).eq(Lead::getDeleted, 0)
                .and(w -> w.like(Lead::getChildName, keyword).or().like(Lead::getParentName, keyword));
        if (!ctx.boss()) {
            query.eq(Lead::getOwnerId, ctx.userId());
        }
        List<Lead> matches = leadMapper.selectList(query.last("limit 5"));
        if (matches.isEmpty()) {
            throw new BizException(404, "没有找到符合条件的线索（仅能操作本人负责的线索）");
        }
        if (matches.size() > 1) {
            throw new BizException(400, "找到多条线索（" + matches.stream().map(Lead::getChildName).limit(3).toList()
                    + "），请提供 leadId 指定");
        }
        return matches.get(0);
    }

    // ==================== A03 新建线索 ====================

    private BotTool createLead() {
        String schema = "{\"type\":\"object\",\"properties\":{"
                + "\"childName\":{\"type\":\"string\"},\"parentName\":{\"type\":\"string\"},"
                + "\"phone\":{\"type\":\"string\",\"description\":\"家长手机号 11 位\"},"
                + "\"source\":{\"type\":\"string\",\"description\":\"来源，如 转介绍/抖音/地推，默认 WECOM\"},"
                + "\"remark\":{\"type\":\"string\"},\"campusId\":{\"type\":\"integer\",\"description\":\"仅校长可选\"},"
                + "\"assigneeId\":{\"type\":\"integer\",\"description\":\"仅校长可选，默认自己\"}},"
                + "\"required\":[\"childName\",\"phone\"]}";
        return new ToolDef("create_lead", "新建线索", "新建一条线索（手机号查重，写操作，先出确认卡）。",
                schema, false, "LEAD", List.of("BOSS", "SALES"),
                (ctx, payload) -> {
                    String childName = BotReadTools.str(payload, "childName");
                    String parentName = BotReadTools.str(payload, "parentName");
                    String phone = BotReadTools.str(payload, "phone");
                    String source = BotReadTools.str(payload, "source");
                    String remark = BotReadTools.str(payload, "remark");
                    Long campusId = BotReadTools.longVal(payload, "campusId");
                    Long ownerId = BotReadTools.longVal(payload, "assigneeId");
                    ensurePhoneUnique(ctx.orgId(), phone);
                    Lead lead = new Lead();
                    lead.setOrgId(ctx.orgId());
                    lead.setCampusId(campusId != null ? campusId : campusService.currentCampusId());
                    lead.setChildName(childName);
                    lead.setParentName(parentName);
                    lead.setPhone(phone);
                    lead.setSource(source == null || source.isBlank() ? "WECOM" : source);
                    lead.setStage("NEW");
                    lead.setIntentLevel("C");
                    lead.setIntentScore(0);
                    lead.setOwnerId(ownerId != null ? ownerId : ctx.userId());
                    lead.setRemark(remark);
                    lead.setCreatedAt(LocalDateTime.now());
                    lead.setUpdatedAt(LocalDateTime.now());
                    lead.setDeleted(0);
                    leadMapper.insert(lead);
                    SysUser owner = lead.getOwnerId() == null ? null : userMapper.selectById(lead.getOwnerId());
                    Map<String, Object> result = new LinkedHashMap<>();
                    result.put("leadId", lead.getId());
                    result.put("childName", childName);
                    result.put("ownerName", owner == null ? ctx.userName() : owner.getName());
                    result.put("message", "已创建线索：" + childName + "（负责人：" + (owner == null ? ctx.userName() : owner.getName())
                            + "），可在 PC 端「线索池」查看");
                    return result;
                },
                (ctx, args) -> {
                    if (!ctx.boss() && !scopeService.isSales()) {
                        throw new BizException(403, "当前角色无权新建线索");
                    }
                    String childName = BotReadTools.str(args, "childName");
                    String phone = BotReadTools.str(args, "phone");
                    if (childName == null || childName.isBlank()) {
                        throw new BizException(400, "请提供孩子姓名");
                    }
                    ensurePhoneUnique(ctx.orgId(), phone);
                    String parentName = BotReadTools.str(args, "parentName");
                    String source = BotReadTools.str(args, "source");
                    String remark = BotReadTools.str(args, "remark");
                    if (remark != null && remark.length() > 300) {
                        remark = remark.substring(0, 300);
                    }
                    Long campusId = BotReadTools.longVal(args, "campusId");
                    if (campusId != null) {
                        if (!ctx.boss()) {
                            throw new BizException(403, "只有校长可以指定其他校区");
                        }
                        Campus campus = campusMapper.selectById(campusId);
                        if (campus == null || !Objects.equals(campus.getOrgId(), ctx.orgId())) {
                            throw new BizException(400, "校区不存在");
                        }
                    } else {
                        campusId = campusService.currentCampusId();
                    }
                    Long ownerId = BotReadTools.longVal(args, "assigneeId");
                    SysUser owner = ctx.user();
                    if (ownerId != null && !Objects.equals(ownerId, ctx.userId())) {
                        if (!ctx.boss()) {
                            throw new BizException(403, "只有校长可以指派其他负责人");
                        }
                        SysUser target = userMapper.selectById(ownerId);
                        if (target == null || !Objects.equals(target.getOrgId(), ctx.orgId())
                                || "DISABLED".equalsIgnoreCase(target.getStatus())) {
                            throw new BizException(400, "负责人不存在或已停用");
                        }
                        owner = target;
                    }
                    Map<String, Object> payload = new LinkedHashMap<>();
                    payload.put("childName", childName);
                    payload.put("parentName", parentName);
                    payload.put("phone", phone);
                    payload.put("source", source == null || source.isBlank() ? "WECOM" : source);
                    payload.put("remark", remark);
                    payload.put("campusId", campusId);
                    payload.put("assigneeId", owner.getId());
                    Map<String, Object> preview = new LinkedHashMap<>();
                    preview.put("title", "确认新建线索");
                    preview.put("previewText", "· 孩子：" + childName + (parentName == null ? "" : "（家长：" + parentName + "）")
                            + "\n· 手机号：" + PermissionService.maskPhone(phone)
                            + "\n· 来源：" + payload.get("source")
                            + "\n· 负责人：" + (Objects.equals(owner.getId(), ctx.userId()) ? "我自己（" + ctx.userName() + "）" : owner.getName())
                            + "\n确认后将写入线索池。");
                    preview.put("payload", payload);
                    return preview;
                });
    }

    private void ensurePhoneUnique(Long orgId, String phone) {
        if (phone == null || !phone.matches("^1\\d{10}$")) {
            throw new BizException(400, "请提供正确的 11 位家长手机号");
        }
        Lead exists = leadMapper.selectOne(new LambdaQueryWrapper<Lead>()
                .eq(Lead::getOrgId, orgId).eq(Lead::getDeleted, 0).eq(Lead::getPhone, phone).last("limit 1"));
        if (exists != null) {
            throw new BizException(409, "该手机号已存在线索：" + exists.getChildName() + "（阶段 " + exists.getStage()
                    + "），请直接跟进原线索");
        }
    }

    // ==================== A04 约试听 ====================

    private BotTool bookTrial() {
        String schema = "{\"type\":\"object\",\"properties\":{"
                + "\"leadId\":{\"type\":\"integer\"},\"keyword\":{\"type\":\"string\"},"
                + "\"childName\":{\"type\":\"string\"},\"phone\":{\"type\":\"string\"},"
                + "\"trialDate\":{\"type\":\"string\",\"description\":\"yyyy-MM-dd\"},"
                + "\"startTime\":{\"type\":\"string\",\"description\":\"HH:mm，默认 10:00\"},"
                + "\"endTime\":{\"type\":\"string\",\"description\":\"HH:mm，默认 11:00\"},"
                + "\"courseId\":{\"type\":\"integer\"},\"courseName\":{\"type\":\"string\"},"
                + "\"teacherId\":{\"type\":\"integer\"},\"roomId\":{\"type\":\"integer\"}},"
                + "\"required\":[\"trialDate\"]}";
        return new ToolDef("book_trial", "约试听", "为线索或学员预约试听（含时段冲突校验，写操作，先出确认卡）。",
                schema, false, "TRIAL", List.of("BOSS", "SALES", "TEACHER"),
                (ctx, payload) -> {
                    Result<Map<String, Object>> res = trialController.create(new TrialController.SaveRequest(
                            BotReadTools.longVal(payload, "leadId"),
                            BotReadTools.longVal(payload, "courseId"),
                            BotReadTools.str(payload, "childName"),
                            BotReadTools.str(payload, "phone"),
                            BotReadTools.longVal(payload, "teacherId"),
                            BotReadTools.longVal(payload, "roomId"),
                            BotReadTools.str(payload, "trialDate"),
                            BotReadTools.str(payload, "startTime"),
                            BotReadTools.str(payload, "endTime"),
                            null));
                    Map<String, Object> data = res.getData() == null ? new LinkedHashMap<>() : res.getData();
                    Map<String, Object> result = new LinkedHashMap<>(data);
                    result.put("message", "已预约试听：" + payload.get("childName") + "（" + payload.get("trialDate") + " "
                            + payload.get("startTime") + "-" + payload.get("endTime") + "）");
                    if (data.get("warnings") instanceof List<?> warnings && !warnings.isEmpty()) {
                        result.put("message", result.get("message") + "；提示：" + String.join("；", warnings.stream().map(String::valueOf).toList()));
                    }
                    return result;
                },
                (ctx, args) -> {
                    if (scopeService.isFinance() || scopeService.isParent()) {
                        throw new BizException(403, "当前角色无权预约试听");
                    }
                    LocalDate date = BotReadTools.parseDate(BotReadTools.str(args, "trialDate"));
                    if (date == null) {
                        throw new BizException(400, "请提供试听日期 yyyy-MM-dd");
                    }
                    Lead lead = null;
                    Long leadId = BotReadTools.longVal(args, "leadId");
                    String keyword = BotReadTools.str(args, "keyword");
                    if (leadId != null || (keyword != null && !keyword.isBlank())) {
                        lead = resolveLeadByArgs(ctx, args);
                    }
                    String childName = BotReadTools.str(args, "childName");
                    if (childName == null && lead != null) {
                        childName = lead.getChildName();
                    }
                    if (childName == null || childName.isBlank()) {
                        throw new BizException(400, "请提供孩子姓名或指定线索");
                    }
                    String phone = BotReadTools.str(args, "phone");
                    if (phone == null && lead != null) {
                        phone = lead.getPhone();
                    }
                    String startTime = normalizeTime(BotReadTools.str(args, "startTime"), "10:00");
                    String endTime = normalizeTime(BotReadTools.str(args, "endTime"), addHour(startTime));
                    if (startTime.compareTo(endTime) >= 0) {
                        throw new BizException(400, "结束时间需要晚于开始时间");
                    }
                    Long teacherId = BotReadTools.longVal(args, "teacherId");
                    Long roomId = BotReadTools.longVal(args, "roomId");
                    String courseName = BotReadTools.str(args, "courseName");
                    Long courseId = BotReadTools.longVal(args, "courseId");
                    // 冲突校验：与试听创建同一口径，冲突直接让模型换时段
                    List<String> warnings = conflictService.checkTrialConflict(null, teacherId, roomId,
                            date, startTime, endTime, phone);
                    Map<String, Object> payload = new LinkedHashMap<>();
                    payload.put("leadId", lead == null ? null : lead.getId());
                    payload.put("childName", childName);
                    payload.put("phone", phone);
                    payload.put("trialDate", date.toString());
                    payload.put("startTime", startTime);
                    payload.put("endTime", endTime);
                    payload.put("courseId", courseId);
                    payload.put("courseName", courseName);
                    payload.put("teacherId", teacherId);
                    payload.put("roomId", roomId);
                    Map<String, Object> preview = new LinkedHashMap<>();
                    preview.put("title", "确认预约试听");
                    preview.put("previewText", "· 学员/线索：" + childName
                            + (lead == null ? "" : "（" + lead.getStage() + "）")
                            + "\n· 时间：" + date + " " + startTime + "-" + endTime
                            + (courseName == null ? "" : "\n· 课程：" + courseName)
                            + (phone == null ? "" : "\n· 联系电话：" + PermissionService.maskPhone(phone))
                            + "\n确认后将写入「试听转化」并同步线索跟进。");
                    preview.put("payload", payload);
                    return preview;
                });
    }

    // ==================== A05 推送家长提醒 ====================

    private BotTool pushReminder() {
        String schema = "{\"type\":\"object\",\"properties\":{"
                + "\"studentId\":{\"type\":\"integer\"},\"keyword\":{\"type\":\"string\"},"
                + "\"content\":{\"type\":\"string\",\"description\":\"提醒内容（完整文案）\"},"
                + "\"type\":{\"type\":\"string\",\"description\":\"提醒类型，默认 CUSTOM_REMIND\"}},"
                + "\"required\":[\"content\"]}";
        return new ToolDef("push_reminder", "推送家长提醒", "通过企微客服向已绑定家长推送提醒（写操作，确认卡展示完整文案，必须本人确认）。",
                schema, false, "REMINDER", List.of("BOSS", "SALES", "TEACHER"),
                (ctx, payload) -> {
                    Map<String, Object> res = studentWecomService.pushReminder(
                            BotReadTools.longVal(payload, "studentId"),
                            BotReadTools.str(payload, "content"),
                            BotReadTools.str(payload, "type"));
                    Map<String, Object> result = new LinkedHashMap<>();
                    result.put("studentId", payload.get("studentId"));
                    result.put("studentName", payload.get("studentName"));
                    result.put("delivery", res);
                    result.put("message", "已向 " + payload.get("studentName") + " 家长推送提醒");
                    return result;
                },
                (ctx, args) -> {
                    if (scopeService.isFinance() || scopeService.isParent()) {
                        throw new BizException(403, "当前角色无权推送家长提醒");
                    }
                    Student student = resolveStudentByArgs(ctx, args);
                    if (!scopeService.canAccessBusinessStudent(student)) {
                        throw new BizException(403, "当前账号无权操作该学员");
                    }
                    if (student.getWecomExternalUserId() == null || student.getWecomExternalUserId().isBlank()) {
                        throw new BizException(400, "该学员家长还未绑定企微，无法推送提醒；请先在 PC 端关联家长微信");
                    }
                    String content = BotReadTools.str(args, "content");
                    if (content == null || content.isBlank()) {
                        throw new BizException(400, "请提供要推送给家长的完整提醒文案");
                    }
                    if (content.length() > 500) {
                        throw new BizException(400, "提醒文案过长（最多 500 字），请精简后再试");
                    }
                    String type = BotReadTools.str(args, "type");
                    Map<String, Object> payload = new LinkedHashMap<>();
                    payload.put("studentId", student.getId());
                    payload.put("studentName", student.getName());
                    payload.put("content", content);
                    payload.put("type", type == null ? "CUSTOM_REMIND" : type);
                    Map<String, Object> preview = new LinkedHashMap<>();
                    preview.put("title", "确认推送家长提醒");
                    preview.put("previewText", "· 学员：" + student.getName()
                            + (student.getParentName() == null ? "" : "（家长：" + student.getParentName() + "）")
                            + "\n· 内容：" + content + "\n确认后通过企微客服发送给家长。");
                    preview.put("payload", payload);
                    return preview;
                });
    }

    private Student resolveStudentByArgs(BotContext ctx, Map<String, Object> args) {
        Long studentId = BotReadTools.longVal(args, "studentId");
        if (studentId != null) {
            Student student = studentMapper.selectById(studentId);
            if (student == null || !Objects.equals(student.getOrgId(), ctx.orgId())) {
                throw new BizException(404, "学员不存在");
            }
            return student;
        }
        String keyword = BotReadTools.str(args, "keyword");
        if (keyword == null || keyword.isBlank()) {
            throw new BizException(400, "请提供学员 id 或姓名");
        }
        LambdaQueryWrapper<Student> query = new LambdaQueryWrapper<Student>()
                .eq(Student::getOrgId, ctx.orgId()).like(Student::getName, keyword);
        List<Long> visible = scopeService.businessVisibleStudentIds();
        if (visible != null) {
            if (visible.isEmpty()) {
                throw new BizException(404, "没有找到符合条件的学员");
            }
            query.in(Student::getId, visible);
        }
        List<Student> matches = studentMapper.selectList(query.last("limit 5"));
        if (matches.isEmpty()) {
            throw new BizException(404, "没有找到符合条件的学员，或当前账号无权操作");
        }
        if (matches.size() > 1) {
            throw new BizException(400, "找到多名学员，请提供 studentId 指定");
        }
        return matches.get(0);
    }

    // ==================== A06 员工通知 ====================

    private BotTool sendInternalNotice() {
        String schema = "{\"type\":\"object\",\"properties\":{"
                + "\"title\":{\"type\":\"string\"},\"content\":{\"type\":\"string\"},"
                + "\"role\":{\"type\":\"string\",\"description\":\"接收角色，如 SALES/TEACHER，留空为全员\"},"
                + "\"campusId\":{\"type\":\"integer\",\"description\":\"接收校区，留空为全机构\"}},"
                + "\"required\":[\"title\"]}";
        return new ToolDef("send_internal_notice", "员工通知", "向指定角色/校区员工发送站内通知（写入对方待办中心，仅校长可用，写操作）。",
                schema, false, "NOTICE", List.of("BOSS"),
                (ctx, payload) -> {
                    String title = BotReadTools.str(payload, "title");
                    String content = BotReadTools.str(payload, "content");
                    String role = BotReadTools.str(payload, "role");
                    Long campusId = BotReadTools.longVal(payload, "campusId");
                    List<SysUser> targets = resolveNoticeTargets(ctx.orgId(), role, campusId, ctx.userId());
                    for (SysUser target : targets) {
                        todoService.create(ctx.orgId(), target.getCampusId(), "MANUAL", "通知：" + title,
                                content == null || content.isBlank() ? title : content,
                                "BOT_NOTICE", null, target.getId(), LocalDateTime.now().plusDays(1));
                    }
                    Map<String, Object> result = new LinkedHashMap<>();
                    result.put("count", targets.size());
                    result.put("message", "已向 " + targets.size() + " 名员工发送通知「" + title + "」");
                    return result;
                },
                (ctx, args) -> {
                    if (!ctx.boss()) {
                        throw new BizException(403, "只有校长可以向员工发送通知");
                    }
                    String title = BotReadTools.str(args, "title");
                    if (title == null || title.isBlank()) {
                        throw new BizException(400, "请提供通知标题");
                    }
                    String content = BotReadTools.str(args, "content");
                    String role = BotReadTools.str(args, "role");
                    if (role != null) {
                        role = role.toUpperCase();
                        if (!List.of("SALES", "TEACHER", "FINANCE", "BOSS").contains(role)) {
                            throw new BizException(400, "接收角色不合法，可选 SALES/TEACHER/FINANCE/BOSS");
                        }
                    }
                    Long campusId = BotReadTools.longVal(args, "campusId");
                    List<SysUser> targets = resolveNoticeTargets(ctx.orgId(), role, campusId, ctx.userId());
                    if (targets.isEmpty()) {
                        throw new BizException(400, "没有符合条件的接收人");
                    }
                    Map<String, Object> payload = new LinkedHashMap<>();
                    payload.put("title", title);
                    payload.put("content", content);
                    payload.put("role", role);
                    payload.put("campusId", campusId);
                    Map<String, Object> preview = new LinkedHashMap<>();
                    preview.put("title", "确认发送员工通知");
                    preview.put("previewText", "· 标题：" + title
                            + (content == null ? "" : "\n· 内容：" + content)
                            + "\n· 接收人：" + targets.size() + " 人"
                            + (role == null ? "" : "（角色：" + permissionService.labelFor(ctx.orgId(), role) + "）")
                            + (campusId == null ? "" : "（校区：" + campusName(ctx.orgId(), campusId) + "）")
                            + "\n确认后将写入接收人的待办中心。");
                    preview.put("payload", payload);
                    return preview;
                });
    }

    private List<SysUser> resolveNoticeTargets(Long orgId, String role, Long campusId, Long excludeId) {
        LambdaQueryWrapper<SysUser> query = new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getOrgId, orgId)
                .ne(SysUser::getRole, "PARENT")
                .ne(SysUser::getRole, "PLATFORM_ADMIN")
                .eq(SysUser::getStatus, "ACTIVE");
        if (role != null && !role.isBlank()) {
            query.eq(SysUser::getRole, role);
        }
        if (campusId != null) {
            query.eq(SysUser::getCampusId, campusId);
        }
        if (excludeId != null) {
            query.ne(SysUser::getId, excludeId);
        }
        return userMapper.selectList(query.orderByAsc(SysUser::getId).last("limit 200"));
    }

    // ==================== A07 触达草案 ====================

    private BotTool createOutreachDraft() {
        String schema = "{\"type\":\"object\",\"properties\":{"
                + "\"tier\":{\"type\":\"string\",\"enum\":[\"A\",\"B\",\"C\",\"ALL\"],\"description\":\"客户分层，默认 ALL\"},"
                + "\"name\":{\"type\":\"string\",\"description\":\"草案名称\"}}}";
        return new ToolDef("create_outreach_draft", "触达草案", "为沉睡客户生成主动触达预览草案（只生成预览，绝不自动发送；仅校长可用）。",
                schema, false, "OUTREACH", List.of("BOSS"),
                (ctx, payload) -> {
                    Map<String, Object> body = new LinkedHashMap<>();
                    body.put("tier", payload.get("tier"));
                    Map<String, Object> previewData = outreachService.previewCampaign(ctx.orgId(), body);
                    Map<String, Object> summary = previewData.get("summary") instanceof Map<?, ?> m
                            ? castMap(m) : new LinkedHashMap<>();
                    Map<String, Object> result = new LinkedHashMap<>();
                    result.put("tier", payload.get("tier"));
                    result.put("summary", summary);
                    result.put("message", "已生成主动触达草案预览（未发送）。请到 PC 端「主动触达」确认策略、文案与发送范围后手动创建活动");
                    result.put("pcPath", "/pc/outreach");
                    return result;
                },
                (ctx, args) -> {
                    if (!ctx.boss()) {
                        throw new BizException(403, "只有校长可以生成主动触达草案");
                    }
                    String tier = BotReadTools.str(args, "tier");
                    if (tier == null || tier.isBlank()) {
                        tier = "ALL";
                    }
                    tier = tier.toUpperCase();
                    if (!List.of("A", "B", "C", "ALL").contains(tier)) {
                        throw new BizException(400, "分层只能是 A/B/C/ALL");
                    }
                    Map<String, Object> body = new LinkedHashMap<>();
                    body.put("tier", "ALL".equals(tier) ? null : tier);
                    Map<String, Object> previewData = outreachService.previewCampaign(ctx.orgId(), body);
                    Map<String, Object> summary = previewData.get("summary") instanceof Map<?, ?> m
                            ? castMap(m) : new LinkedHashMap<>();
                    int eligible = summary.get("eligible") instanceof Number n ? n.intValue() : 0;
                    int skipped = summary.get("skipped") instanceof Number n ? n.intValue() : 0;
                    Map<String, Object> payload = new LinkedHashMap<>();
                    payload.put("tier", tier);
                    payload.put("name", BotReadTools.str(args, "name"));
                    Map<String, Object> preview = new LinkedHashMap<>();
                    preview.put("title", "确认生成触达草案");
                    preview.put("previewText", "· 分层：" + ("ALL".equals(tier) ? "全部沉睡客户" : tier + " 层")
                            + "\n· 预计可触达：" + eligible + " 人（跳过 " + skipped + " 人，含黑名单/退订/频率限制）"
                            + "\n仅生成预览草案，不会自动发送；确认后返回预览结果，请到 PC 端「主动触达」继续操作。");
                    preview.put("payload", payload);
                    return preview;
                });
    }

    // ==================== A08 质检跟进待办 ====================

    private BotTool createQualityTodo() {
        String schema = "{\"type\":\"object\",\"properties\":{"
                + "\"qualityId\":{\"type\":\"integer\",\"description\":\"质检记录 id，留空取最近一条\"},"
                + "\"content\":{\"type\":\"string\",\"description\":\"跟进说明\"}}}";
        return new ToolDef("create_quality_todo", "质检跟进待办", "为质检问题创建跟进待办（写操作，先出确认卡）。",
                schema, false, "QUALITY", List.of("BOSS", "SALES"),
                (ctx, payload) -> {
                    Map<String, Object> res = qualityService.createTodo(
                            BotReadTools.longVal(payload, "qualityId"), BotReadTools.str(payload, "content"));
                    Map<String, Object> result = new LinkedHashMap<>(res);
                    result.put("message", "已创建质检跟进待办" + (res.get("assigneeName") == null ? ""
                            : "，负责人：" + res.get("assigneeName")));
                    return result;
                },
                (ctx, args) -> {
                    boolean allowed = ctx.boss() || scopeService.isSales()
                            || permissionService.hasMenu(ctx.orgId(), ctx.role(), "/pc/quality");
                    if (!allowed) {
                        throw new BizException(403, "当前账号无权处理质检跟进");
                    }
                    Long qualityId = BotReadTools.longVal(args, "qualityId");
                    WecomQualityCheck row = null;
                    if (qualityId != null) {
                        row = qualityCheckMapper.selectById(qualityId);
                        if (row == null || !Objects.equals(row.getOrgId(), ctx.orgId())) {
                            throw new BizException(404, "质检记录不存在");
                        }
                    } else {
                        List<WecomQualityCheck> rows = qualityCheckMapper.selectList(new LambdaQueryWrapper<WecomQualityCheck>()
                                .eq(WecomQualityCheck::getOrgId, ctx.orgId())
                                .orderByDesc(WecomQualityCheck::getCheckedAt).orderByDesc(WecomQualityCheck::getId)
                                .last("limit 20"));
                        if (ctx.boss()) {
                            row = rows.isEmpty() ? null : rows.get(0);
                        } else {
                            var visible = scopeService.visibleWecomExternalUserIds();
                            row = rows.stream().filter(r -> visible == null || visible.contains(r.getExternalUserId()))
                                    .findFirst().orElse(null);
                        }
                        if (row == null) {
                            throw new BizException(404, "暂无可跟进的质检记录");
                        }
                    }
                    String content = BotReadTools.str(args, "content");
                    Map<String, Object> payload = new LinkedHashMap<>();
                    payload.put("qualityId", row.getId());
                    payload.put("content", content);
                    Map<String, Object> preview = new LinkedHashMap<>();
                    preview.put("title", "确认创建质检跟进待办");
                    preview.put("previewText", "· 质检记录：" + (row.getCustomerName() == null ? "企微客户" : row.getCustomerName())
                            + "（" + row.getScore() + " 分 / " + row.getGrade() + " 级）"
                            + (content == null ? "\n· 跟进内容：按质检下一步建议自动生成" : "\n· 跟进内容：" + content)
                            + "\n确认后将写入待办中心并指派给对应负责人。");
                    preview.put("payload", payload);
                    return preview;
                });
    }

    // ==================== 辅助 ====================

    private String campusName(Long orgId, Long campusId) {
        if (campusId == null) {
            return "";
        }
        Campus campus = campusMapper.selectById(campusId);
        return campus == null || !Objects.equals(campus.getOrgId(), orgId) ? "" : campus.getName();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> castMap(Map<?, ?> map) {
        Map<String, Object> result = new LinkedHashMap<>();
        map.forEach((k, v) -> result.put(String.valueOf(k), v));
        return result;
    }

    private LocalDateTime parseDueAt(String value) {
        LocalDateTime fallback = LocalDate.now().plusDays(1).atTime(9, 0);
        if (value == null || value.isBlank()) {
            return fallback;
        }
        String text = value.trim();
        try {
            return LocalDateTime.parse(text, ISO);
        } catch (Exception ignored) {
            // 继续尝试其它格式
        }
        for (String pattern : List.of("yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd HH:mm", "yyyy/MM/dd HH:mm")) {
            try {
                return LocalDateTime.parse(text, DateTimeFormatter.ofPattern(pattern));
            } catch (Exception ignored) {
                // 尝试下一个
            }
        }
        LocalDate date = BotReadTools.parseDate(text);
        return date == null ? fallback : date.atTime(9, 0);
    }

    private String normalizeTime(String value, String fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        String text = value.trim();
        if (text.matches("^\\d{1,2}:\\d{2}$")) {
            String[] parts = text.split(":");
            return String.format("%02d:%02d", Integer.parseInt(parts[0]), Integer.parseInt(parts[1]));
        }
        return fallback;
    }

    private String addHour(String time) {
        try {
            String[] parts = time.split(":");
            int hour = Math.min(23, Integer.parseInt(parts[0]) + 1);
            return String.format("%02d:%s", hour, parts[1]);
        } catch (Exception e) {
            return "11:00";
        }
    }
}
