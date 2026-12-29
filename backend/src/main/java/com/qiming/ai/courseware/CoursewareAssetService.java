package com.qiming.ai.courseware;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.CoursewareAsset;
import com.qiming.ai.mapper.CoursewareAssetMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * 课件素材库：图片 / 音频 / 视频统一上传到受控目录，scene 只保存 assetId，
 * 不保存任意外链，导出与授课时再按 assetId 解析真实文件。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CoursewareAssetService {

    private static final Set<String> IMAGE_EXT = Set.of("jpg", "jpeg", "png", "webp", "gif");
    private static final Set<String> AUDIO_EXT = Set.of("mp3", "m4a", "wav", "ogg", "aac");
    private static final Set<String> VIDEO_EXT = Set.of("mp4", "m4v", "webm", "mov");
    private static final long MAX_IMAGE = 15L * 1024 * 1024;
    private static final long MAX_AUDIO = 40L * 1024 * 1024;
    private static final long MAX_VIDEO = 200L * 1024 * 1024;

    private final CoursewareAssetMapper assetMapper;
    private final ScopeService scopeService;

    @Value("${qiming.upload-dir:./uploads}")
    private String uploadDir;

    public Path assetRoot() {
        return Paths.get(uploadDir, "courseware-assets").toAbsolutePath().normalize();
    }

    public Map<String, Object> upload(MultipartFile file, Long coursewareId) {
        if (file == null || file.isEmpty()) {
            throw new BizException("请选择要上传的素材文件");
        }
        String original = file.getOriginalFilename() == null ? "asset" : file.getOriginalFilename();
        String ext = original.contains(".")
                ? original.substring(original.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT) : "";
        String type;
        if (IMAGE_EXT.contains(ext)) {
            type = "image";
            if (file.getSize() > MAX_IMAGE) {
                throw new BizException("图片素材不能超过 15MB");
            }
        } else if (AUDIO_EXT.contains(ext)) {
            type = "audio";
            if (file.getSize() > MAX_AUDIO) {
                throw new BizException("音频素材不能超过 40MB");
            }
        } else if (VIDEO_EXT.contains(ext)) {
            type = "video";
            if (file.getSize() > MAX_VIDEO) {
                throw new BizException("视频素材不能超过 200MB");
            }
        } else {
            throw new BizException("仅支持图片（jpg/png/webp/gif）、音频（mp3/m4a/wav/ogg/aac）、视频（mp4/webm/mov）");
        }
        Long orgId = UserContext.orgId() == null ? 0L : UserContext.orgId();
        String rel = orgId + "/" + UUID.randomUUID().toString().replace("-", "") + "." + ext;
        Path target = assetRoot().resolve(rel).normalize();
        if (!target.startsWith(assetRoot())) {
            throw new BizException(500, "素材目录异常");
        }
        try {
            Files.createDirectories(target.getParent());
            try (InputStream in = file.getInputStream()) {
                Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception e) {
            log.warn("save courseware asset failed: {}", e.getMessage());
            throw new BizException(500, "素材保存失败，请稍后重试");
        }
        CoursewareAsset row = new CoursewareAsset();
        row.setOrgId(orgId);
        row.setCoursewareId(coursewareId);
        row.setName(original.length() > 180 ? original.substring(original.length() - 180) : original);
        row.setType(type);
        row.setMime(mimeOf(ext));
        row.setSize(file.getSize());
        row.setStoragePath(rel);
        row.setCreatedBy(UserContext.userId());
        row.setCreatedAt(LocalDateTime.now());
        assetMapper.insert(row);
        return view(row);
    }

    public List<Map<String, Object>> list() {
        Long orgId = UserContext.orgId() == null ? 0L : UserContext.orgId();
        List<CoursewareAsset> rows = assetMapper.selectList(new LambdaQueryWrapper<CoursewareAsset>()
                .and(w -> w.eq(CoursewareAsset::getOrgId, orgId).or().eq(CoursewareAsset::getOrgId, 0L))
                .orderByDesc(CoursewareAsset::getId)
                .last("limit 300"));
        List<Map<String, Object>> out = new ArrayList<>();
        for (CoursewareAsset row : rows) {
            out.add(view(row));
        }
        return out;
    }

    public CoursewareAsset requireAsset(Long id) {
        CoursewareAsset row = id == null ? null : assetMapper.selectById(id);
        if (row == null) {
            throw new BizException(404, "素材不存在或已删除");
        }
        Long orgId = UserContext.orgId() == null ? 0L : UserContext.orgId();
        if (row.getOrgId() != null && row.getOrgId() != 0L && !Objects.equals(row.getOrgId(), orgId)) {
            throw new BizException(403, "无权访问其他机构的素材");
        }
        return row;
    }

    public AssetFile file(Long id) {
        CoursewareAsset row = requireAsset(id);
        Path root = assetRoot();
        Path file = root.resolve(row.getStoragePath() == null ? "" : row.getStoragePath()).normalize();
        if (!file.startsWith(root) || !Files.isRegularFile(file)) {
            throw new BizException(404, "素材文件不存在");
        }
        return new AssetFile(file, row.getMime(), row.getName());
    }

    public void delete(Long id) {
        CoursewareAsset row = assetMapper.selectById(id);
        if (row == null) {
            return;
        }
        Long orgId = UserContext.orgId() == null ? 0L : UserContext.orgId();
        boolean sameOrg = row.getOrgId() == 0L || Objects.equals(row.getOrgId(), orgId);
        boolean owner = Objects.equals(row.getCreatedBy(), UserContext.userId());
        if (!sameOrg) {
            throw new BizException(403, "无权删除其他机构的素材");
        }
        if (!owner && !scopeService.isBoss() && !scopeService.isPlatformAdmin()) {
            throw new BizException(403, "只能删除自己上传的素材");
        }
        Path root = assetRoot();
        Path file = root.resolve(row.getStoragePath() == null ? "" : row.getStoragePath()).normalize();
        try {
            if (file.startsWith(root)) {
                Files.deleteIfExists(file);
            }
        } catch (Exception ignored) {
            // 文件删除失败不阻塞记录清理
        }
        assetMapper.deleteById(id);
    }

    /**
     * 供导出 / 封面渲染内部使用，不做机构校验
     */
    public Path resolvePath(Long id) {
        if (id == null) {
            return null;
        }
        CoursewareAsset row = assetMapper.selectById(id);
        if (row == null) {
            return null;
        }
        Path root = assetRoot();
        Path file = root.resolve(row.getStoragePath() == null ? "" : row.getStoragePath()).normalize();
        return file.startsWith(root) && Files.isRegularFile(file) ? file : null;
    }

    public Map<String, Object> view(CoursewareAsset row) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", String.valueOf(row.getId()));
        view.put("name", row.getName());
        view.put("type", row.getType());
        view.put("mime", row.getMime());
        view.put("size", row.getSize());
        view.put("url", "/api/coursewares/assets/" + row.getId() + "/file");
        view.put("createdAt", row.getCreatedAt());
        return view;
    }

    public record AssetFile(Path path, String mime, String name) {
    }

    private String mimeOf(String ext) {
        return switch (ext) {
            case "jpg", "jpeg" -> "image/jpeg";
            case "png" -> "image/png";
            case "webp" -> "image/webp";
            case "gif" -> "image/gif";
            case "mp3" -> "audio/mpeg";
            case "m4a" -> "audio/mp4";
            case "wav" -> "audio/wav";
            case "ogg" -> "audio/ogg";
            case "aac" -> "audio/aac";
            case "mp4" -> "video/mp4";
            case "m4v" -> "video/x-m4v";
            case "webm" -> "video/webm";
            case "mov" -> "video/quicktime";
            default -> "application/octet-stream";
        };
    }
}
