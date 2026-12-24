package com.qiming.ai.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.AiCreditRule;
import com.qiming.ai.entity.MktCloneVideo;
import com.qiming.ai.mapper.MktCloneVideoMapper;
import com.qiming.ai.service.CampusService;
import com.qiming.ai.service.CloneVideoPhotoAnalyzer;
import com.qiming.ai.service.CloneVideoService;
import com.qiming.ai.service.CloneVideoTemplate;
import com.qiming.ai.service.CloneVideoVoice;
import com.qiming.ai.service.CreditService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * 内容工厂 · 克隆人视频：上传/拍摄一张照片，选预置模板、音色与口播文案，生成竖屏数字人口播视频
 */
@RestController
@RequestMapping("/api/marketing/clone-videos")
@RequiredArgsConstructor
public class CloneVideoController {

    private static final String ACTION_OMNI = "clone_video";
    private static final String ACTION_LOCAL = "clone_video_local";

    private final MktCloneVideoMapper taskMapper;
    private final CloneVideoService cloneVideoService;
    private final CloneVideoPhotoAnalyzer photoAnalyzer;
    private final CreditService creditService;
    private final ScopeService scopeService;
    private final CampusService campusService;
    private final com.qiming.ai.service.AiQuotaService quotaService;

    @GetMapping("/templates")
    public Result<List<CloneVideoTemplate.Template>> templates() {
        requireAccess();
        return Result.ok(cloneVideoService.templates());
    }

    @GetMapping("/options")
    public Result<Map<String, Object>> options() {
        requireAccess();
        Long orgId = UserContext.orgId();
        boolean omni = cloneVideoService.omniAvailable();
        List<Map<String, Object>> engines = new ArrayList<>();
        engines.add(engineView("omni", "口型同步",
                "OmniHuman 2.0 驱动真实口型、表情与头部动作，再叠加模板字幕包装", "约 3~8 分钟",
                omni, orgId));
        engines.add(engineView("local", "极速模板",
                "本地合成照片推镜、配音与字幕，10 秒左右出片；价格更低，适合批量日常口播",
                "约 10 秒", true, orgId));
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("omniAvailable", omni);
        view.put("defaultEngine", omni ? "omni" : "local");
        view.put("engines", engines);
        view.put("defaultVoice", CloneVideoVoice.defaultVoice().code());
        view.put("voices", voiceViews());
        view.put("minSeconds", cloneVideoService.minSeconds());
        view.put("maxSeconds", cloneVideoService.maxSeconds());
        view.put("maxChars", cloneVideoService.maxCharsForLimit());
        view.put("maxConcurrentPerUser", cloneVideoService.maxConcurrentPerUser());
        view.put("omniMaxConcurrent", cloneVideoService.omniMaxConcurrent());
        view.put("shootingTips", shootingTips());
        return Result.ok(view);
    }

    /**
     * 生成前预估：按文案计算预计时长、单价与预计扣费，同时返回当前岗位/机构是否开通、积分是否足够
     */
    @PostMapping("/estimate")
    public Result<Map<String, Object>> estimate(@RequestBody(required = false) Map<String, Object> body) {
        requireAccess();
        Long orgId = UserContext.orgId();
        Map<String, Object> input = body == null ? Map.of() : body;
        String script = Objects.toString(input.get("script"), "").trim();
        String engine = normalizeEngine(Objects.toString(input.get("engine"), ""));
        boolean engineAvailable = "local".equals(engine) || cloneVideoService.omniAvailable();
        Map<String, Object> pricing = pricingView(orgId, engine);
        Map<String, Object> access = accessView(orgId, engine);
        int unitPrice = (int) pricing.get("unitPrice");

        Map<String, Object> view = new LinkedHashMap<>();
        view.put("engine", engine);
        view.put("scriptChars", script.codePointCount(0, script.length()));
        view.put("minSeconds", cloneVideoService.minSeconds());
        view.put("maxSeconds", cloneVideoService.maxSeconds());
        view.put("maxChars", cloneVideoService.maxCharsForLimit());
        view.put("unitPrice", unitPrice);
        view.put("unitName", pricing.get("unitName"));
        view.put("billingMode", pricing.get("billingMode"));
        view.put("action", pricing.get("action"));
        view.put("ruleName", pricing.get("ruleName"));
        view.put("engineAvailable", engineAvailable);
        view.put("allowed", access.get("allowed"));
        view.put("denyReason", access.get("denyReason"));
        view.put("remainingCredits", access.get("remainingCredits"));
        view.put("authorizedRoles", access.get("authorizedRoles"));

        if (!engineAvailable) {
            view.put("valid", false);
            view.put("estimatedSeconds", 0);
            view.put("estimatedCredits", 0);
            view.put("exceeded", false);
            view.put("enough", false);
            view.put("message", "口型同步服务未配置，请改用极速模板");
            return Result.ok(view);
        }
        if (script.isEmpty()) {
            view.put("valid", false);
            view.put("estimatedSeconds", 0);
            view.put("estimatedCredits", 0);
            view.put("exceeded", false);
            view.put("enough", false);
            view.put("message", "填写口播文案后显示预计时长与扣费");
            return Result.ok(view);
        }
        int chars = script.codePointCount(0, script.length());
        if (chars < 6 || chars > 150) {
            view.put("valid", false);
            view.put("estimatedSeconds", 0);
            view.put("estimatedCredits", 0);
            view.put("exceeded", false);
            view.put("enough", false);
            view.put("message", chars < 6 ? "口播文案至少写 6 个字" : "口播文案最多 150 个字");
            return Result.ok(view);
        }
        int seconds = cloneVideoService.estimateSeconds(script);
        int credits = (int) Math.ceil(seconds * (double) unitPrice - 1e-9);
        boolean exceeded = seconds > cloneVideoService.maxSeconds();
        int remaining = access.get("remainingCredits") instanceof Integer value ? value : 0;
        boolean enough = remaining >= credits;
        String message = exceeded
                ? "预计成片 " + seconds + " 秒，超过单条最长 " + cloneVideoService.maxSeconds()
                + " 秒，请缩短文案（约 " + cloneVideoService.maxCharsForLimit() + " 字以内）"
                : (!enough ? "机构可用积分不足（可用 " + remaining + " 分，本次预计 " + credits + " 分）" : "");
        view.put("valid", !exceeded);
        view.put("estimatedSeconds", seconds);
        view.put("estimatedCredits", credits);
        view.put("exceeded", exceeded);
        view.put("enough", enough);
        view.put("message", message);
        return Result.ok(view);
    }

    /**
     * 照片质量前置检测：上传后立即提示低质问题（正脸、清晰度、光线、背景）与拍摄建议
     */
    @PostMapping("/photo-check")
    public Result<Map<String, Object>> photoCheck(@RequestBody(required = false) Map<String, Object> body) {
        requireAccess();
        Long orgId = UserContext.orgId();
        String photoUrl = Objects.toString(body == null ? null : body.get("photoUrl"), "").trim();
        validatePhotoUrl(orgId, photoUrl);
        Path photo = cloneVideoService.resolveLocalFile(orgId, photoUrl);
        if (photo == null || !java.nio.file.Files.isRegularFile(photo)) {
            throw new BizException("照片文件不存在，请重新上传");
        }
        Map<String, Object> view = qualityView(photoAnalyzer.analyze(photo));
        view.put("photoUrl", photoUrl);
        return Result.ok(view);
    }

    @GetMapping
    public Result<List<MktCloneVideo>> list() {
        requireAccess();
        Long campus = scopeService.campusFilter();
        return Result.ok(taskMapper.selectList(new LambdaQueryWrapper<MktCloneVideo>()
                .eq(MktCloneVideo::getOrgId, UserContext.orgId())
                .eq(campus != null, MktCloneVideo::getCampusId, campus)
                .orderByDesc(MktCloneVideo::getId)
                .last("limit 60")));
    }

    @GetMapping("/{id}")
    public Result<MktCloneVideo> get(@PathVariable Long id) {
        requireAccess();
        return Result.ok(requireTask(id));
    }

    @PostMapping
    public Result<MktCloneVideo> create(@RequestBody Map<String, Object> body) {
        requireAccess();
        Long orgId = UserContext.orgId();
        String photoUrl = Objects.toString(body.get("photoUrl"), "").trim();
        validatePhotoUrl(orgId, photoUrl);
        Path photo = cloneVideoService.resolveLocalFile(orgId, photoUrl);
        if (photo == null || !java.nio.file.Files.isRegularFile(photo)) {
            throw new BizException("照片文件不存在，请重新上传");
        }
        String templateCode = Objects.toString(body.get("templateCode"), "warm").trim();
        CloneVideoTemplate.Template template = cloneVideoService.template(templateCode);

        String presenterName = Objects.toString(body.get("presenterName"), "").trim();
        if (presenterName.length() > 16) {
            throw new BizException("称呼最多 16 个字");
        }
        if (presenterName.isEmpty()) {
            presenterName = template.defaultPresenter();
        }
        String title = Objects.toString(body.get("title"), "").trim();
        if (title.isEmpty()) {
            title = template.defaultTitle();
        }
        if (title.length() > 60) {
            throw new BizException("标题最多 60 个字");
        }
        String script = cloneVideoService.resolveScript(template,
                Objects.toString(body.get("script"), ""), presenterName);
        // 单条时长上限：按文案预估秒数校验，超过上限直接拦截，避免产生高额费用
        cloneVideoService.validateDuration(script);
        int estimatedSeconds = cloneVideoService.estimateSeconds(script);

        CloneVideoVoice.Voice voice = cloneVideoService.voice(Objects.toString(body.get("voiceCode"), ""));
        String engine = normalizeEngine(Objects.toString(body.get("engine"), ""));
        if ("omni".equals(engine) && !cloneVideoService.omniAvailable()) {
            throw new BizException("口型同步服务暂不可用，请改用极速模板生成（价格更低）");
        }

        // 照片质量前置检测：严重不达标直接拦截；轻微问题放行（前端已前置提示）
        CloneVideoPhotoAnalyzer.PhotoQuality quality = photoAnalyzer.analyze(photo);
        if ("FAIL".equals(quality.level())) {
            String problems = quality.issues().stream().filter(CloneVideoPhotoAnalyzer.Issue::blocking)
                    .map(CloneVideoPhotoAnalyzer.Issue::label).collect(Collectors.joining("；"));
            throw new BizException("照片质量不达标：" + problems + "。请按拍摄提示重新上传清晰正脸照片");
        }

        // 并发限制：单用户同时进行中的任务数 + 口型同步按机构串行（高成本、外部额度有限）
        Long active = taskMapper.selectCount(new LambdaQueryWrapper<MktCloneVideo>()
                .eq(MktCloneVideo::getOrgId, orgId)
                .eq(MktCloneVideo::getUserId, UserContext.userId())
                .in(MktCloneVideo::getStatus, List.of("PENDING", "GENERATING")));
        if (active != null && active >= cloneVideoService.maxConcurrentPerUser()) {
            throw new BizException(429, "同时进行的生成任务有点多（最多 " + cloneVideoService.maxConcurrentPerUser()
                    + " 个），等当前任务完成再试");
        }
        if ("omni".equals(engine)) {
            Long omniActive = taskMapper.selectCount(new LambdaQueryWrapper<MktCloneVideo>()
                    .eq(MktCloneVideo::getOrgId, orgId)
                    .eq(MktCloneVideo::getEngine, "omni")
                    .in(MktCloneVideo::getStatus, List.of("PENDING", "GENERATING")));
            if (omniActive != null && omniActive >= cloneVideoService.omniMaxConcurrent()) {
                throw new BizException(429, "当前机构已有口型同步任务正在生成中，请等待完成后再提交（口型同步成本较高，同时仅允许 "
                        + cloneVideoService.omniMaxConcurrent() + " 个）");
            }
        }
        if ("local".equals(engine) && "FAIL".equals(quality.level())) {
            throw new BizException("照片质量不达标，请重新上传后再生成本地视频");
        }

        // 成本管控：按生成方式对应规则（口型同步 / 极速模板）校验功能开关、岗位授权、四级额度，并按预估秒数冻结积分
        String action = actionFor(engine);
        com.qiming.ai.service.AiQuotaService.Hold hold = quotaService.begin(orgId, UserContext.userId(),
                action, estimatedSeconds, "CLONE_VIDEO", null);

        MktCloneVideo task = new MktCloneVideo();
        task.setOrgId(orgId);
        task.setCampusId(campusService.currentCampusId());
        task.setUserId(UserContext.userId());
        task.setTitle(title);
        task.setTemplateCode(template.code());
        task.setTemplateName(template.name());
        task.setScript(script);
        task.setPresenterName(presenterName);
        task.setVoiceCode(voice.code());
        task.setVoiceName(voice.name());
        task.setPhotoUrl(photoUrl);
        task.setPhotoScore(quality.score());
        task.setPhotoLevel(quality.level());
        task.setEngine(engine);
        task.setStatus("PENDING");
        task.setDurationSeconds(0);
        task.setEstimatedSeconds(estimatedSeconds);
        task.setEstimatedCredits(hold.estimatedCredits());
        task.setActualCredits(0);
        task.setHoldId(hold.id());
        task.setCreatedAt(LocalDateTime.now());
        try {
            taskMapper.insert(task);
            quotaService.bindBiz(hold.id(), task.getId());
            cloneVideoService.submit(task);
        } catch (RuntimeException e) {
            quotaService.release(hold.id(), "创建视频任务失败自动退回");
            throw e;
        }
        return Result.ok(task);
    }

    @DeleteMapping("/{id}")
    public Result<Map<String, Object>> delete(@PathVariable Long id) {
        requireAccess();
        MktCloneVideo task = requireTask(id);
        if ("PENDING".equals(task.getStatus()) || "GENERATING".equals(task.getStatus())) {
            throw new BizException("视频还在生成中，请稍后再删除");
        }
        cloneVideoService.deleteGeneratedFiles(task);
        taskMapper.deleteById(task.getId());
        return Result.ok(Map.of("deleted", true));
    }

    private void validatePhotoUrl(Long orgId, String photoUrl) {
        if (photoUrl.isEmpty() || !photoUrl.startsWith("/api/files/" + orgId + "/")) {
            throw new BizException("请先上传或拍摄一张清晰的照片");
        }
    }

    private String normalizeEngine(String raw) {
        String engine = raw == null ? "" : raw.trim().toLowerCase();
        if (engine.isEmpty()) {
            engine = cloneVideoService.omniAvailable() ? "omni" : "local";
        }
        if (!List.of("omni", "local").contains(engine)) {
            throw new BizException("生成方式不合法，请刷新页面后重试");
        }
        return engine;
    }

    private String actionFor(String engine) {
        return "local".equalsIgnoreCase(engine) ? ACTION_LOCAL : ACTION_OMNI;
    }

    private Map<String, Object> engineView(String code, String name, String desc, String eta,
                                           boolean available, Long orgId) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("code", code);
        view.put("name", name);
        view.put("desc", desc);
        view.put("eta", eta);
        view.put("available", available);
        Map<String, Object> pricing = pricingView(orgId, code);
        Map<String, Object> access = accessView(orgId, code);
        view.put("unitPrice", pricing.get("unitPrice"));
        view.put("unitName", pricing.get("unitName"));
        view.put("billingMode", pricing.get("billingMode"));
        view.put("allowed", access.get("allowed"));
        view.put("denyReason", access.get("denyReason"));
        view.put("available", available && Boolean.TRUE.equals(access.get("allowed")));
        view.put("technicalAvailable", available);
        return view;
    }

    private Map<String, Object> pricingView(Long orgId, String engine) {
        String action = actionFor(engine);
        AiCreditRule rule = creditService.ruleFor(orgId, action);
        int unitPrice = rule.getCredits() == null ? 0 : Math.max(0, rule.getCredits());
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("action", action);
        view.put("ruleName", rule.getName());
        view.put("unitPrice", unitPrice);
        view.put("billingMode", CreditService.normalizeMode(rule.getBillingMode()));
        view.put("billingModeLabel", CreditService.billingModeLabel(rule.getBillingMode()));
        view.put("unitName", CreditService.billingUnitName(rule.getBillingMode()));
        return view;
    }

    private Map<String, Object> accessView(Long orgId, String engine) {
        String action = actionFor(engine);
        AiCreditRule rule = creditService.ruleFor(orgId, action);
        boolean enabled = rule.getEnabled() == null || rule.getEnabled() == 1;
        List<String> roles = CreditService.splitRoles(rule.getAuthorizedRoles());
        String role = UserContext.get() == null ? "" : safeRole(UserContext.get().role());
        boolean roleAllowed = roles.isEmpty() || "SYSTEM".equals(role) || roles.contains(role);
        boolean allowed = enabled && roleAllowed;
        String denyReason = "";
        if (!enabled) {
            denyReason = "「" + rule.getName() + "」已被管理员关闭，请联系校长在「积分与套餐 · 额度管控」中开启";
        } else if (!roleAllowed) {
            denyReason = "当前岗位未开通「" + rule.getName() + "」功能，请联系管理员在「积分与套餐 · 额度管控」中授权";
        }
        int remaining = creditService.balance(creditService.quota(orgId));
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("allowed", allowed);
        view.put("denyReason", denyReason);
        view.put("enabled", enabled);
        view.put("roleAllowed", roleAllowed);
        view.put("authorizedRoles", roles);
        view.put("allRoles", roles.isEmpty());
        view.put("remainingCredits", remaining);
        return view;
    }

    private String safeRole(String role) {
        return role == null ? "" : role.trim().toUpperCase();
    }

    private List<Map<String, Object>> voiceViews() {
        List<Map<String, Object>> list = new ArrayList<>();
        for (CloneVideoVoice.Voice voice : cloneVideoService.voices()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("code", voice.code());
            item.put("name", voice.name());
            item.put("description", voice.description());
            item.put("defaultVoice", voice.defaultVoice());
            list.add(item);
        }
        return list;
    }

    private List<Map<String, Object>> shootingTips() {
        List<Map<String, Object>> tips = new ArrayList<>();
        tips.add(tip("正脸", "正对镜头拍半身或大头照，避免侧脸、低头、口罩遮挡或多人合影"));
        tips.add(tip("清晰", "点击屏幕对焦、保持手机稳定；避免过度美颜和模糊旧照片"));
        tips.add(tip("光线", "面对窗户或柔和补光灯，避免背光、阴阳脸和强光过曝"));
        tips.add(tip("背景", "选择纯色墙面或干净简洁的背景，避免杂物、强对比色块和路人"));
        return tips;
    }

    private Map<String, Object> tip(String title, String desc) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("title", title);
        item.put("desc", desc);
        return item;
    }

    private Map<String, Object> qualityView(CloneVideoPhotoAnalyzer.PhotoQuality quality) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("level", quality.level());
        view.put("score", quality.score());
        view.put("width", quality.width());
        view.put("height", quality.height());
        view.put("brightness", quality.brightness());
        view.put("sharpness", quality.sharpness());
        view.put("summary", quality.summary());
        List<Map<String, Object>> issues = new ArrayList<>();
        for (CloneVideoPhotoAnalyzer.Issue issue : quality.issues()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("code", issue.code());
            item.put("label", issue.label());
            item.put("advice", issue.advice());
            item.put("blocking", issue.blocking());
            issues.add(item);
        }
        view.put("issues", issues);
        view.put("tips", shootingTips());
        return view;
    }

    private MktCloneVideo requireTask(Long id) {
        MktCloneVideo task = taskMapper.selectById(id);
        if (task == null || !Objects.equals(task.getOrgId(), UserContext.orgId())) {
            throw new BizException(404, "克隆人视频不存在");
        }
        Long campus = scopeService.campusFilter();
        if (campus != null && task.getCampusId() != null && !Objects.equals(campus, task.getCampusId())) {
            throw new BizException(403, "该视频属于其他校区，请切换校区后再操作");
        }
        return task;
    }

    /**
     * 内容工厂入口对员工开放；生成动作再由额度管控校验功能开关、岗位授权与四级额度
     */
    private void requireAccess() {
        if (!(scopeService.isBoss() || scopeService.isSales() || scopeService.isPlatformAdmin()
                || scopeService.isTeacher() || scopeService.isCustomRole())) {
            throw new BizException(403, "当前角色暂不可使用克隆人视频");
        }
    }
}
