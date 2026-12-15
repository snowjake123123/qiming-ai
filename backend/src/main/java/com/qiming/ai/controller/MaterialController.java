package com.qiming.ai.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qiming.ai.ai.AiService;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.Course;
import com.qiming.ai.entity.EduClass;
import com.qiming.ai.entity.Material;
import com.qiming.ai.mapper.CourseMapper;
import com.qiming.ai.mapper.EduClassMapper;
import com.qiming.ai.mapper.MaterialMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 课程教材：拍照 / 电子版上传后由 AI 识别，识别结果供备课、图文课与打卡测验使用
 */
@Slf4j
@RestController
@RequestMapping("/api/courses/{courseId}/materials")
@RequiredArgsConstructor
public class MaterialController {

    private final MaterialMapper materialMapper;
    private final CourseMapper courseMapper;
    private final EduClassMapper classMapper;
    private final ScopeService scopeService;
    private final AiService aiService;
    private final ObjectMapper objectMapper;

    @Value("${qiming.upload-dir:./uploads}")
    private String uploadDir;

    @GetMapping
    public Result<List<Map<String, Object>>> list(@PathVariable Long courseId) {
        requireCourse(courseId);
        List<Material> materials = materialMapper.selectList(new LambdaQueryWrapper<Material>()
                .eq(Material::getOrgId, UserContext.orgId())
                .eq(Material::getCourseId, courseId)
                .orderByDesc(Material::getId));
        return Result.ok(materials.stream().map(this::view).toList());
    }

    public record CreateRequest(String name, String type, String fileUrl, String text) {
    }

    @PostMapping
    public Result<Map<String, Object>> create(@PathVariable Long courseId, @RequestBody CreateRequest request) {
        requireManage(courseId);
        Course course = requireCourse(courseId);
        String type = normalizeType(request.type(), request.fileUrl());
        String name = trim(request.name());
        if (name.isEmpty()) {
            name = "教材 " + LocalDateTime.now().toLocalDate();
        }

        Material material = new Material();
        material.setOrgId(UserContext.orgId());
        material.setCourseId(courseId);
        material.setName(name);
        material.setType(type);
        material.setFileUrl(trim(request.fileUrl()));
        material.setStatus("ANALYZING");
        material.setCreatedAt(LocalDateTime.now());
        material.setUpdatedAt(LocalDateTime.now());
        materialMapper.insert(material);

        String notice = recognize(material, request.text(), course);
        Map<String, Object> view = view(material);
        if (notice != null) {
            view.put("notice", notice);
        }
        return Result.ok(view);
    }

    public record UpdateRequest(String name, String text) {
    }

    @PutMapping("/{id}")
    public Result<Map<String, Object>> update(@PathVariable Long courseId, @PathVariable Long id,
                                              @RequestBody UpdateRequest request) {
        requireManage(courseId);
        Course course = requireCourse(courseId);
        Material material = requireMaterial(courseId, id);
        if (request.name() != null && !request.name().isBlank()) {
            material.setName(request.name().trim());
        }
        String text = trim(request.text());
        if (text.isEmpty()) {
            throw new BizException("请填写教材文字内容");
        }
        Map<String, Object> analysis = aiService.analyzeMaterialText(text, course.getSubject());
        material.setOcrText(clip(text, 20000));
        material.setAnalysisJson(writeJson(analysis));
        material.setStatus("READY");
        material.setUpdatedAt(LocalDateTime.now());
        materialMapper.updateById(material);
        return Result.ok(view(material));
    }

    @DeleteMapping("/{id}")
    public Result<Map<String, Object>> delete(@PathVariable Long courseId, @PathVariable Long id) {
        requireManage(courseId);
        Material material = requireMaterial(courseId, id);
        materialMapper.deleteById(material.getId());
        return Result.ok(Map.of("deleted", id));
    }

    /**
     * 识别教材：图片走多模态识别，PDF / TXT 先抽文字再分析
     */
    private String recognize(Material material, String pastedText, Course course) {
        String text = trim(pastedText);
        String notice = null;
        try {
            if (!text.isEmpty()) {
                // 手工粘贴的文字优先
            } else if ("TXT".equals(material.getType())) {
                text = readTextFile(material.getFileUrl());
            } else if ("PDF".equals(material.getType())) {
                text = readPdfText(material.getFileUrl());
                if (text.isBlank()) {
                    notice = "这份 PDF 没有可提取的文字（可能是扫描件），请上传教材照片，或直接粘贴教材文字";
                }
            } else {
                return recognizeImage(material, course);
            }
        } catch (BizException e) {
            notice = e.getMessage();
        } catch (Exception e) {
            log.warn("material recognize failed", e);
            notice = "教材识别失败：" + e.getMessage();
        }

        if (text == null || text.isBlank()) {
            material.setStatus("NEED_TEXT");
            material.setUpdatedAt(LocalDateTime.now());
            materialMapper.updateById(material);
            return notice == null ? "没有识别到文字，请粘贴教材文字后重新分析" : notice;
        }
        try {
            Map<String, Object> analysis = aiService.analyzeMaterialText(text, course.getSubject());
            material.setOcrText(clip(text, 20000));
            material.setAnalysisJson(writeJson(analysis));
            material.setStatus("READY");
        } catch (BizException e) {
            material.setOcrText(clip(text, 20000));
            material.setStatus("NEED_TEXT");
            notice = e.getMessage();
        }
        material.setUpdatedAt(LocalDateTime.now());
        materialMapper.updateById(material);
        return notice;
    }

    private String recognizeImage(Material material, Course course) {
        Path path = resolve(material.getFileUrl());
        try {
            byte[] bytes = Files.readAllBytes(path);
            if (bytes.length > 8L * 1024 * 1024) {
                material.setStatus("NEED_TEXT");
                material.setUpdatedAt(LocalDateTime.now());
                materialMapper.updateById(material);
                return "图片超过 8MB，AI 识别可能失败，建议压缩后重传或直接粘贴教材文字";
            }
            String mime = mimeOf(path.getFileName().toString());
            String dataUrl = "data:" + mime + ";base64," + Base64.getEncoder().encodeToString(bytes);
            AiService.MaterialVision vision = aiService.analyzeMaterialImage(dataUrl, course.getSubject());
            material.setOcrText(clip(vision.text(), 20000));
            material.setAnalysisJson(writeJson(vision.analysis()));
            boolean empty = vision.text() == null || vision.text().isBlank();
            material.setStatus(empty ? "NEED_TEXT" : "READY");
            material.setUpdatedAt(LocalDateTime.now());
            materialMapper.updateById(material);
            return empty ? "图片里没有识别到可读文字，请换一张更清晰的照片，或直接粘贴教材文字" : null;
        } catch (BizException e) {
            material.setStatus("NEED_TEXT");
            material.setUpdatedAt(LocalDateTime.now());
            materialMapper.updateById(material);
            return e.getMessage();
        } catch (Exception e) {
            log.warn("image recognize failed", e);
            material.setStatus("NEED_TEXT");
            material.setUpdatedAt(LocalDateTime.now());
            materialMapper.updateById(material);
            return "图片识别失败，请直接粘贴教材文字后重新分析";
        }
    }

    private String readTextFile(String fileUrl) throws Exception {
        Path path = resolve(fileUrl);
        return Files.readString(path, StandardCharsets.UTF_8);
    }

    private String readPdfText(String fileUrl) throws Exception {
        Path path = resolve(fileUrl);
        try (var document = Loader.loadPDF(path.toFile())) {
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);
            String text = stripper.getText(document);
            return clip(text == null ? "" : text.trim(), 20000);
        }
    }

    private Path resolve(String fileUrl) {
        String url = trim(fileUrl);
        if (url.isEmpty()) {
            throw new BizException("缺少教材文件，请重新上传");
        }
        String relative = url.startsWith("/api/files/") ? url.substring("/api/files/".length())
                : url.startsWith("/") ? url.substring(1) : url;
        Path base = Paths.get(uploadDir).toAbsolutePath().normalize();
        Path path = base.resolve(relative).normalize();
        if (!path.startsWith(base) || !path.toFile().exists()) {
            throw new BizException("教材文件不存在，请重新上传");
        }
        return path;
    }

    private String mimeOf(String name) {
        String lower = name.toLowerCase();
        if (lower.endsWith(".png")) {
            return "image/png";
        }
        if (lower.endsWith(".webp")) {
            return "image/webp";
        }
        return "image/jpeg";
    }

    private String normalizeType(String type, String fileUrl) {
        String value = trim(type).toUpperCase();
        if (List.of("IMAGE", "PDF", "TXT").contains(value)) {
            return value;
        }
        String lower = trim(fileUrl).toLowerCase();
        if (lower.endsWith(".pdf")) {
            return "PDF";
        }
        if (lower.endsWith(".txt")) {
            return "TXT";
        }
        return "IMAGE";
    }

    private Map<String, Object> view(Material material) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", material.getId());
        view.put("courseId", material.getCourseId());
        view.put("name", material.getName());
        view.put("type", material.getType());
        view.put("fileUrl", material.getFileUrl());
        view.put("status", material.getStatus());
        view.put("ocrText", material.getOcrText());
        view.put("createdAt", material.getCreatedAt());
        try {
            if (material.getAnalysisJson() != null && !material.getAnalysisJson().isBlank()) {
                view.put("analysis", objectMapper.readValue(material.getAnalysisJson(), Map.class));
            }
        } catch (Exception e) {
            log.warn("material analysis parse failed: {}", e.getMessage());
        }
        return view;
    }

    private Material requireMaterial(Long courseId, Long id) {
        Material material = materialMapper.selectById(id);
        if (material == null || !Objects.equals(material.getOrgId(), UserContext.orgId())
                || !Objects.equals(material.getCourseId(), courseId)) {
            throw new BizException("教材不存在");
        }
        return material;
    }

    private Course requireCourse(Long courseId) {
        if (scopeService.isParent()) {
            throw new BizException(403, "家长账号不可访问教材管理");
        }
        Course course = courseMapper.selectById(courseId);
        if (course == null || !Objects.equals(course.getOrgId(), UserContext.orgId())) {
            throw new BizException("课程不存在");
        }
        return course;
    }

    /**
     * 校长 / 平台管理员可维护全部课程；老师只能维护自己班级使用的课程
     */
    private void requireManage(Long courseId) {
        requireCourse(courseId);
        if (scopeService.isBoss() || scopeService.isPlatformAdmin()) {
            return;
        }
        if (scopeService.isTeacher()) {
            long count = classMapper.selectCount(new LambdaQueryWrapper<EduClass>()
                    .eq(EduClass::getOrgId, UserContext.orgId())
                    .eq(EduClass::getTeacherId, UserContext.userId())
                    .eq(EduClass::getCourseId, courseId));
            if (count > 0) {
                return;
            }
        }
        throw new BizException(403, "仅校长或该课程任课老师可维护教材");
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new BizException(500, "教材分析结果保存失败");
        }
    }

    private String clip(String text, int max) {
        if (text == null) {
            return null;
        }
        return text.length() <= max ? text : text.substring(0, max);
    }

    private String trim(String value) {
        return value == null ? "" : value.trim();
    }
}
