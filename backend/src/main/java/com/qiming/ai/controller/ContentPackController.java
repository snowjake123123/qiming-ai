package com.qiming.ai.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qiming.ai.ai.AiService;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.ContentPack;
import com.qiming.ai.entity.Course;
import com.qiming.ai.entity.EduClass;
import com.qiming.ai.entity.Material;
import com.qiming.ai.mapper.ContentPackMapper;
import com.qiming.ai.mapper.CourseMapper;
import com.qiming.ai.mapper.EduClassMapper;
import com.qiming.ai.mapper.MaterialMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 图文课程：基于教材分析生成互动内容，发布后推送到家长端
 */
@Slf4j
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class ContentPackController {

    private final ContentPackMapper packMapper;
    private final CourseMapper courseMapper;
    private final MaterialMapper materialMapper;
    private final EduClassMapper classMapper;
    private final AiService aiService;
    private final ScopeService scopeService;
    private final ObjectMapper objectMapper;

    @GetMapping("/content-packs")
    public Result<List<Map<String, Object>>> list(@RequestParam(required = false) Long courseId,
                                                  @RequestParam(required = false) String status) {
        if (scopeService.isParent()) {
            throw new BizException(403, "家长账号请使用家长端接口");
        }
        LambdaQueryWrapper<ContentPack> query = new LambdaQueryWrapper<ContentPack>()
                .eq(ContentPack::getOrgId, UserContext.orgId())
                .orderByDesc(ContentPack::getId);
        if (courseId != null) {
            query.eq(ContentPack::getCourseId, courseId);
        }
        if (status != null && !status.isBlank()) {
            query.eq(ContentPack::getStatus, status);
        }
        List<ContentPack> packs = packMapper.selectList(query);
        return Result.ok(packs.stream().map(pack -> view(pack, false)).toList());
    }

    @GetMapping("/content-packs/{id}")
    public Result<Map<String, Object>> detail(@PathVariable Long id) {
        if (scopeService.isParent()) {
            throw new BizException(403, "家长账号请使用家长端接口");
        }
        return Result.ok(view(requirePack(id), true));
    }

    public record GenerateRequest(Long courseId, Long materialId, String unitName) {
    }

    @PostMapping("/ai/content-pack")
    public Result<Map<String, Object>> generate(@RequestBody GenerateRequest request) {
        Course course = requireManage(request.courseId());
        Material material = null;
        if (request.materialId() != null) {
            material = materialMapper.selectById(request.materialId());
            if (material == null || !Objects.equals(material.getOrgId(), UserContext.orgId())
                    || !Objects.equals(material.getCourseId(), course.getId())) {
                throw new BizException("教材不存在或不属于该课程");
            }
        } else {
            material = latestMaterial(course.getId());
        }
        if (material == null || !"READY".equals(material.getStatus())) {
            throw new BizException("请先上传并识别该课程的教材，再生成图文课");
        }
        Map<String, Object> generated = aiService.contentPack(course, material, request.unitName());
        generated.put("courseId", course.getId());
        generated.put("courseName", course.getName());
        generated.put("materialId", material.getId());
        generated.put("materialName", material.getName());
        return Result.ok(generated);
    }

    public record SaveRequest(Long courseId, Long materialId, String unitName, String title,
                              String intro, Object blocks, String status) {
    }

    @PostMapping("/content-packs")
    public Result<Map<String, Object>> create(@RequestBody SaveRequest request) {
        Course course = requireManage(request.courseId());
        String title = trim(request.title());
        if (title.isEmpty()) {
            throw new BizException("请填写图文课标题");
        }
        ContentPack pack = new ContentPack();
        pack.setOrgId(UserContext.orgId());
        pack.setCourseId(course.getId());
        pack.setMaterialId(request.materialId());
        pack.setUnitName(trim(request.unitName()));
        pack.setTitle(title);
        pack.setIntro(trim(request.intro()));
        pack.setBlocksJson(writeJson(request.blocks()));
        String status = trim(request.status()).toUpperCase();
        if (!"PUBLISHED".equals(status)) {
            status = "DRAFT";
        }
        if ("PUBLISHED".equals(status) && !canPublish()) {
            throw new BizException(403, "仅校长、平台管理员或该课程任课老师可发布到家长端");
        }
        pack.setStatus(status);
        pack.setPublishedAt("PUBLISHED".equals(status) ? LocalDateTime.now() : null);
        pack.setCreatedAt(LocalDateTime.now());
        pack.setUpdatedAt(LocalDateTime.now());
        packMapper.insert(pack);
        return Result.ok(view(pack, true));
    }

    @PutMapping("/content-packs/{id}")
    public Result<Map<String, Object>> update(@PathVariable Long id, @RequestBody SaveRequest request) {
        ContentPack pack = requirePack(id);
        requireManage(pack.getCourseId());
        if ("PUBLISHED".equals(pack.getStatus()) && !canPublish()) {
            throw new BizException(403, "已发布的图文课仅校长、平台管理员或该课程任课老师可修改");
        }
        if (request.title() != null && !request.title().isBlank()) {
            pack.setTitle(request.title().trim());
        }
        if (request.intro() != null) {
            pack.setIntro(request.intro().trim());
        }
        if (request.unitName() != null) {
            pack.setUnitName(request.unitName().trim());
        }
        if (request.materialId() != null) {
            pack.setMaterialId(request.materialId());
        }
        if (request.blocks() != null) {
            pack.setBlocksJson(writeJson(request.blocks()));
        }
        String status = trim(request.status()).toUpperCase();
        if (!status.isEmpty()) {
            if (!List.of("DRAFT", "PUBLISHED", "OFFLINE").contains(status)) {
                throw new BizException("状态不合法");
            }
            if ("PUBLISHED".equals(status) && !canPublish()) {
                throw new BizException(403, "仅校长、平台管理员或该课程任课老师可发布到家长端");
            }
            pack.setStatus(status);
            pack.setPublishedAt("PUBLISHED".equals(status) ? LocalDateTime.now() : null);
        }
        pack.setUpdatedAt(LocalDateTime.now());
        packMapper.updateById(pack);
        return Result.ok(view(pack, true));
    }

    @DeleteMapping("/content-packs/{id}")
    public Result<Map<String, Object>> delete(@PathVariable Long id) {
        ContentPack pack = requirePack(id);
        requireManage(pack.getCourseId());
        packMapper.deleteById(id);
        return Result.ok(Map.of("deleted", id));
    }

    private boolean canPublish() {
        // 已通过 requireManage 校验，老师可发布自己任课课程的内容
        return scopeService.isBoss() || scopeService.isPlatformAdmin() || scopeService.isTeacher();
    }

    private Course requireManage(Long courseId) {
        if (courseId == null) {
            throw new BizException("请选择课程");
        }
        if (scopeService.isParent()) {
            throw new BizException(403, "家长账号不可维护图文课");
        }
        Course course = courseMapper.selectById(courseId);
        if (course == null || !Objects.equals(course.getOrgId(), UserContext.orgId())) {
            throw new BizException("课程不存在");
        }
        if (canPublish()) {
            return course;
        }
        if (scopeService.isTeacher()) {
            long count = classMapper.selectCount(new LambdaQueryWrapper<EduClass>()
                    .eq(EduClass::getOrgId, UserContext.orgId())
                    .eq(EduClass::getTeacherId, UserContext.userId())
                    .eq(EduClass::getCourseId, courseId));
            if (count > 0) {
                return course;
            }
        }
        throw new BizException(403, "仅校长或该课程任课老师可维护图文课");
    }

    private ContentPack requirePack(Long id) {
        ContentPack pack = packMapper.selectById(id);
        if (pack == null || !Objects.equals(pack.getOrgId(), UserContext.orgId())) {
            throw new BizException("图文课不存在");
        }
        return pack;
    }

    private Material latestMaterial(Long courseId) {
        return materialMapper.selectOne(new LambdaQueryWrapper<Material>()
                .eq(Material::getOrgId, UserContext.orgId())
                .eq(Material::getCourseId, courseId)
                .eq(Material::getStatus, "READY")
                .orderByDesc(Material::getId).last("limit 1"));
    }

    private Map<String, Object> view(ContentPack pack, boolean withBlocks) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", pack.getId());
        view.put("courseId", pack.getCourseId());
        view.put("materialId", pack.getMaterialId());
        view.put("unitName", pack.getUnitName());
        view.put("title", pack.getTitle());
        view.put("intro", pack.getIntro());
        view.put("status", pack.getStatus());
        view.put("publishedAt", pack.getPublishedAt());
        view.put("createdAt", pack.getCreatedAt());
        Course course = pack.getCourseId() == null ? null : courseMapper.selectById(pack.getCourseId());
        view.put("courseName", course == null ? "" : course.getName());
        if (withBlocks) {
            view.put("blocks", readBlocks(pack.getBlocksJson()));
        } else {
            List<Map<String, Object>> blocks = readBlocks(pack.getBlocksJson());
            view.put("blockCount", blocks.size());
        }
        return view;
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> readBlocks(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            Object value = objectMapper.readValue(json, Object.class);
            if (value instanceof List<?> list) {
                return list.stream().filter(item -> item instanceof Map)
                        .map(item -> (Map<String, Object>) item).toList();
            }
        } catch (Exception e) {
            log.warn("content pack blocks parse failed: {}", e.getMessage());
        }
        return List.of();
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new BizException(500, "内容保存失败");
        }
    }

    private String trim(String value) {
        return value == null ? "" : value.trim();
    }
}
