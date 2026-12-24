package com.qiming.ai.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.ai.AiService;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.Campus;
import com.qiming.ai.entity.Lead;
import com.qiming.ai.entity.MktChannel;
import com.qiming.ai.entity.MktChannelScan;
import com.qiming.ai.entity.MktContent;
import com.qiming.ai.entity.MktGift;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.entity.WecomKf;
import com.qiming.ai.mapper.LeadMapper;
import com.qiming.ai.mapper.MktChannelMapper;
import com.qiming.ai.mapper.MktChannelScanMapper;
import com.qiming.ai.mapper.MktContentMapper;
import com.qiming.ai.mapper.MktGiftMapper;
import com.qiming.ai.mapper.SysUserMapper;
import com.qiming.ai.mapper.WecomKfMapper;
import com.qiming.ai.service.CampusService;
import com.qiming.ai.wecom.WecomCustomerService;
import com.qiming.ai.wecom.WecomService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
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

@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class MarketingController {

    private final MktContentMapper contentMapper;
    private final MktChannelMapper channelMapper;
    private final MktChannelScanMapper scanMapper;
    private final MktGiftMapper giftMapper;
    private final LeadMapper leadMapper;
    private final SysUserMapper userMapper;
    private final WecomKfMapper kfMapper;
    private final WecomService wecomService;
    private final WecomCustomerService wecomCustomerService;
    private final ScopeService scopeService;
    private final CampusService campusService;
    private final AiService aiService;

    @Value("${qiming.public-base-url:https://www.doudouteng.com/qiming}")
    private String publicBaseUrl;

    @GetMapping("/marketing/contents")
    public Result<List<MktContent>> list(@RequestParam(required = false) String status) {
        Long campus = scopeService.campusFilter();
        LambdaQueryWrapper<MktContent> query = new LambdaQueryWrapper<MktContent>()
                .eq(MktContent::getOrgId, UserContext.orgId())
                .eq(campus != null, MktContent::getCampusId, campus);
        if (status != null && !status.isBlank() && !"ALL".equals(status)) {
            query.eq(MktContent::getStatus, status);
        }
        query.orderByDesc(MktContent::getId);
        return Result.ok(contentMapper.selectList(query));
    }

    @PostMapping("/ai/marketing-script")
    public Result<Map<String, Object>> generate(@RequestBody Map<String, Object> body) {
        String topic = Objects.toString(body.get("topic"), "").trim();
        if (topic.isEmpty()) {
            throw new BizException("请填写选题");
        }
        return Result.ok(aiService.marketingScript(topic,
                Objects.toString(body.get("platform"), "抖音"),
                Objects.toString(body.get("contentType"), "VIDEO")));
    }

    @PostMapping("/marketing/contents")
    public Result<MktContent> save(@RequestBody Map<String, Object> body) {
        String title = Objects.toString(body.get("title"), "").trim();
        if (title.isEmpty()) {
            throw new BizException("请填写标题");
        }
        MktContent content = new MktContent();
        content.setOrgId(UserContext.orgId());
        content.setCampusId(campusService.currentCampusId());
        content.setTitle(title);
        content.setContentType(Objects.toString(body.get("contentType"), "VIDEO"));
        content.setPlatform(Objects.toString(body.get("platform"), "抖音"));
        content.setScript(Objects.toString(body.get("script"), ""));
        String videoUrl = Objects.toString(body.get("videoUrl"), "").trim();
        if (!videoUrl.isEmpty()) {
            if (!videoUrl.startsWith("/api/files/" + content.getOrgId() + "/")) {
                throw new BizException("视频地址不合法");
            }
            content.setVideoUrl(videoUrl);
        }
        String coverUrl = Objects.toString(body.get("coverUrl"), "").trim();
        if (!coverUrl.isEmpty()) {
            if (!coverUrl.startsWith("/api/files/" + content.getOrgId() + "/")) {
                throw new BizException("封面地址不合法");
            }
            content.setCoverUrl(coverUrl);
        }
        content.setStatus("QUEUE");
        content.setViews(0);
        content.setLikes(0);
        content.setCreatedAt(LocalDateTime.now());
        contentMapper.insert(content);
        return Result.ok(content);
    }

    @PutMapping("/marketing/contents/{id}/status")
    public Result<MktContent> updateStatus(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        MktContent content = requireContent(id);
        String status = Objects.toString(body.get("status"), "");
        if (!List.of("QUEUE", "PRODUCING", "PUBLISHED").contains(status)) {
            throw new BizException("状态不合法");
        }
        content.setStatus(status);
        if ("PUBLISHED".equals(status) && content.getPublishDate() == null) {
            content.setPublishDate(LocalDate.now());
        }
        if (body.get("publishUrl") != null) {
            content.setPublishUrl(Objects.toString(body.get("publishUrl"), ""));
        }
        contentMapper.updateById(content);
        return Result.ok(content);
    }

    /**
     * 发布后回填真实播放/点赞数据，形成「生成 → 发布 → 复盘」闭环
     */
    @PutMapping("/marketing/contents/{id}/metrics")
    public Result<MktContent> metrics(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        MktContent content = requireContent(id);
        Integer views = toInt(body.get("views"));
        Integer likes = toInt(body.get("likes"));
        if (views != null) {
            content.setViews(Math.max(0, views));
        }
        if (likes != null) {
            content.setLikes(Math.max(0, likes));
        }
        contentMapper.updateById(content);
        return Result.ok(content);
    }

    // ==================== 渠道活码 ====================

    @GetMapping("/marketing/channels")
    public Result<List<Map<String, Object>>> channels() {
        List<Lead> leads = orgLeads();
        return Result.ok(channelRows(leads));
    }

    public record ChannelRequest(String name, String code, String type, Long ownerId,
                                 java.math.BigDecimal cost, String openKfId,
                                 String contactType, List<Long> staffIds,
                                 String welcomeText, String welcomeLink) {
    }

    /**
     * 加企微好友渠道可选接待员工（已填写企业微信成员账号的在职员工）
     */
    @GetMapping("/marketing/channels/wecom-staff-options")
    public Result<List<Map<String, Object>>> wecomStaffOptions() {
        return Result.ok(wecomCustomerService.channelStaffOptions(UserContext.orgId()));
    }

    /**
     * 新建专属渠道：每个顾问/每个投放入口一个码，进来的人自动归属该渠道
     */
    @PostMapping("/marketing/channels")
    public Result<Map<String, Object>> createChannel(@RequestBody ChannelRequest request) {
        if (scopeService.isParent() || scopeService.isTeacher()) {
            throw new BizException(403, "仅校长、招生顾问可维护渠道");
        }
        String name = request.name() == null ? "" : request.name().trim();
        if (name.isEmpty()) {
            throw new BizException("请填写渠道名称");
        }
        String code = normalizeCode(request.code());
        MktChannel exists = channelMapper.selectOne(new LambdaQueryWrapper<MktChannel>()
                .eq(MktChannel::getOrgId, UserContext.orgId())
                .eq(MktChannel::getCode, code).last("limit 1"));
        if (exists != null) {
            throw new BizException("渠道码已存在：" + code);
        }
        MktChannel channel = new MktChannel();
        channel.setOrgId(UserContext.orgId());
        channel.setCampusId(campusService.currentCampusId());
        channel.setName(name);
        channel.setCode(code);
        channel.setType(request.type() == null || request.type().isBlank() ? "QR" : request.type());
        channel.setScene(code);
        channel.setOpenKfId(normalizeKf(UserContext.orgId(), request.openKfId()));
        String contactType = normalizeContactType(request.contactType());
        // 加企微好友渠道：未单独指定负责人时默认联动首位接待员工，避免落地页顾问与实际添加人不一致
        Long ownerId = request.ownerId();
        if (ownerId == null && "CUSTOMER_CONTACT".equals(contactType)
                && request.staffIds() != null && !request.staffIds().isEmpty()) {
            ownerId = request.staffIds().get(0);
        }
        channel.setOwnerId(ownerId == null ? UserContext.userId() : ownerId);
        channel.setContactType(contactType);
        applyCustomerContactFields(channel, contactType, request.staffIds(), request.welcomeText(), request.welcomeLink());
        channel.setScanCount(0);
        channel.setLeadCount(0);
        channel.setSignedCount(0);
        channel.setCost(request.cost() == null ? java.math.BigDecimal.ZERO : request.cost());
        channel.setStatus("ACTIVE");
        channel.setCreatedAt(LocalDateTime.now());
        channel.setQrUrl(generateQr(channel));
        channelMapper.insert(channel);
        return Result.ok(Map.of("id", channel.getId(), "code", code,
                "qrUrl", channel.getQrUrl() == null ? "" : channel.getQrUrl()));
    }

    @PostMapping("/marketing/channels/{id}/qrcode")
    public Result<Map<String, Object>> channelQr(@PathVariable Long id) {
        MktChannel channel = requireChannel(id);
        String url = generateQr(channel);
        channel.setQrUrl(url);
        channelMapper.updateById(channel);
        return Result.ok(Map.of("qrUrl", url == null ? "" : url));
    }

    @PutMapping("/marketing/channels/{id}")
    public Result<Map<String, Object>> updateChannel(@PathVariable Long id,
                                                     @RequestBody Map<String, Object> body) {
        if (scopeService.isParent() || scopeService.isTeacher()) {
            throw new BizException(403, "仅校长、招生顾问可维护渠道");
        }
        MktChannel channel = requireChannel(id);
        boolean needRegenerate = false;
        Object name = body.get("name");
        if (name != null) {
            String value = String.valueOf(name).trim();
            if (value.isEmpty()) {
                throw new BizException("渠道名称不能为空");
            }
            channel.setName(value);
        }
        Object code = body.get("code");
        if (code != null && !String.valueOf(code).isBlank()) {
            String next = normalizeCode(String.valueOf(code));
            if (!next.equalsIgnoreCase(channel.getCode())) {
                MktChannel exists = channelMapper.selectOne(new LambdaQueryWrapper<MktChannel>()
                        .eq(MktChannel::getOrgId, UserContext.orgId())
                        .eq(MktChannel::getCode, next).last("limit 1"));
                if (exists != null && !Objects.equals(exists.getId(), channel.getId())) {
                    throw new BizException("渠道码已存在：" + next);
                }
                channel.setCode(next);
                channel.setScene(next);
                // 渠道码变了，旧二维码作废，按新码重新生成
                needRegenerate = true;
            }
        }
        if (body.containsKey("openKfId")) {
            String nextKf = normalizeKf(UserContext.orgId(), Objects.toString(body.get("openKfId"), ""));
            if (!Objects.equals(nextKf, channel.getOpenKfId())) {
                // 切换绑定客服后旧顾问码失效，按新客服重新生成
                channel.setOpenKfId(nextKf);
                needRegenerate = true;
            }
        }
        if (body.containsKey("ownerId")) {
            Object owner = body.get("ownerId");
            boolean blank = owner == null || String.valueOf(owner).isBlank() || "null".equals(String.valueOf(owner));
            channel.setOwnerId(blank ? UserContext.userId() : Long.valueOf(String.valueOf(owner)));
        }
        Object type = body.get("type");
        if (type != null && !String.valueOf(type).isBlank()) {
            channel.setType(String.valueOf(type));
        }
        boolean contactConfigChanged = false;
        if (channel.getContactType() == null || channel.getContactType().isBlank()) {
            channel.setContactType("KF");
        }
        if (body.containsKey("contactType")) {
            String nextType = normalizeContactType(Objects.toString(body.get("contactType"), ""));
            if (!Objects.equals(nextType, channel.getContactType())) {
                channel.setContactType(nextType);
                contactConfigChanged = true;
                if ("CUSTOMER_CONTACT".equals(nextType)
                        && (channel.getStaffUserIds() == null || channel.getStaffUserIds().isBlank())) {
                    channel.setStaffUserIds(resolveStaffWecomIds(UserContext.orgId(), List.of(), channel.getOwnerId()));
                }
                if (!"CUSTOMER_CONTACT".equals(nextType)) {
                    channel.setStaffUserIds(null);
                }
            }
        }
        if ("CUSTOMER_CONTACT".equals(channel.getContactType())
                && (body.containsKey("staffIds") || body.containsKey("welcomeText") || body.containsKey("welcomeLink"))) {
            List<Long> staffIds = parseStaffIds(body.get("staffIds"));
            String nextWelcomeText = body.containsKey("welcomeText")
                    ? Objects.toString(body.get("welcomeText"), "").trim() : channel.getWelcomeText();
            String nextWelcomeLink = body.containsKey("welcomeLink")
                    ? Objects.toString(body.get("welcomeLink"), "").trim() : channel.getWelcomeLink();
            validateWelcomeLink(nextWelcomeLink);
            String nextStaff = resolveStaffWecomIds(UserContext.orgId(), staffIds, channel.getOwnerId());
            if (!Objects.equals(nextStaff, channel.getStaffUserIds())) {
                contactConfigChanged = true;
            }
            if (!Objects.equals(nextWelcomeText, channel.getWelcomeText())
                    || !Objects.equals(nextWelcomeLink, channel.getWelcomeLink())) {
                contactConfigChanged = true;
            }
            channel.setStaffUserIds(nextStaff);
            channel.setWelcomeText(nextWelcomeText);
            channel.setWelcomeLink(nextWelcomeLink);
        }
        if (contactConfigChanged) {
            needRegenerate = true;
        }
        Object status = body.get("status");
        if (status != null) {
            channel.setStatus("ACTIVE".equalsIgnoreCase(String.valueOf(status)) ? "ACTIVE" : "OFF");
        }
        Object cost = body.get("cost");
        if (cost != null && !String.valueOf(cost).isBlank()) {
            try {
                channel.setCost(new java.math.BigDecimal(String.valueOf(cost).trim()));
            } catch (NumberFormatException e) {
                throw new BizException("投放成本请填写数字");
            }
        }
        if (needRegenerate) {
            if (!"CUSTOMER_CONTACT".equalsIgnoreCase(channel.getContactType())) {
                // 从加企微好友切回微信客服时清理旧的客户联系配置
                wecomCustomerService.deleteContactWayBestEffort(UserContext.orgId(), channel.getContactWayConfigId());
                channel.setContactWayConfigId(null);
            }
            channel.setQrUrl(generateQr(channel));
        }
        channelMapper.updateById(channel);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", channel.getId());
        result.put("status", channel.getStatus());
        return Result.ok(result);
    }

    /**
     * 删除渠道：真正移除记录，渠道码不再可用；已产生的线索仍保留渠道来源
     */
    @DeleteMapping("/marketing/channels/{id}")
    public Result<Map<String, Object>> deleteChannel(@PathVariable Long id) {
        if (scopeService.isParent() || scopeService.isTeacher()) {
            throw new BizException(403, "仅校长、招生顾问可维护渠道");
        }
        MktChannel channel = requireChannel(id);
        channelMapper.deleteById(channel.getId());
        return Result.ok(Map.of("id", channel.getId()));
    }

    // ==================== 礼品与体验课 ====================

    @GetMapping("/marketing/gifts")
    public Result<List<Map<String, Object>>> gifts() {
        Long campus = scopeService.campusFilter();
        return Result.ok(giftMapper.selectList(new LambdaQueryWrapper<MktGift>()
                        .eq(MktGift::getOrgId, UserContext.orgId())
                        .eq(campus != null, MktGift::getCampusId, campus)
                        .orderByDesc(MktGift::getId)).stream()
                .map(this::giftView).toList());
    }

    public record GiftRequest(String name, String type, String valueText, Integer stock, String description) {
    }

    @PostMapping("/marketing/gifts")
    public Result<Map<String, Object>> createGift(@RequestBody GiftRequest request) {
        requireMarketingManager();
        String name = request.name() == null ? "" : request.name().trim();
        if (name.isEmpty()) {
            throw new BizException("请填写礼品/体验课名称");
        }
        MktGift gift = new MktGift();
        gift.setOrgId(UserContext.orgId());
        gift.setCampusId(campusService.currentCampusId());
        gift.setName(name);
        gift.setType(request.type() == null || request.type().isBlank() ? "GIFT" : request.type());
        gift.setValueText(request.valueText());
        gift.setStock(request.stock() == null ? 0 : Math.max(0, request.stock()));
        gift.setDescription(request.description());
        gift.setStatus("ACTIVE");
        gift.setCreatedAt(LocalDateTime.now());
        giftMapper.insert(gift);
        return Result.ok(giftView(gift));
    }

    @PutMapping("/marketing/gifts/{id}")
    public Result<Map<String, Object>> updateGift(@PathVariable Long id,
                                                  @RequestBody GiftRequest request) {
        requireMarketingManager();
        MktGift gift = requireGift(id);
        if (request.name() != null && !request.name().isBlank()) gift.setName(request.name().trim());
        if (request.type() != null && !request.type().isBlank()) gift.setType(request.type());
        if (request.valueText() != null) gift.setValueText(request.valueText());
        if (request.stock() != null) gift.setStock(Math.max(0, request.stock()));
        if (request.description() != null) gift.setDescription(request.description());
        giftMapper.updateById(gift);
        return Result.ok(giftView(gift));
    }

    @DeleteMapping("/marketing/gifts/{id}")
    public Result<Map<String, Object>> deleteGift(@PathVariable Long id) {
        requireMarketingManager();
        MktGift gift = requireGift(id);
        gift.setStatus("OFF");
        giftMapper.updateById(gift);
        return Result.ok(Map.of("id", gift.getId()));
    }

    /**
     * 按意向等级推荐礼品 / 体验课 / 营销内容，给出可以直接发家长的话术
     */
    @PostMapping("/marketing/gifts/recommend")
    public Result<Map<String, Object>> recommendGift(@RequestBody Map<String, Object> body) {
        Long leadId = body.get("leadId") == null ? null : Long.valueOf(String.valueOf(body.get("leadId")));
        if (leadId == null) {
            throw new BizException("请先选择线索");
        }
        Lead lead = leadMapper.selectById(leadId);
        if (lead == null || !Objects.equals(lead.getOrgId(), UserContext.orgId())) {
            throw new BizException("线索不存在");
        }
        String level = lead.getIntentLevel() == null ? "C" : lead.getIntentLevel();
        List<String> preferred = switch (level) {
            case "A" -> List.of("TRIAL_COURSE", "GIFT", "DISCOUNT");
            case "B" -> List.of("TRIAL_COURSE", "DOC", "GIFT");
            default -> List.of("VIDEO", "DOC", "TRIAL_COURSE");
        };
        List<MktGift> all = giftMapper.selectList(new LambdaQueryWrapper<MktGift>()
                .eq(MktGift::getOrgId, UserContext.orgId())
                .eq(lead.getCampusId() != null, MktGift::getCampusId,
                        lead.getCampusId() == null ? null : lead.getCampusId())
                .eq(MktGift::getStatus, "ACTIVE")
                .orderByAsc(MktGift::getId));
        List<MktGift> matched = all.stream()
                .filter(g -> preferred.contains(g.getType()))
                .filter(g -> g.getStock() == null || g.getStock() > 0)
                .limit(3).toList();
        if (matched.isEmpty()) {
            matched = all.stream().limit(3).toList();
        }
        List<Map<String, Object>> items = new ArrayList<>();
        for (MktGift gift : matched) {
            Map<String, Object> item = giftView(gift);
            item.put("reason", recommendReason(level, gift));
            items.add(item);
        }
        String child = lead.getChildName() == null || lead.getChildName().isBlank() ? "孩子" : lead.getChildName();
        String first = items.isEmpty() ? "一次免费体验课" : String.valueOf(items.get(0).get("name"));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("level", level);
        result.put("intentScore", lead.getIntentScore() == null || lead.getIntentScore() == 0
                ? switch (level) {
                    case "A" -> 80;
                    case "B" -> 65;
                    case "D" -> 25;
                    default -> 45;
                }
                : lead.getIntentScore());
        result.put("items", items);
        result.put("script", child + "家长您好，结合" + child + "现在的情况，我给您申请了「" + first
                + "」，不占课时也不收费，这周带孩子来体验一次就能感受到差别，您看周六上午还是周日下午方便？");
        result.put("source", "RULE");
        return Result.ok(result);
    }

    // ==================== 营销数据 ====================

    @GetMapping("/marketing/overview")
    public Result<Map<String, Object>> overview() {
        List<Lead> leads = orgLeads();
        long publicCount = leads.stream().filter(l -> l.getOwnerId() == null).count();
        LocalDateTime monthStart = LocalDate.now().withDayOfMonth(1).atStartOfDay();
        long monthNew = leads.stream().filter(l -> l.getCreatedAt() != null
                && !l.getCreatedAt().isBefore(monthStart)).count();
        long signed = leads.stream().filter(l -> "SIGNED".equals(l.getStage())).count();
        double rate = leads.isEmpty() ? 0 : Math.round(signed * 1000.0 / leads.size()) / 10.0;

        Map<String, Long> intent = new LinkedHashMap<>();
        for (String level : List.of("A", "B", "C", "D")) {
            intent.put(level, leads.stream()
                    .filter(l -> level.equals(l.getIntentLevel() == null ? "C" : l.getIntentLevel()))
                    .count());
        }

        Map<Long, SysUser> users = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getOrgId, UserContext.orgId())).stream()
                .collect(Collectors.toMap(SysUser::getId, Function.identity()));
        Map<Long, List<Lead>> byOwner = leads.stream()
                .filter(l -> l.getOwnerId() != null)
                .collect(Collectors.groupingBy(Lead::getOwnerId));
        List<Map<String, Object>> leaderboard = new ArrayList<>();
        for (Map.Entry<Long, List<Lead>> entry : byOwner.entrySet()) {
            if (scopeService.isSales() && !Objects.equals(entry.getKey(), UserContext.userId())) {
                continue;
            }
            SysUser user = users.get(entry.getKey());
            List<Lead> owned = entry.getValue();
            long ownerSigned = owned.stream().filter(l -> "SIGNED".equals(l.getStage())).count();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("ownerId", entry.getKey());
            row.put("ownerName", user == null ? "顾问 " + entry.getKey() : user.getName());
            row.put("leads", owned.size());
            row.put("monthNew", owned.stream().filter(l -> l.getCreatedAt() != null
                    && !l.getCreatedAt().isBefore(monthStart)).count());
            row.put("signed", ownerSigned);
            row.put("rate", owned.isEmpty() ? 0 : Math.round(ownerSigned * 1000.0 / owned.size()) / 10.0);
            leaderboard.add(row);
        }
        leaderboard.sort((a, b) -> Long.compare((Long) b.get("signed"), (Long) a.get("signed")));

        long todayFollow = leads.stream()
                .filter(l -> l.getNextFollowDate() != null
                        && !l.getNextFollowDate().isAfter(LocalDate.now())
                        && !List.of("SIGNED", "LOST").contains(l.getStage()))
                .count();

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("total", leads.size());
        summary.put("publicCount", publicCount);
        summary.put("monthNew", monthNew);
        summary.put("signed", signed);
        summary.put("rate", rate);
        summary.put("todayFollow", todayFollow);
        summary.put("intent", intent);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("summary", summary);
        result.put("channels", channelRows(leads));
        result.put("leaderboard", leaderboard);
        return Result.ok(result);
    }

    private List<Lead> orgLeads() {
        Long campus = scopeService.campusFilter();
        return leadMapper.selectList(new LambdaQueryWrapper<Lead>()
                .eq(Lead::getOrgId, UserContext.orgId())
                .eq(Lead::getDeleted, 0)
                .eq(campus != null, Lead::getCampusId, campus));
    }

    private List<Map<String, Object>> channelRows(List<Lead> leads) {
        Long campus = scopeService.campusFilter();
        List<MktChannel> channels = channelMapper.selectList(new LambdaQueryWrapper<MktChannel>()
                .eq(MktChannel::getOrgId, UserContext.orgId())
                .eq(campus != null, MktChannel::getCampusId, campus)
                .orderByDesc(MktChannel::getId));
        Map<Long, SysUser> users = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getOrgId, UserContext.orgId())).stream()
                .collect(Collectors.toMap(SysUser::getId, Function.identity()));
        Map<String, SysUser> usersByWecom = users.values().stream()
                .filter(u -> u.getWecomUserId() != null && !u.getWecomUserId().isBlank())
                .collect(Collectors.toMap(u -> u.getWecomUserId().trim(), Function.identity(), (a, b) -> a));
        Map<Long, String> campusNames = campusService.list(UserContext.orgId()).stream()
                .collect(Collectors.toMap(Campus::getId, Campus::getName));
        Map<String, String> kfNames = kfMapper.selectList(new LambdaQueryWrapper<WecomKf>()
                        .eq(WecomKf::getOrgId, UserContext.orgId())).stream()
                .collect(Collectors.toMap(WecomKf::getOpenKfId,
                        kf -> kf.getName() == null || kf.getName().isBlank() ? kf.getOpenKfId() : kf.getName(),
                        (a, b) -> a));
        Map<Long, Long> todayScans = scanMapper.selectList(new LambdaQueryWrapper<MktChannelScan>()
                        .eq(MktChannelScan::getOrgId, UserContext.orgId())
                        .ge(MktChannelScan::getCreatedAt, LocalDate.now().atStartOfDay())).stream()
                .collect(Collectors.groupingBy(MktChannelScan::getChannelId, Collectors.counting()));
        String base = trimSlash(publicBaseUrl);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (MktChannel channel : channels) {
            List<Lead> related = leads.stream()
                    .filter(lead -> channel.getCode() != null && channel.getCode().equalsIgnoreCase(lead.getChannelCode()))
                    .toList();
            long signed = related.stream().filter(l -> "SIGNED".equals(l.getStage())).count();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", channel.getId());
            row.put("name", channel.getName());
            row.put("code", channel.getCode());
            row.put("type", channel.getType());
            row.put("status", channel.getStatus());
            row.put("qrUrl", channel.getQrUrl());
            row.put("openKfId", channel.getOpenKfId());
            row.put("contactType", channel.getContactType() == null || channel.getContactType().isBlank()
                    ? "KF" : channel.getContactType());
            row.put("staffUserIds", channel.getStaffUserIds() == null ? "" : channel.getStaffUserIds());
            row.put("welcomeText", channel.getWelcomeText() == null ? "" : channel.getWelcomeText());
            row.put("welcomeLink", channel.getWelcomeLink() == null ? "" : channel.getWelcomeLink());
            row.put("kfName", "CUSTOMER_CONTACT".equalsIgnoreCase(channel.getContactType())
                    ? "加企微好友" : (channel.getOpenKfId() == null || channel.getOpenKfId().isBlank()
                    ? "默认客服" : kfNames.getOrDefault(channel.getOpenKfId(), channel.getOpenKfId())));
            row.put("ownerId", channel.getOwnerId());
            row.put("campusId", channel.getCampusId());
            row.put("campusName", campusNames.getOrDefault(channel.getCampusId(), "总部"));
            row.put("scanCount", channel.getScanCount() == null ? 0 : channel.getScanCount());
            row.put("scanToday", todayScans.getOrDefault(channel.getId(), 0L));
            row.put("publicUrl", base + "/c/" + channel.getCode());
            row.put("qrImageUrl", base + "/api/public/channels/" + channel.getCode() + "/qr.png");
            row.put("wecomQrImageUrl", base + "/api/public/channels/" + channel.getCode() + "/wecom-qr.png");
            SysUser owner = users.get(channel.getOwnerId());
            row.put("ownerName", owner == null ? "" : owner.getName());
            row.put("ownerTitle", owner == null ? "" : Objects.toString(owner.getTitle(), ""));
            row.put("ownerPhone", owner == null ? "" : Objects.toString(owner.getPhone(), ""));
            SysUser servicer = null;
            if ("CUSTOMER_CONTACT".equalsIgnoreCase(channel.getContactType())
                    && channel.getStaffUserIds() != null && !channel.getStaffUserIds().isBlank()) {
                for (String rawStaff : channel.getStaffUserIds().split(",")) {
                    String staffKey = rawStaff == null ? "" : rawStaff.trim();
                    SysUser matched = usersByWecom.get(staffKey);
                    if (matched == null && staffKey.matches("\\d+")) {
                        try {
                            matched = users.get(Long.valueOf(staffKey));
                        } catch (NumberFormatException ignored) {
                            matched = null;
                        }
                    }
                    if (matched != null) {
                        servicer = matched;
                        break;
                    }
                }
            }
            row.put("servicerName", servicer == null ? "" : servicer.getName());
            row.put("servicerTitle", servicer == null ? "" : Objects.toString(servicer.getTitle(), ""));
            row.put("servicerPhone", servicer == null ? "" : Objects.toString(servicer.getPhone(), ""));
            row.put("leadCount", related.size());
            row.put("signedCount", signed);
            row.put("cost", channel.getCost() == null ? java.math.BigDecimal.ZERO : channel.getCost());
            row.put("conversion", related.isEmpty() ? 0
                    : Math.round(signed * 1000.0 / related.size()) / 10.0);
            row.put("createdAt", channel.getCreatedAt());
            rows.add(row);
        }
        return rows;
    }

    private String generateQr(MktChannel channel) {
        if ("CUSTOMER_CONTACT".equalsIgnoreCase(channel.getContactType())) {
            List<String> wecomUserIds = splitIds(channel.getStaffUserIds());
            if (wecomUserIds.isEmpty()) {
                throw new BizException("请选择至少一位有企业微信成员账号的接待员工");
            }
            String oldConfigId = channel.getContactWayConfigId();
            Map<String, Object> created = wecomCustomerService.createContactWay(
                    UserContext.orgId(), channel.getCode(), wecomUserIds, channel.getName());
            String qrCode = Objects.toString(created.get("qrCode"), "");
            if (qrCode.isBlank()) {
                throw new BizException("企业微信未返回客户联系二维码");
            }
            String newConfigId = Objects.toString(created.get("configId"), "");
            if (oldConfigId != null && !oldConfigId.isBlank() && !oldConfigId.equals(newConfigId)) {
                wecomCustomerService.deleteContactWayBestEffort(UserContext.orgId(), oldConfigId);
            }
            channel.setContactWayConfigId(newConfigId);
            return qrCode;
        }
        try {
            // 绑定客服时按渠道指定 open_kfid 生成顾问企微码，未绑定则沿用企微对接配置里的默认客服
            return wecomService.contactWay(UserContext.orgId(), channel.getOpenKfId(), channel.getCode());
        } catch (Exception e) {
            // 企微未配置时先保存渠道，后续可在渠道页重新生成二维码
            return null;
        }
    }

    private String normalizeContactType(String raw) {
        return "CUSTOMER_CONTACT".equalsIgnoreCase(raw == null ? "" : raw.trim()) ? "CUSTOMER_CONTACT" : "KF";
    }

    private List<Long> parseStaffIds(Object raw) {
        List<Long> ids = new ArrayList<>();
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                if (item == null || String.valueOf(item).isBlank()) {
                    continue;
                }
                try {
                    ids.add(Long.valueOf(String.valueOf(item).trim()));
                } catch (NumberFormatException ignored) {
                    // 忽略非法员工 id
                }
            }
        } else if (raw != null && !String.valueOf(raw).isBlank()) {
            try {
                ids.add(Long.valueOf(String.valueOf(raw).trim()));
            } catch (NumberFormatException ignored) {
                // 忽略非法员工 id
            }
        }
        return ids;
    }

    private void applyCustomerContactFields(MktChannel channel, String contactType, List<Long> staffIds,
                                            String welcomeText, String welcomeLink) {
        if (!"CUSTOMER_CONTACT".equalsIgnoreCase(contactType)) {
            channel.setStaffUserIds(null);
            return;
        }
        channel.setStaffUserIds(resolveStaffWecomIds(UserContext.orgId(), staffIds, channel.getOwnerId()));
        channel.setWelcomeText(welcomeText == null ? "" : welcomeText.trim());
        String link = welcomeLink == null ? "" : welcomeLink.trim();
        validateWelcomeLink(link);
        channel.setWelcomeLink(link);
    }

    private void validateWelcomeLink(String welcomeLink) {
        if (welcomeLink != null && !welcomeLink.isBlank()
                && (!welcomeLink.matches("^https?://[^\\s]+$") || welcomeLink.length() > 500)) {
            throw new BizException("欢迎语链接必须是 http:// 或 https:// 开头的完整地址");
        }
    }

    /**
     * 把平台员工 id 列表解析为该机构在职员工的企微成员 userid（逗号分隔）；未选时默认渠道负责人
     */
    private String resolveStaffWecomIds(Long orgId, List<Long> staffIds, Long defaultOwnerId) {
        List<Long> ids = staffIds == null || staffIds.isEmpty()
                ? (defaultOwnerId == null ? List.of() : List.of(defaultOwnerId)) : staffIds;
        List<String> wecomIds = new ArrayList<>();
        for (Long id : ids) {
            SysUser user = userMapper.selectById(id);
            if (user == null || !Objects.equals(user.getOrgId(), orgId)) {
                throw new BizException("接待员工不存在或不属于当前机构");
            }
            if (!"ACTIVE".equalsIgnoreCase(user.getStatus())) {
                throw new BizException("接待员工 " + user.getName() + " 已停用");
            }
            String wecomUserId = user.getWecomUserId() == null ? "" : user.getWecomUserId().trim();
            if (wecomUserId.isEmpty()) {
                throw new BizException("员工 " + user.getName() + " 未填写企业微信成员账号，请先到「角色与员工」补充");
            }
            if (!wecomIds.contains(wecomUserId)) {
                wecomIds.add(wecomUserId);
            }
        }
        if (wecomIds.isEmpty()) {
            throw new BizException("请选择至少一位有企业微信成员账号的接待员工");
        }
        return String.join(",", wecomIds);
    }

    private List<String> splitIds(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        List<String> list = new ArrayList<>();
        for (String item : raw.split(",")) {
            if (!item.isBlank()) {
                list.add(item.trim());
            }
        }
        return list;
    }

    /** 渠道绑定的客服账号必须是本机构已同步的微信客服 */
    private String normalizeKf(Long orgId, String raw) {
        if (raw == null || raw.isBlank() || "null".equalsIgnoreCase(raw.trim())) {
            return null;
        }
        String value = raw.trim();
        Long exists = kfMapper.selectCount(new LambdaQueryWrapper<WecomKf>()
                .eq(WecomKf::getOrgId, orgId)
                .eq(WecomKf::getOpenKfId, value));
        if (exists == null || exists == 0) {
            throw new BizException("绑定的客服账号不存在，请先在企微客服账号中同步后再选择");
        }
        return value;
    }

    private String trimSlash(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }

    private String normalizeCode(String raw) {
        if (raw == null || raw.isBlank()) {
            return "CH" + (System.currentTimeMillis() % 1000000);
        }
        String code = raw.trim().toUpperCase().replaceAll("[^A-Z0-9_-]", "-");
        return code.length() > 32 ? code.substring(0, 32) : code;
    }

    private MktChannel requireChannel(Long id) {
        MktChannel channel = channelMapper.selectById(id);
        if (channel == null || !Objects.equals(channel.getOrgId(), UserContext.orgId())) {
            throw new BizException("渠道不存在");
        }
        checkCampus(channel.getCampusId(), "该渠道属于其他校区，请切换校区后再操作");
        return channel;
    }

    private MktGift requireGift(Long id) {
        MktGift gift = giftMapper.selectById(id);
        if (gift == null || !Objects.equals(gift.getOrgId(), UserContext.orgId())) {
            throw new BizException("礼品不存在");
        }
        checkCampus(gift.getCampusId(), "该礼品属于其他校区，请切换校区后再操作");
        return gift;
    }

    private MktContent requireContent(Long id) {
        MktContent content = contentMapper.selectById(id);
        if (content == null || !Objects.equals(content.getOrgId(), UserContext.orgId())) {
            throw new BizException("内容不存在");
        }
        checkCampus(content.getCampusId(), "该内容属于其他校区，请切换校区后再操作");
        return content;
    }

    /**
     * 校区隔离：切到具体校区时不能操作其他校区的营销物料
     */
    private void checkCampus(Long recordCampus, String message) {
        Long campus = scopeService.campusFilter();
        if (campus != null && recordCampus != null && !Objects.equals(campus, recordCampus)) {
            throw new BizException(403, message);
        }
    }

    private void requireMarketingManager() {
        if (scopeService.isParent() || scopeService.isTeacher() || scopeService.isSales()) {
            throw new BizException(403, "仅校长或平台管理员可维护营销物料");
        }
    }

    private Map<String, Object> giftView(MktGift gift) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", gift.getId());
        view.put("name", gift.getName());
        view.put("type", gift.getType());
        view.put("typeLabel", giftTypeLabel(gift.getType()));
        view.put("valueText", gift.getValueText());
        view.put("stock", gift.getStock());
        view.put("description", gift.getDescription());
        view.put("status", gift.getStatus());
        view.put("createdAt", gift.getCreatedAt());
        return view;
    }

    private String giftTypeLabel(String type) {
        return switch (type == null ? "" : type) {
            case "TRIAL_COURSE" -> "体验课";
            case "GIFT" -> "实物礼品";
            case "VIDEO" -> "学员成果视频";
            case "DOC" -> "图文资料";
            case "DISCOUNT" -> "优惠权益";
            default -> "营销物料";
        };
    }

    private String recommendReason(String level, MktGift gift) {
        String base = switch (level) {
            case "A" -> "意向高，适合直接给体验课或实物礼品，推动本周到店";
            case "B" -> "意向中，先用体验课/资料建立信任，再约试听";
            default -> "意向偏低，先发轻量内容持续触达，不要急着报价";
        };
        return base + "（" + giftTypeLabel(gift.getType()) + "）";
    }

    private Integer toInt(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return Integer.parseInt(String.valueOf(value));
        } catch (NumberFormatException e) {
            throw new BizException("数据格式不正确");
        }
    }
}
