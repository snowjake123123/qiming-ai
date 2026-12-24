package com.qiming.ai.publicapi;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.entity.Campus;
import com.qiming.ai.entity.Lead;
import com.qiming.ai.entity.MktChannel;
import com.qiming.ai.entity.MktChannelScan;
import com.qiming.ai.entity.Org;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.CampusMapper;
import com.qiming.ai.mapper.LeadMapper;
import com.qiming.ai.mapper.MktChannelMapper;
import com.qiming.ai.mapper.MktChannelScanMapper;
import com.qiming.ai.mapper.OrgMapper;
import com.qiming.ai.mapper.SysUserMapper;
import com.qiming.ai.service.LeadPhoneHistoryService;
import com.qiming.ai.service.QrCodeService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * 渠道活码落地页：家长扫码先看到顾问与二维码，再决定加微信或留电话
 * 打开即记录扫码，留资直接进入线索公海并归属渠道，形成投放闭环。
 */
@Slf4j
@RestController
@RequestMapping("/api/public/channels")
@RequiredArgsConstructor
public class PublicChannelController {

    private static final Pattern PHONE = Pattern.compile("^1\\d{10}$");

    private final MktChannelMapper channelMapper;
    private final MktChannelScanMapper scanMapper;
    private final OrgMapper orgMapper;
    private final CampusMapper campusMapper;
    private final SysUserMapper userMapper;
    private final LeadMapper leadMapper;
    private final QrCodeService qrCodeService;
    private final com.qiming.ai.wecom.WecomReadService readService;
    private final com.qiming.ai.mapper.WecomCustomerContactMapper customerContactMapper;
    private final LeadPhoneHistoryService phoneHistoryService;

    @Value("${qiming.public-base-url:https://www.doudouteng.com/qiming}")
    private String publicBaseUrl;

    public record LeadRequest(String name, String phone, String childName, String age,
                              String note, String scanId, String contactToken) {
    }

    @GetMapping("/{code}")
    public Result<Map<String, Object>> view(@PathVariable String code,
                                            @RequestParam(required = false) String scanId,
                                            @RequestParam(required = false) String preview,
                                            HttpServletRequest request) {
        MktChannel channel = activeChannel(code);
        boolean isPreview = "1".equals(preview) || "true".equalsIgnoreCase(preview);
        if (!isPreview) {
            recordScan(channel, scanId, request);
        }
        Map<String, Object> view = channelView(channel, isPreview);
        view.put("scanCount", channel.getScanCount() == null ? 0 : channel.getScanCount());
        view.put("leadCount", leadMapper.selectCount(new LambdaQueryWrapper<Lead>()
                .eq(Lead::getOrgId, channel.getOrgId())
                .eq(Lead::getChannelCode, channel.getCode())
                .eq(Lead::getDeleted, 0)));
        view.put("preview", isPreview);
        return Result.ok(view);
    }

    /**
     * 落地页二维码：印在物料上的码，扫码进入本页并统计
     */
    @GetMapping(value = "/{code}/qr.png", produces = MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<byte[]> qr(@PathVariable String code) {
        MktChannel channel = activeChannel(code);
        byte[] png = qrCodeService.png(shareUrl(channel), 720);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(1, TimeUnit.HOURS))
                .contentType(MediaType.IMAGE_PNG)
                .body(png);
    }

    /**
     * 顾问企微二维码：由企微客服链接现场生成图片，可直接长按识别添加
     */
    @GetMapping(value = "/{code}/wecom-qr.png", produces = MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<byte[]> wecomQr(@PathVariable String code) {
        MktChannel channel = activeChannel(code);
        if (channel.getQrUrl() == null || channel.getQrUrl().isBlank()) {
            throw new BizException("顾问企微二维码尚未生成，请先留电话由顾问联系您");
        }
        byte[] png = qrCodeService.png(channel.getQrUrl(), 720);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(30, TimeUnit.MINUTES))
                .contentType(MediaType.IMAGE_PNG)
                .body(png);
    }

    @PostMapping("/{code}/leads")
    public Result<Map<String, Object>> submit(@PathVariable String code,
                                              @RequestBody LeadRequest request) {
        MktChannel channel = activeChannel(code);
        String name = clip(request.name(), 20);
        if (name == null || name.isBlank()) {
            throw new BizException("请填写您的称呼");
        }
        String phone = request.phone() == null ? "" : request.phone().trim().replace(" ", "");
        if (!PHONE.matcher(phone).matches()) {
            throw new BizException("请填写正确的手机号");
        }
        Result<Map<String, Object>> boundContact = bindContactFromLanding(channel, request, name, phone);
        if (boundContact != null) {
            return boundContact;
        }
        Lead existing = findLeadByPhone(channel.getOrgId(), phone);
        if (existing != null) {
            LocalDateTime now = LocalDateTime.now();
            // 命中历史号码时，本次提交的最新号码作为主号码，旧号码进入历史号码列表并记录变更时间
            updatePrimaryPhone(existing, phone, "H5 再次留资", now);
            // 老家长扫新渠道：不重复建线索，但补记渠道触点，保证渠道归因与转化统计完整
            if (existing.getChannelCode() == null || existing.getChannelCode().isBlank()) {
                existing.setChannelCode(channel.getCode());
            }
            boolean ownerChanged = false;
            if (existing.getOwnerId() == null && channel.getOwnerId() != null) {
                existing.setOwnerId(channel.getOwnerId());
                ownerChanged = true;
            }
            if (existing.getCampusId() == null && channel.getCampusId() != null) {
                existing.setCampusId(channel.getCampusId());
            }
            String touch = "再次扫码渠道：" + channel.getName()
                    + "（" + phoneHistoryService.formatTime(now) + "）";
            existing.setRemark(phoneHistoryService.appendRemark(existing.getRemark(), touch));
            existing.setUpdatedAt(now);
            leadMapper.updateById(existing);
            // 负责人从「无」变成渠道顾问：补交接基线，历史聊天不算新负责人的未读
            if (ownerChanged) {
                readService.onOwnerChanged(existing.getOrgId(), existing.getExternalUserId(),
                        existing.getOwnerId(), "CHANNEL", LocalDateTime.now());
            }
            markConverted(channel, request.scanId(), existing.getId());
            log.info("channel touch recorded channel={}, leadId={}", channel.getCode(), existing.getId());
            return Result.ok(Map.of("duplicate", true, "leadId", existing.getId(),
                    "message", "您的信息已经收到，顾问会尽快与您联系"));
        }

        Lead lead = new Lead();
        lead.setOrgId(channel.getOrgId());
        lead.setCampusId(channel.getCampusId());
        String childName = clip(request.childName(), 30);
        lead.setChildName(childName == null || childName.isBlank() ? "新线索" : childName);
        lead.setParentName(name);
        lead.setPhone(phone);
        lead.setSource("渠道活码 · " + channel.getName());
        lead.setStage("NEW");
        lead.setIntentLevel("B");
        lead.setIntentScore(60);
        lead.setOwnerId(channel.getOwnerId());
        StringBuilder remark = new StringBuilder("家长扫码留资，来源渠道：").append(channel.getName());
        if (request.age() != null && !request.age().isBlank()) {
            remark.append("；孩子年龄：").append(clip(request.age(), 12));
        }
        if (request.note() != null && !request.note().isBlank()) {
            remark.append("；留言：").append(clip(request.note(), 120));
        }
        lead.setRemark(remark.toString());
        lead.setChannelCode(channel.getCode());
        lead.setDeleted(0);
        lead.setCreatedAt(LocalDateTime.now());
        lead.setUpdatedAt(LocalDateTime.now());
        leadMapper.insert(lead);
        // 渠道活码首次挂负责人：客户已有企微会话时补交接基线
        readService.onOwnerChanged(lead.getOrgId(), lead.getExternalUserId(), lead.getOwnerId(),
                "CHANNEL", LocalDateTime.now());

        channel.setLeadCount((channel.getLeadCount() == null ? 0 : channel.getLeadCount()) + 1);
        channelMapper.updateById(channel);
        markConverted(channel, request.scanId(), lead.getId());
        log.info("channel lead captured channel={}, leadId={}", channel.getCode(), lead.getId());
        return Result.ok(Map.of("duplicate", false, "leadId", lead.getId(),
                "message", "留资成功，顾问会尽快联系您"));
    }

    /**
     * 加企微好友欢迎语 H5 回填：URL 带 cc=publicToken 时，把手机号 / 称呼合并到该客户对应的线索，
     * 不重复新建线索；企业微信加好友本身不返回手机号，只有 H5 表单能补全。
     */
    private Result<Map<String, Object>> bindContactFromLanding(MktChannel channel, LeadRequest request,
                                                                String name, String phone) {
        String token = request.contactToken() == null ? "" : request.contactToken().trim();
        if (token.isEmpty()) {
            return null;
        }
        // cc 是客户级匿名令牌：同一机构内任意渠道落地页都可用它把手机号回填到该客户关系，避免重复建线索
        com.qiming.ai.entity.WecomCustomerContact contact = customerContactMapper.selectOne(
                new LambdaQueryWrapper<com.qiming.ai.entity.WecomCustomerContact>()
                        .eq(com.qiming.ai.entity.WecomCustomerContact::getOrgId, channel.getOrgId())
                        .eq(com.qiming.ai.entity.WecomCustomerContact::getPublicToken, token)
                        .last("limit 1"));
        if (contact == null) {
            return null;
        }
        LocalDateTime now = LocalDateTime.now();
        Lead lead = contact.getLeadId() == null ? null : leadMapper.selectById(contact.getLeadId());
        boolean created = false;
        if (lead == null || (lead.getDeleted() != null && lead.getDeleted() != 0)) {
            lead = new Lead();
            lead.setOrgId(channel.getOrgId());
            lead.setCampusId(channel.getCampusId());
            String childName = clip(request.childName(), 30);
            lead.setChildName(childName == null || childName.isBlank() ? "微信客户" : childName);
            lead.setParentName(name);
            lead.setPhone(phone);
            lead.setSource("企微客户 · " + channel.getName());
            lead.setStage("NEW");
            lead.setIntentLevel("C");
            lead.setIntentScore(55);
            lead.setOwnerId(contact.getStaffId() != null ? contact.getStaffId() : channel.getOwnerId());
            lead.setRemark("加企微好友后通过 H5 表单补全手机号，渠道：" + channel.getName());
            lead.setChannelCode(channel.getCode());
            lead.setExternalUserId(contact.getExternalUserId());
            lead.setDeleted(0);
            lead.setCreatedAt(now);
            lead.setUpdatedAt(now);
            leadMapper.insert(lead);
            created = true;
            readService.onOwnerChanged(lead.getOrgId(), lead.getExternalUserId(), lead.getOwnerId(),
                    "CHANNEL", now);
        } else {
            String oldParent = safe(lead.getParentName()).trim();
            String oldChild = safe(lead.getChildName()).trim();
            String oldPhone = safe(lead.getPhone()).trim();
            String childName = clip(request.childName(), 30);
            List<String> changes = new ArrayList<>();
            // 称呼、孩子信息以最新提交为准，同时把修改前的值记录到备注，保证可追溯
            if (placeholderParent(oldParent)) {
                lead.setParentName(name);
            } else if (!oldParent.equals(name)) {
                lead.setParentName(name);
                changes.add("家长称呼变更：「" + oldParent + "」→「" + name + "」");
            }
            if (childName != null && !childName.isBlank()) {
                if (placeholderChild(oldChild)) {
                    lead.setChildName(childName);
                } else if (!oldChild.equals(childName)) {
                    lead.setChildName(childName);
                    changes.add("孩子称呼变更：「" + oldChild + "」→「" + childName + "」");
                }
            }
            if (!phone.equals(oldPhone)) {
                updatePrimaryPhone(lead, phone, "H5 重复提交", now);
            }
            if (!changes.isEmpty()) {
                String note = "H5 重复提交（" + phoneHistoryService.formatTime(now) + "）："
                        + String.join("；", changes);
                lead.setRemark(phoneHistoryService.appendRemark(lead.getRemark(), note));
            }
            if (lead.getOwnerId() == null && contact.getStaffId() != null) {
                lead.setOwnerId(contact.getStaffId());
            }
            if (!"SIGNED".equalsIgnoreCase(lead.getStage()) && !"LOST".equalsIgnoreCase(lead.getStage())) {
                lead.setStage("NEW");
            }
            lead.setUpdatedAt(now);
            leadMapper.updateById(lead);
        }
        contact.setLeadId(lead.getId());
        contact.setPhone(phone);
        if (contact.getChannelId() == null) {
            contact.setChannelId(channel.getId());
        }
        if (contact.getChannelCode() == null || contact.getChannelCode().isBlank()) {
            contact.setChannelCode(channel.getCode());
        }
        if (contact.getName() == null || contact.getName().isBlank()) {
            contact.setName(name);
        }
        contact.setUpdatedAt(now);
        customerContactMapper.updateById(contact);
        if (created) {
            channel.setLeadCount((channel.getLeadCount() == null ? 0 : channel.getLeadCount()) + 1);
            channelMapper.updateById(channel);
        }
        markConverted(channel, request.scanId(), lead.getId());
        log.info("channel wecom contact lead filled channel={} leadId={} contactId={}",
                channel.getCode(), lead.getId(), contact.getId());
        return Result.ok(Map.of("duplicate", !created, "leadId", lead.getId(),
                "message", "提交成功，顾问会尽快与您联系"));
    }

    /**
     * 按手机号匹配线索：同时匹配当前主号码与历史号码，历史号码再次提交时可以找回原线索
     */
    private Lead findLeadByPhone(Long orgId, String phone) {
        return leadMapper.selectOne(new LambdaQueryWrapper<Lead>()
                .eq(Lead::getOrgId, orgId)
                .eq(Lead::getDeleted, 0)
                .and(w -> w.eq(Lead::getPhone, phone).or().like(Lead::getPhoneHistory, phone))
                .orderByDesc(Lead::getId)
                .last("limit 1"));
    }

    /** 最新提交的号码作为主号码，旧号码写入 phone_history 并在备注记录旧号码、新号码与时间 */
    private void updatePrimaryPhone(Lead lead, String newPhone, String source, LocalDateTime now) {
        String oldPhone = safe(lead.getPhone()).trim();
        String target = safe(newPhone).trim();
        if (target.isEmpty() || oldPhone.equals(target)) {
            return;
        }
        lead.setPhoneHistory(phoneHistoryService.recordChange(
                lead.getPhoneHistory(), oldPhone, target, source, now));
        if (!oldPhone.isEmpty()) {
            lead.setRemark(phoneHistoryService.appendRemark(lead.getRemark(),
                    phoneHistoryService.phoneChangeRemark(oldPhone, target, source, now)));
        }
        lead.setPhone(target);
    }

    private boolean placeholderParent(String value) {
        String text = safe(value).trim();
        return text.isEmpty() || "待补充".equals(text);
    }

    private boolean placeholderChild(String value) {
        String text = safe(value).trim();
        return text.isEmpty() || "新线索".equals(text) || text.startsWith("微信客户");
    }

    private MktChannel activeChannel(String code) {
        if (code == null || code.isBlank()) {
            throw new BizException("渠道码缺失");
        }
        MktChannel channel = channelMapper.selectOne(new LambdaQueryWrapper<MktChannel>()
                .eq(MktChannel::getCode, code.trim().toUpperCase()).last("limit 1"));
        if (channel == null) {
            throw new BizException("渠道不存在或已下线");
        }
        if (!"ACTIVE".equalsIgnoreCase(channel.getStatus())) {
            throw new BizException("该渠道已停用，请联系顾问");
        }
        return channel;
    }

    private void recordScan(MktChannel channel, String scanId, HttpServletRequest request) {
        try {
            if (scanId != null && !scanId.isBlank()) {
                Long exists = scanMapper.selectCount(new LambdaQueryWrapper<MktChannelScan>()
                        .eq(MktChannelScan::getOrgId, channel.getOrgId())
                        .eq(MktChannelScan::getChannelId, channel.getId())
                        .eq(MktChannelScan::getScanId, scanId.trim()));
                if (exists != null && exists > 0) {
                    return;
                }
            }
            MktChannelScan scan = new MktChannelScan();
            scan.setOrgId(channel.getOrgId());
            scan.setChannelId(channel.getId());
            scan.setCode(channel.getCode());
            scan.setScanId(clip(scanId, 64));
            scan.setIp(clientIp(request));
            scan.setUserAgent(clip(request.getHeader("User-Agent"), 280));
            scan.setCreatedAt(LocalDateTime.now());
            scanMapper.insert(scan);
            channel.setScanCount((channel.getScanCount() == null ? 0 : channel.getScanCount()) + 1);
            channelMapper.updateById(channel);
        } catch (Exception e) {
            log.warn("channel scan record failed: {}", e.getMessage());
        }
    }

    private void markConverted(MktChannel channel, String scanId, Long leadId) {
        if (scanId == null || scanId.isBlank()) {
            return;
        }
        try {
            MktChannelScan scan = scanMapper.selectOne(new LambdaQueryWrapper<MktChannelScan>()
                    .eq(MktChannelScan::getChannelId, channel.getId())
                    .eq(MktChannelScan::getScanId, scanId.trim())
                    .orderByDesc(MktChannelScan::getId).last("limit 1"));
            if (scan != null) {
                scan.setConvertedLeadId(leadId);
                scanMapper.updateById(scan);
            }
        } catch (Exception e) {
            log.warn("channel scan convert mark failed: {}", e.getMessage());
        }
    }

    private Map<String, Object> channelView(MktChannel channel, boolean preview) {
        Org org = orgMapper.selectById(channel.getOrgId());
        Campus campus = channel.getCampusId() == null ? null : campusMapper.selectById(channel.getCampusId());
        // 加企微好友渠道：落地页展示实际接待员工（扫码真正添加的人），而不是渠道负责人；
        // 负责人与接待员工不是同一人时避免家长看到的顾问姓名 / 电话与真实添加人不一致
        SysUser servicer = channelServicer(channel);
        SysUser consultant = servicer != null ? servicer
                : (channel.getOwnerId() == null ? null : userMapper.selectById(channel.getOwnerId()));
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("code", channel.getCode());
        view.put("name", channel.getName());
        view.put("orgName", org == null ? "启明AI" : org.getName());
        view.put("orgCategory", org == null ? "" : Objects.toString(org.getCategory(), ""));
        view.put("orgPhone", org == null ? "" : Objects.toString(org.getContactPhone(), ""));
        view.put("campusName", campus == null ? "" : campus.getName());
        view.put("campusAddress", campus == null ? "" : Objects.toString(campus.getAddress(), ""));
        view.put("campusPhone", campus == null ? "" : Objects.toString(campus.getPhone(), ""));
        view.put("consultantName", consultant == null ? "课程顾问" : consultant.getName());
        view.put("consultantTitle", consultant == null ? "课程顾问" : Objects.toString(consultant.getTitle(), "课程顾问"));
        view.put("consultantPhone", consultant == null || consultant.getPhone() == null
                ? (org == null ? "" : Objects.toString(org.getContactPhone(), "")) : consultant.getPhone());
        view.put("qrUrl", channel.getQrUrl() == null ? "" : channel.getQrUrl());
        view.put("hasWecomQr", channel.getQrUrl() != null && !channel.getQrUrl().isBlank());
        view.put("wecomQrImageUrl", "/api/public/channels/" + channel.getCode() + "/wecom-qr.png");
        view.put("shareUrl", shareUrl(channel));
        view.put("preview", preview);
        return view;
    }

    /**
     * 加企微好友渠道的第一位接待员工（按 staffUserIds 顺序）；非企微好友渠道或员工已被删除时返回 null
     */
    private SysUser channelServicer(MktChannel channel) {
        if (channel == null || !"CUSTOMER_CONTACT".equalsIgnoreCase(channel.getContactType())
                || channel.getStaffUserIds() == null || channel.getStaffUserIds().isBlank()) {
            return null;
        }
        for (String raw : channel.getStaffUserIds().split(",")) {
            String userId = raw == null ? "" : raw.trim();
            if (userId.isEmpty()) {
                continue;
            }
            List<SysUser> users = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                    .eq(SysUser::getOrgId, channel.getOrgId())
                    .eq(SysUser::getWecomUserId, userId));
            if (!users.isEmpty()) {
                SysUser matched = users.stream().filter(u -> "ACTIVE".equalsIgnoreCase(u.getStatus())).findFirst()
                        .orElse(users.get(0));
                return matched;
            }
            // 兼容历史数据把接待员工存成平台员工 ID 的情况
            if (userId.matches("\\d+")) {
                try {
                    SysUser byId = userMapper.selectById(Long.valueOf(userId));
                    if (byId != null && Objects.equals(byId.getOrgId(), channel.getOrgId())) {
                        return byId;
                    }
                } catch (NumberFormatException ignored) {
                    // 非数字账号按企微成员账号处理
                }
            }
        }
        return null;
    }

    private String shareUrl(MktChannel channel) {
        return trimSlash(publicBaseUrl) + "/c/" + channel.getCode();
    }

    private String clientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }

    private static String clip(String value, int max) {
        if (value == null) {
            return null;
        }
        String text = value.trim();
        return text.length() <= max ? text : text.substring(0, max);
    }

    private static String trimSlash(String value) {
        if (value == null) {
            return "";
        }
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }
}
