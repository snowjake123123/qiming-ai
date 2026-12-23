package com.qiming.ai.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.MktCloneVideo;
import com.qiming.ai.mapper.MktCloneVideoMapper;
import com.qiming.ai.service.CampusService;
import com.qiming.ai.service.CloneVideoService;
import com.qiming.ai.service.CloneVideoTemplate;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 内容工厂 · 克隆人视频：上传/拍摄一张照片，选预置模板与口播文案，生成竖屏数字人口播视频
 */
@RestController
@RequestMapping("/api/marketing/clone-videos")
@RequiredArgsConstructor
public class CloneVideoController {

    private final MktCloneVideoMapper taskMapper;
    private final CloneVideoService cloneVideoService;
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
        boolean omni = cloneVideoService.omniAvailable();
        List<Map<String, Object>> engines = new ArrayList<>();
        engines.add(engineView("omni", "口型同步",
                "OmniHuman 2.0 驱动真实口型、表情与头部动作，再叠加模板字幕包装", "约 3~8 分钟", omni));
        engines.add(engineView("local", "极速模板",
                "本地合成照片推镜、配音与字幕，10 秒左右出片", "约 10 秒", true));
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("omniAvailable", omni);
        view.put("defaultEngine", omni ? "omni" : "local");
        view.put("engines", engines);
        return Result.ok(view);
    }

    private Map<String, Object> engineView(String code, String name, String desc, String eta, boolean available) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("code", code);
        view.put("name", name);
        view.put("desc", desc);
        view.put("eta", eta);
        view.put("available", available);
        return view;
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
        if (photoUrl.isEmpty() || !photoUrl.startsWith("/api/files/" + orgId + "/")) {
            throw new BizException("请先上传或拍摄一张清晰的照片");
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

        String engine = Objects.toString(body.get("engine"), "").trim().toLowerCase();
        if (engine.isEmpty()) {
            engine = cloneVideoService.omniAvailable() ? "omni" : "local";
        }
        if (!List.of("omni", "local").contains(engine)) {
            throw new BizException("生成方式不合法，请刷新页面后重试");
        }
        if ("omni".equals(engine) && !cloneVideoService.omniAvailable()) {
            throw new BizException("口型同步服务暂不可用，请改用极速模板生成");
        }

        Long active = taskMapper.selectCount(new LambdaQueryWrapper<MktCloneVideo>()
                .eq(MktCloneVideo::getOrgId, orgId)
                .eq(MktCloneVideo::getUserId, UserContext.userId())
                .in(MktCloneVideo::getStatus, List.of("PENDING", "GENERATING")));
        if (active != null && active >= 2) {
            throw new BizException(429, "同时进行的生成任务有点多，等当前的生成完成再试");
        }

        // 成本管控：生成前校验功能开关/岗位授权/四级额度，并按预估成片秒数冻结积分；超额立即拦截
        double estimatedSeconds = Math.max(3.0, Math.min(60.0, Math.ceil(script.length() / 4.0 + 1.5)));
        com.qiming.ai.service.AiQuotaService.Hold hold = quotaService.begin(orgId, UserContext.userId(),
                "clone_video", estimatedSeconds, "CLONE_VIDEO", null);

        MktCloneVideo task = new MktCloneVideo();
        task.setOrgId(orgId);
        task.setCampusId(campusService.currentCampusId());
        task.setUserId(UserContext.userId());
        task.setTitle(title);
        task.setTemplateCode(template.code());
        task.setTemplateName(template.name());
        task.setScript(script);
        task.setPresenterName(presenterName);
        task.setPhotoUrl(photoUrl);
        task.setEngine(engine);
        task.setStatus("PENDING");
        task.setDurationSeconds(0);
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
     * 内容工厂入口对员工开放；生成动作再由额度管控校验功能开关与岗位授权（默认仅校长、招生顾问、平台管理员可用）
     */
    private void requireAccess() {
        if (!(scopeService.isBoss() || scopeService.isSales() || scopeService.isPlatformAdmin()
                || scopeService.isTeacher() || scopeService.isCustomRole())) {
            throw new BizException(403, "当前角色暂不可使用克隆人视频");
        }
    }
}
