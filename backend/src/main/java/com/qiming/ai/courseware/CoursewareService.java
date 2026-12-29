package com.qiming.ai.courseware;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qiming.ai.ai.AiGateway;
import com.qiming.ai.auth.JwtUtil;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.CampusContext;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.Courseware;
import com.qiming.ai.entity.CoursewareAccessLog;
import com.qiming.ai.entity.CoursewareAnnotation;
import com.qiming.ai.entity.CoursewareGrant;
import com.qiming.ai.entity.CoursewareReview;
import com.qiming.ai.entity.CoursewareVersion;
import com.qiming.ai.entity.SysTodo;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.CoursewareAccessLogMapper;
import com.qiming.ai.mapper.CoursewareAnnotationMapper;
import com.qiming.ai.mapper.CoursewareGrantMapper;
import com.qiming.ai.mapper.CoursewareMapper;
import com.qiming.ai.mapper.CoursewareReviewMapper;
import com.qiming.ai.mapper.CoursewareVersionMapper;
import com.qiming.ai.mapper.SysTodoMapper;
import com.qiming.ai.mapper.SysUserMapper;
import com.qiming.ai.service.TodoService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * 课件在线化：公海/私海、版本迭代、教研审核设基线、授权与访问日志
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CoursewareService {

    private final CoursewareMapper coursewareMapper;
    private final CoursewareVersionMapper versionMapper;
    private final CoursewareGrantMapper grantMapper;
    private final CoursewareReviewMapper reviewMapper;
    private final CoursewareAccessLogMapper accessLogMapper;
    private final SysUserMapper userMapper;
    private final SysTodoMapper todoMapper;
    private final CoursewareStorageService storage;
    private final CoursewareConvertService convertService;
    private final CoursewareSceneService sceneService;
    private final CoursewareSceneRenderer sceneRenderer;
    private final CoursewareAnnotationMapper annotationMapper;
    private final AiGateway aiGateway;
    private final JwtUtil jwtUtil;
    private final TodoService todoService;
    private final ScopeService scopeService;
    private final ObjectMapper objectMapper;

    @Value("${qiming.courseware.play-token-minutes:90}")
    private long playTokenMinutes;
    @Value("${qiming.courseware.annotation-save-enabled:true}")
    private boolean annotationSaveEnabled;
    @Value("${qiming.clone-video.font:}")
    private String pageFontPath;

    private static final AtomicLong TEMP_CLEAN_AT = new AtomicLong(0);

    // ---------------- 上传与转换 ----------------

    public Map<String, Object> upload(org.springframework.web.multipart.MultipartFile file) {
        requireCoursewareRole();
        String token = storage.newToken();
        CoursewareConvertService.ConvertResult result = convertService.convert(file, UserContext.orgId(), token);
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("token", result.token());
        view.put("pageCount", result.pageCount());
        view.put("sourceName", result.sourceName());
        view.put("mediaCount", result.mediaCount());
        view.put("pages", previewPages(result.token(), result.pageCount()));
        return view;
    }

    private List<String> previewPages(String token, int pageCount) {
        List<String> pages = new ArrayList<>();
        int limit = Math.min(pageCount, 12);
        for (int i = 1; i <= limit; i++) {
            pages.add("/api/coursewares/preview/" + token + "/" + i);
        }
        return pages;
    }

    public byte[] previewPage(String token, int pageNo) {
        requireCoursewareRole();
        if (!token.matches("[a-zA-Z0-9]{8,64}")) {
            throw new BizException("预览参数异常");
        }
        Path file = storage.tempPages(token).resolve("p" + pageNo + ".jpg");
        if (!CoursewareWatermark.exists(file)) {
            throw new BizException(404, "预览页不存在");
        }
        return CoursewareWatermark.stamp(file, "QIMINGAI · PREVIEW · " + pageNo);
    }

    // ---------------- 课件列表与详情 ----------------

    public Map<String, Object> list(String keyword, String visibility, boolean mineOnly) {
        cleanTempIfNeeded();
        String role = UserContext.get().role();
        if ("PARENT".equals(role) || !hasCoursewareAccess()) {
            throw new BizException(403, "当前角色未开通课件库菜单权限，请联系校长在「系统设置 · 角色与权限」中开启");
        }
        LambdaQueryWrapper<Courseware> query = new LambdaQueryWrapper<Courseware>()
                .ne(Courseware::getStatus, "ARCHIVED")
                .and(w -> w.eq(Courseware::getOrgId, UserContext.orgId()).or().eq(Courseware::getOrgId, 0L));
        if (keyword != null && !keyword.isBlank()) {
            query.like(Courseware::getTitle, keyword.trim());
        }
        if (visibility != null && !visibility.isBlank() && !"ALL".equalsIgnoreCase(visibility)) {
            query.eq(Courseware::getVisibility, visibility.toUpperCase());
        }
        query.orderByDesc(Courseware::getUpdatedAt).orderByDesc(Courseware::getId).last("limit 200");
        List<Courseware> rows = coursewareMapper.selectList(query);
        if (rows.isEmpty()) {
            Map<String, Object> empty = new LinkedHashMap<>();
            empty.put("items", List.of());
            empty.put("stats", stats(List.of()));
            return empty;
        }
        Set<Long> coursewareIds = rows.stream().map(Courseware::getId).collect(Collectors.toCollection(LinkedHashSet::new));
        List<CoursewareVersion> versions = versionMapper.selectList(new LambdaQueryWrapper<CoursewareVersion>()
                .in(CoursewareVersion::getCoursewareId, coursewareIds)
                .orderByAsc(CoursewareVersion::getVersionNo));
        Map<Long, List<CoursewareVersion>> byCourseware = versions.stream()
                .collect(Collectors.groupingBy(CoursewareVersion::getCoursewareId));
        Map<Long, String> names = userNames(rows.stream().map(Courseware::getCreatedBy).collect(Collectors.toSet()));

        List<Map<String, Object>> items = new ArrayList<>();
        for (Courseware row : rows) {
            List<CoursewareVersion> own = byCourseware.getOrDefault(row.getId(), List.of());
            CoursewareVersion base = own.stream()
                    .filter(v -> Objects.equals(v.getId(), row.getLatestBaseVersionId()))
                    .findFirst().orElse(null);
            CoursewareVersion personal = own.stream()
                    .filter(v -> "PERSONAL".equals(v.getOwnerType())
                            && Objects.equals(v.getOwnerId(), UserContext.userId()))
                    .max(Comparator.comparing(CoursewareVersion::getId)).orElse(null);
            long pending = own.stream().filter(v -> "REVIEW".equals(v.getStatus())).count();
            if (mineOnly && personal == null) {
                continue;
            }
            Map<String, Object> item = coursewareMeta(row, names);
            if (base != null) {
                Map<String, Object> baseView = new LinkedHashMap<>();
                baseView.put("id", base.getId());
                baseView.put("versionNo", base.getVersionNo());
                baseView.put("pageCount", base.getPageCount());
                baseView.put("createdAt", base.getCreatedAt());
                baseView.put("createdByName", names.getOrDefault(base.getCreatedBy(), ""));
                item.put("baseVersion", baseView);
            }
            if (personal != null) {
                item.put("myVersion", versionBrief(personal));
            }
            item.put("pendingReview", pending);
            item.put("canManage", canManage(row));
            item.put("canTeach", canTeach(row));
            item.put("canDerive", canDerive(row));
            items.add(item);
        }
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("items", items);
        view.put("stats", stats(items));
        return view;
    }

    private Map<String, Object> stats(List<Map<String, Object>> items) {
        long platform = items.stream().filter(i -> "PLATFORM".equals(i.get("visibility"))).count();
        long org = items.stream().filter(i -> "ORG".equals(i.get("visibility"))).count();
        long pending = items.stream().mapToLong(i -> ((Number) i.getOrDefault("pendingReview", 0)).longValue()).sum();
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("total", items.size());
        stats.put("platform", platform);
        stats.put("org", org);
        stats.put("pendingReview", pending);
        return stats;
    }

    public Map<String, Object> detail(Long id) {
        Courseware courseware = requireCourseware(id);
        boolean manager = canManage(courseware);
        List<CoursewareVersion> versions = versionMapper.selectList(new LambdaQueryWrapper<CoursewareVersion>()
                .eq(CoursewareVersion::getCoursewareId, id)
                .orderByDesc(CoursewareVersion::getVersionNo));
        List<CoursewareVersion> visible = versions.stream()
                .filter(v -> manager || "BASE".equals(v.getOwnerType())
                        || Objects.equals(v.getOwnerId(), UserContext.userId()))
                .toList();
        Set<Long> userIds = visible.stream().map(CoursewareVersion::getCreatedBy)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        userIds.add(courseware.getCreatedBy());
        Map<Long, String> names = userNames(userIds);
        Map<Long, CoursewareReview> reviews = reviewMapper.selectList(new LambdaQueryWrapper<CoursewareReview>()
                        .eq(CoursewareReview::getCoursewareId, id)
                        .orderByDesc(CoursewareReview::getId))
                .stream().collect(Collectors.toMap(CoursewareReview::getVersionId, r -> r, (a, b) -> a));
        Map<Long, String> reviewerNames = userNames(reviews.values().stream()
                .map(CoursewareReview::getReviewerId).collect(Collectors.toCollection(LinkedHashSet::new)));

        List<Map<String, Object>> versionViews = visible.stream().map(v -> {
            Map<String, Object> view = versionBrief(v);
            view.put("createdByName", names.getOrDefault(v.getCreatedBy(), ""));
            CoursewareReview review = reviews.get(v.getId());
            if (review != null) {
                view.put("reviewResult", review.getResult());
                view.put("reviewComment", review.getComment());
                view.put("reviewedByName", reviewerNames.getOrDefault(review.getReviewerId(), ""));
                view.put("reviewedAt", review.getCreatedAt());
            }
            return view;
        }).toList();

        Map<String, Object> view = coursewareMeta(courseware, names);
        view.put("versions", versionViews);
        view.put("grants", manager ? grantViews(courseware) : List.of());
        view.put("canManage", manager);
        view.put("canTeach", canTeach(courseware));
        view.put("canDerive", canDerive(courseware));
        view.put("pageCount", courseware.getPageCount());
        return view;
    }

    private Map<String, Object> coursewareMeta(Courseware row, Map<Long, String> names) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", row.getId());
        item.put("title", row.getTitle());
        item.put("subject", row.getSubject());
        item.put("stage", row.getStage());
        item.put("description", row.getDescription());
        item.put("visibility", row.getVisibility());
        item.put("status", row.getStatus());
        item.put("pageCount", row.getPageCount());
        item.put("latestBaseVersionId", row.getLatestBaseVersionId());
        item.put("sourceCoursewareId", row.getSourceCoursewareId());
        item.put("createdByName", names.getOrDefault(row.getCreatedBy(), ""));
        item.put("createdAt", row.getCreatedAt());
        item.put("updatedAt", row.getUpdatedAt());
        item.put("coverUrl", "/api/coursewares/" + row.getId() + "/cover");
        return item;
    }

    private Map<String, Object> versionBrief(CoursewareVersion v) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", v.getId());
        view.put("versionNo", v.getVersionNo());
        view.put("ownerType", v.getOwnerType());
        view.put("ownerId", v.getOwnerId());
        view.put("status", v.getStatus());
        view.put("pageCount", v.getPageCount());
        view.put("note", v.getNote());
        view.put("sourceName", v.getSourceName());
        view.put("parentVersionId", v.getParentVersionId());
        view.put("createdBy", v.getCreatedBy());
        view.put("revision", v.getRevision() == null ? 0 : v.getRevision());
        view.put("createdAt", v.getCreatedAt());
        view.put("submittedAt", v.getSubmittedAt());
        view.put("reviewedAt", v.getReviewedAt());
        return view;
    }

    // ---------------- 新建 / 追加基线 / 克隆 ----------------

    public record CreateRequest(String title, String subject, String stage, String description,
                                String visibility, String token, String note, String sourceName) {
    }

    public Map<String, Object> create(CreateRequest request) {
        requireManager();
        String title = request.title() == null ? "" : request.title().trim();
        if (title.isEmpty()) {
            throw new BizException("请填写课件名称");
        }
        String token = request.token();
        if (token == null || token.isBlank()) {
            throw new BizException("请先上传课件文件并完成转换");
        }
        String visibility = "PLATFORM".equalsIgnoreCase(request.visibility()) ? "PLATFORM" : "ORG";
        if ("PLATFORM".equals(visibility) && !scopeService.isPlatformAdmin()) {
            throw new BizException(403, "平台公海课件仅平台管理员可维护");
        }
        int pages = countTempPages(token);
        if (pages <= 0) {
            throw new BizException("课件页图不存在，请重新上传");
        }
        Courseware courseware = new Courseware();
        courseware.setOrgId("PLATFORM".equals(visibility) ? 0L : UserContext.orgId());
        courseware.setTitle(title);
        courseware.setSubject(trimToNull(request.subject()));
        courseware.setStage(trimToNull(request.stage()));
        courseware.setDescription(trimToNull(request.description()));
        courseware.setVisibility(visibility);
        courseware.setStatus("ACTIVE");
        courseware.setPageCount(pages);
        courseware.setCreatedBy(UserContext.userId());
        courseware.setCreatedAt(LocalDateTime.now());
        courseware.setUpdatedAt(LocalDateTime.now());
        coursewareMapper.insert(courseware);

        CoursewareVersion version = newBaseVersion(courseware, token, pages, request.note(),
                request.sourceName(), true);
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", courseware.getId());
        view.put("versionId", version.getId());
        view.put("pageCount", pages);
        return view;
    }

    public record AddVersionRequest(String token, String note, String sourceName, Boolean promote) {
    }

    public Map<String, Object> addBaseVersion(Long coursewareId, AddVersionRequest request) {
        Courseware courseware = requireCourseware(coursewareId);
        if (!canManage(courseware)) {
            throw new BizException(403, "只有校长或平台管理员可以维护基线课件");
        }
        String token = request.token();
        if (token == null || token.isBlank()) {
            throw new BizException("请先上传课件文件并完成转换");
        }
        int pages = countTempPages(token);
        if (pages <= 0) {
            throw new BizException("课件页图不存在，请重新上传");
        }
        CoursewareVersion version = newBaseVersion(courseware, token, pages, request.note(),
                request.sourceName(), true);
        return versionBrief(version);
    }

    private CoursewareVersion newBaseVersion(Courseware courseware, String token, int pages,
                                             String note, String sourceName, boolean promote) {
        CoursewareVersion version = new CoursewareVersion();
        version.setCoursewareId(courseware.getId());
        version.setVersionNo(nextVersionNo(courseware.getId()));
        version.setOwnerType("BASE");
        version.setOwnerId(courseware.getOrgId());
        version.setStatus("APPROVED");
        version.setPageCount(pages);
        version.setMetaJson(readTempMetaJson(token, pages));
        CoursewareScene tempScene = readTempScene(token, pages);
        if (tempScene != null) {
            VersionContent initial = new VersionContent("", new LinkedHashMap<>(), new LinkedHashMap<>());
            initial.scene = tempScene;
            try {
                version.setContentJson(objectMapper.writeValueAsString(initial));
            } catch (Exception e) {
                log.warn("serialize temp scene failed: {}", e.getMessage());
            }
        }
        version.setRevision(0);
        version.setNote(trimToNull(note));
        version.setSourceName(trimToNull(sourceName));
        version.setCreatedBy(UserContext.userId());
        version.setCreatedAt(LocalDateTime.now());
        version.setUpdatedAt(LocalDateTime.now());
        version.setReviewedAt(LocalDateTime.now());
        versionMapper.insert(version);
        version.setDirRef(storage.dirRef(courseware.getOrgId(), courseware.getId(), version.getId()));
        versionMapper.updateById(version);
        storage.promote(storage.tempPages(token), storage.versionDir(version.getDirRef()));
        if (promote) {
            archiveOtherBases(courseware.getId(), version.getId());
            courseware.setLatestBaseVersionId(version.getId());
            courseware.setPageCount(pages);
            courseware.setUpdatedAt(LocalDateTime.now());
            coursewareMapper.updateById(courseware);
        }
        return version;
    }

    public Map<String, Object> cloneToOrg(Long coursewareId) {
        Courseware source = requireCourseware(coursewareId);
        if (!"PLATFORM".equals(source.getVisibility())) {
            throw new BizException("只有平台公海课件才需要导入到机构私海");
        }
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin() && !scopeService.hasMenu("/pc/courseware-review")) {
            throw new BizException(403, "当前角色未开通教研审核菜单权限，不能导入公海课件");
        }
        if (!orgGranted(source)) {
            throw new BizException(403, "该公海课件未授权给当前机构使用");
        }
        CoursewareVersion sourceVersion = source.getLatestBaseVersionId() == null ? null
                : versionMapper.selectById(source.getLatestBaseVersionId());
        if (sourceVersion == null) {
            throw new BizException("公海课件还没有基线版本");
        }
        Courseware imported = coursewareMapper.selectOne(new LambdaQueryWrapper<Courseware>()
                .eq(Courseware::getOrgId, UserContext.orgId())
                .eq(Courseware::getSourceCoursewareId, source.getId())
                .eq(Courseware::getStatus, "ACTIVE")
                .last("limit 1"));
        if (imported != null) {
            throw new BizException("这份公海课件已经导入过机构私海（" + imported.getTitle()
                    + "），不需要重复导入；不需要的话可在课件卡片上删除");
        }
        Courseware target = new Courseware();
        target.setOrgId(UserContext.orgId());
        String cloneTitle = source.getTitle() + "（本机构版）";
        target.setTitle(cloneTitle.length() > 155 ? cloneTitle.substring(0, 155) : cloneTitle);
        target.setSubject(source.getSubject());
        target.setStage(source.getStage());
        target.setDescription(source.getDescription());
        target.setVisibility("ORG");
        target.setStatus("ACTIVE");
        target.setPageCount(sourceVersion.getPageCount());
        target.setSourceCoursewareId(source.getId());
        target.setCreatedBy(UserContext.userId());
        target.setCreatedAt(LocalDateTime.now());
        target.setUpdatedAt(LocalDateTime.now());
        coursewareMapper.insert(target);

        CoursewareVersion version = new CoursewareVersion();
        version.setCoursewareId(target.getId());
        version.setVersionNo(1);
        version.setOwnerType("BASE");
        version.setOwnerId(target.getOrgId());
        version.setStatus("APPROVED");
        version.setPageCount(sourceVersion.getPageCount());
        version.setNote("从平台公海导入");
        version.setSourceName(sourceVersion.getSourceName());
        version.setContentJson(sourceVersion.getContentJson());
        version.setMetaJson(sourceVersion.getMetaJson());
        version.setRevision(0);
        version.setCreatedBy(UserContext.userId());
        version.setCreatedAt(LocalDateTime.now());
        version.setUpdatedAt(LocalDateTime.now());
        version.setReviewedAt(LocalDateTime.now());
        versionMapper.insert(version);
        version.setDirRef(storage.dirRef(target.getOrgId(), target.getId(), version.getId()));
        versionMapper.updateById(version);
        storage.copyDir(storage.versionDir(sourceVersion.getDirRef()), storage.versionDir(version.getDirRef()));

        target.setLatestBaseVersionId(version.getId());
        coursewareMapper.updateById(target);

        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", target.getId());
        view.put("versionId", version.getId());
        view.put("pageCount", version.getPageCount());
        return view;
    }

    // ---------------- 个人派生版本 ----------------

    public record DeriveRequest(Long sourceVersionId, String mode, String token, String note,
                                String sourceName) {
    }

    public Map<String, Object> derive(Long coursewareId, DeriveRequest request) {
        Courseware courseware = requireCourseware(coursewareId);
        if (!hasCoursewareAccess()) {
            throw new BizException(403, "当前角色未开通课件库菜单权限，请联系校长在「系统设置 · 角色与权限」中开启");
        }
        if (!canTeach(courseware)) {
            throw new BizException(403, "该课件未授权给你使用");
        }
        if (!canDerive(courseware)) {
            throw new BizException(403, "该课件已关闭改版权限，请联系校长");
        }
        CoursewareVersion source = request.sourceVersionId() != null
                ? versionMapper.selectById(request.sourceVersionId())
                : (courseware.getLatestBaseVersionId() == null ? null
                : versionMapper.selectById(courseware.getLatestBaseVersionId()));
        if (source == null || !Objects.equals(source.getCoursewareId(), coursewareId)) {
            throw new BizException("基线版本不存在");
        }
        if (!"APPROVED".equals(source.getStatus()) && !"ARCHIVED".equals(source.getStatus())) {
            throw new BizException("只能基于已通过审核的版本改版");
        }
        boolean replace = "REPLACE".equalsIgnoreCase(request.mode());
        int pages;
        if (replace) {
            pages = countTempPages(request.token());
            if (pages <= 0) {
                throw new BizException("请先上传改版后的课件文件");
            }
        } else {
            pages = source.getPageCount() == null ? 0 : source.getPageCount();
        }
        CoursewareVersion version = new CoursewareVersion();
        version.setCoursewareId(coursewareId);
        version.setVersionNo(nextVersionNo(coursewareId));
        version.setParentVersionId(source.getId());
        version.setOwnerType("PERSONAL");
        version.setOwnerId(UserContext.userId());
        version.setStatus("DRAFT");
        version.setPageCount(pages);
        version.setNote(trimToNull(request.note()));
        version.setSourceName(replace ? trimToNull(request.sourceName()) : source.getSourceName());
        if (replace) {
            CoursewareScene tempScene = readTempScene(request.token(), pages);
            if (tempScene != null) {
                VersionContent initial = new VersionContent("", new LinkedHashMap<>(), new LinkedHashMap<>());
                initial.scene = tempScene;
                try {
                    version.setContentJson(objectMapper.writeValueAsString(initial));
                } catch (Exception e) {
                    log.warn("serialize replace scene failed: {}", e.getMessage());
                }
            }
        } else {
            version.setContentJson(source.getContentJson());
        }
        version.setMetaJson(replace ? readTempMetaJson(request.token(), pages) : source.getMetaJson());
        version.setRevision(0);
        version.setCreatedBy(UserContext.userId());
        version.setCreatedAt(LocalDateTime.now());
        version.setUpdatedAt(LocalDateTime.now());
        versionMapper.insert(version);
        version.setDirRef(storage.dirRef(courseware.getOrgId(), coursewareId, version.getId()));
        versionMapper.updateById(version);
        if (replace) {
            storage.promote(storage.tempPages(request.token()), storage.versionDir(version.getDirRef()));
        } else {
            storage.copyDir(storage.versionDir(source.getDirRef()), storage.versionDir(version.getDirRef()));
        }
        return versionBrief(version);
    }

    public Map<String, Object> updateContent(Long versionId, VersionContent content) {
        CoursewareVersion version = requireEditableVersion(versionId);
        int currentRevision = version.getRevision() == null ? 0 : version.getRevision();
        if (content != null && content.revision != null && content.revision != currentRevision) {
            throw new BizException(409, "当前版本已被其他人修改（你的版本号 " + content.revision
                    + "，最新 " + currentRevision + "），请刷新后再保存");
        }
        VersionContent old = readContent(version.getContentJson());
        int pageCount = version.getPageCount() == null ? 0 : version.getPageCount();
        String summary = content != null && content.summary() != null
                ? truncateText(content.summary().trim(), 2000) : (old == null ? null : old.summary());
        Map<String, String> notes = content != null && content.notes() != null
                ? sanitizeNotes(content.notes(), pageCount) : (old == null ? null : old.notes());
        CoursewareScene scene;
        Map<String, List<PageOverlay>> overlays;
        if (content != null && content.scene != null) {
            sceneService.requireScenePageCount(content.scene, pageCount);
            scene = sceneService.sanitize(content.scene, pageCount);
            overlays = deriveOverlays(scene);
        } else if (content != null && content.overlays != null) {
            overlays = sanitizeOverlays(content.overlays(), pageCount);
            scene = sceneService.fromLegacy(pageCount, overlays);
        } else {
            CoursewareScene existing = old == null ? null : old.scene;
            overlays = old == null || old.overlays == null ? new LinkedHashMap<>() : old.overlays();
            scene = sceneService.ensureScene(existing, pageCount, overlays);
            overlays = deriveOverlays(scene);
        }
        VersionContent merged = new VersionContent(summary,
                notes == null ? new LinkedHashMap<>() : notes, overlays);
        merged.scene = scene;
        merged.revision = null;
        try {
            version.setContentJson(objectMapper.writeValueAsString(merged));
            CoursewareDocMeta meta = readMeta(version);
            normalizeMeta(meta, pageCount);
            syncMetaTextsFromScene(meta, scene);
            version.setMetaJson(objectMapper.writeValueAsString(meta));
        } catch (Exception e) {
            throw new BizException("内容保存失败");
        }
        version.setRevision(currentRevision + 1);
        version.setUpdatedAt(LocalDateTime.now());
        versionMapper.updateById(version);
        Map<String, Object> view = versionBrief(version);
        view.put("summary", summary == null ? "" : summary);
        view.put("notes", merged.notes);
        view.put("overlays", merged.overlays);
        view.put("revision", version.getRevision());
        view.put("updatedAt", version.getUpdatedAt());
        return view;
    }

    public static class VersionContent {
        public String summary;
        public Map<String, String> notes = new LinkedHashMap<>();
        public Map<String, List<PageOverlay>> overlays = new LinkedHashMap<>();
        public CoursewareScene scene;
        /** 客户端保存时携带的期望版本号，用于冲突检测；落库后不保留在 JSON 中 */
        public Integer revision;

        public VersionContent() {
        }

        public VersionContent(String summary, Map<String, String> notes, Map<String, List<PageOverlay>> overlays) {
            this.summary = summary;
            this.notes = notes == null ? new LinkedHashMap<>() : notes;
            this.overlays = overlays == null ? new LinkedHashMap<>() : overlays;
        }

        public String summary() {
            return summary;
        }

        public Map<String, String> notes() {
            return notes;
        }

        public Map<String, List<PageOverlay>> overlays() {
            return overlays;
        }
    }

    public record PageOverlay(String id, String text, Double x, Double y, Double w,
                              Double fontSize, String color, String bg, Boolean bold) {
    }

    public Map<String, Object> submit(Long versionId) {
        CoursewareVersion version = requireVersion(versionId);
        Courseware courseware = requireCourseware(version.getCoursewareId());
        if (!Objects.equals(version.getCreatedBy(), UserContext.userId())
                && !canManage(courseware)) {
            throw new BizException(403, "只能提交自己创建的版本");
        }
        if (!List.of("DRAFT", "REJECTED").contains(version.getStatus())) {
            throw new BizException("该版本已提交或已生效，无需重复提交");
        }
        version.setStatus("REVIEW");
        version.setSubmittedAt(LocalDateTime.now());
        version.setUpdatedAt(LocalDateTime.now());
        versionMapper.updateById(version);
        todoService.createIfAbsent(courseware.getOrgId() == 0 ? UserContext.orgId() : courseware.getOrgId(),
                null, "COURSEWARE_REVIEW",
                "课件改版待审核：" + courseware.getTitle(),
                UserContext.get().name() + " 提交了改版（第 " + version.getVersionNo() + " 版），请教研审核后决定是否设为基线",
                "COURSEWARE_VERSION", version.getId(), null, LocalDateTime.now().plusDays(3));
        return versionBrief(version);
    }

    // ---------------- 教研审核 ----------------

    public List<Map<String, Object>> reviewQueue() {
        if (!canReview()) {
            throw new BizException(403, "当前角色未开通教研审核菜单权限，请联系校长在「系统设置 · 角色与权限」中开启");
        }
        List<CoursewareVersion> versions = versionMapper.selectList(new LambdaQueryWrapper<CoursewareVersion>()
                .eq(CoursewareVersion::getStatus, "REVIEW")
                .orderByAsc(CoursewareVersion::getSubmittedAt)
                .last("limit 100"));
        if (versions.isEmpty()) {
            return List.of();
        }
        Set<Long> coursewareIds = versions.stream().map(CoursewareVersion::getCoursewareId)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        Map<Long, Courseware> coursewares = coursewareMapper.selectList(new LambdaQueryWrapper<Courseware>()
                        .in(Courseware::getId, coursewareIds)
                        .and(w -> w.eq(Courseware::getOrgId, UserContext.orgId()).or().eq(Courseware::getOrgId, 0L)))
                .stream().collect(Collectors.toMap(Courseware::getId, Function.identity()));
        Map<Long, String> names = userNames(versions.stream().map(CoursewareVersion::getCreatedBy)
                .collect(Collectors.toCollection(LinkedHashSet::new)));
        List<Map<String, Object>> items = new ArrayList<>();
        for (CoursewareVersion version : versions) {
            Courseware courseware = coursewares.get(version.getCoursewareId());
            if (courseware == null || !canManage(courseware)) {
                continue;
            }
            CoursewareVersion base = courseware.getLatestBaseVersionId() == null ? null
                    : versionMapper.selectById(courseware.getLatestBaseVersionId());
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("versionId", version.getId());
            item.put("coursewareId", courseware.getId());
            item.put("coursewareTitle", courseware.getTitle());
            item.put("subject", courseware.getSubject());
            item.put("visibility", courseware.getVisibility());
            item.put("versionNo", version.getVersionNo());
            item.put("pageCount", version.getPageCount());
            item.put("note", version.getNote());
            item.put("teacherName", names.getOrDefault(version.getCreatedBy(), ""));
            item.put("submittedAt", version.getSubmittedAt());
            item.put("baseVersionId", base == null ? null : base.getId());
            item.put("baseVersionNo", base == null ? null : base.getVersionNo());
            item.put("basePageCount", base == null ? null : base.getPageCount());
            item.put("baseUpdatedAt", base == null ? null : base.getCreatedAt());
            item.put("parentVersionId", version.getParentVersionId());
            items.add(item);
        }
        return items;
    }

    /**
     * 已审记录：通过 / 驳回都留痕，校长随时回看审核结论与意见
     */
    public List<Map<String, Object>> reviewHistory(Integer days) {
        if (!canReview()) {
            throw new BizException(403, "当前角色未开通教研审核菜单权限，不能查看审核记录");
        }
        int span = days == null || days <= 0 ? 30 : Math.min(days, 365);
        List<CoursewareReview> reviews = reviewMapper.selectList(new LambdaQueryWrapper<CoursewareReview>()
                .eq(CoursewareReview::getOrgId, UserContext.orgId())
                .ge(CoursewareReview::getCreatedAt, LocalDateTime.now().minusDays(span))
                .orderByDesc(CoursewareReview::getId)
                .last("limit 200"));
        if (reviews.isEmpty()) {
            return List.of();
        }
        Set<Long> versionIds = reviews.stream().map(CoursewareReview::getVersionId)
                .filter(Objects::nonNull).collect(Collectors.toCollection(LinkedHashSet::new));
        Map<Long, CoursewareVersion> versions = versionIds.isEmpty() ? Map.of()
                : versionMapper.selectBatchIds(versionIds).stream()
                .collect(Collectors.toMap(CoursewareVersion::getId, Function.identity()));
        Set<Long> coursewareIds = reviews.stream().map(CoursewareReview::getCoursewareId)
                .filter(Objects::nonNull).collect(Collectors.toCollection(LinkedHashSet::new));
        Map<Long, Courseware> coursewares = coursewareIds.isEmpty() ? Map.of()
                : coursewareMapper.selectBatchIds(coursewareIds).stream()
                .collect(Collectors.toMap(Courseware::getId, Function.identity()));
        Set<Long> userIds = reviews.stream().map(CoursewareReview::getReviewerId)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        versions.values().forEach(v -> userIds.add(v.getCreatedBy()));
        Map<Long, String> names = userNames(userIds);

        List<Map<String, Object>> items = new ArrayList<>();
        for (CoursewareReview review : reviews) {
            CoursewareVersion version = versions.get(review.getVersionId());
            Courseware courseware = coursewares.get(review.getCoursewareId());
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", review.getId());
            item.put("coursewareId", review.getCoursewareId());
            item.put("coursewareTitle", courseware == null ? "已删除的课件" : courseware.getTitle());
            item.put("visibility", courseware == null ? null : courseware.getVisibility());
            item.put("versionNo", version == null ? null : version.getVersionNo());
            item.put("pageCount", version == null ? null : version.getPageCount());
            item.put("teacherName", version == null ? "" : names.getOrDefault(version.getCreatedBy(), ""));
            item.put("reviewerName", names.getOrDefault(review.getReviewerId(), ""));
            item.put("result", review.getResult());
            item.put("comment", review.getComment());
            item.put("createdAt", review.getCreatedAt());
            item.put("today", review.getCreatedAt() != null
                    && review.getCreatedAt().toLocalDate().equals(LocalDateTime.now().toLocalDate()));
            items.add(item);
        }
        return items;
    }

    public record ReviewRequest(String result, String comment, Boolean setAsBase) {
    }

    /**
     * 审核角标：待审数量与今日已审数量，刷新页面后仍然准确
     */
    public Map<String, Object> reviewStats() {
        long pending = 0;
        List<CoursewareVersion> versions = versionMapper.selectList(new LambdaQueryWrapper<CoursewareVersion>()
                .eq(CoursewareVersion::getStatus, "REVIEW"));
        if (!versions.isEmpty()) {
            Set<Long> coursewareIds = versions.stream().map(CoursewareVersion::getCoursewareId)
                    .collect(Collectors.toCollection(LinkedHashSet::new));
            List<Courseware> coursewares = coursewareMapper.selectList(new LambdaQueryWrapper<Courseware>()
                    .in(Courseware::getId, coursewareIds)
                    .and(w -> w.eq(Courseware::getOrgId, UserContext.orgId()).or().eq(Courseware::getOrgId, 0L)));
            Set<Long> allowed = coursewares.stream().filter(this::canManage).map(Courseware::getId)
                    .collect(Collectors.toSet());
            pending = versions.stream().filter(v -> allowed.contains(v.getCoursewareId())).count();
        }
        long reviewedToday = 0;
        if (canReview()) {
            reviewedToday = reviewMapper.selectCount(new LambdaQueryWrapper<CoursewareReview>()
                    .eq(CoursewareReview::getOrgId, UserContext.orgId())
                    .ge(CoursewareReview::getCreatedAt, LocalDateTime.now().toLocalDate().atStartOfDay()));
        }
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("pending", pending);
        stats.put("reviewedToday", reviewedToday);
        return stats;
    }

    public Map<String, Object> review(Long versionId, ReviewRequest request) {
        CoursewareVersion version = requireVersion(versionId);
        Courseware courseware = requireCourseware(version.getCoursewareId());
        if (!canManage(courseware)) {
            throw new BizException(403, "只有校长或平台管理员可以审核课件");
        }
        if (!"REVIEW".equals(version.getStatus())) {
            throw new BizException("该版本不在待审核状态");
        }
        boolean pass = "PASS".equalsIgnoreCase(request.result());
        version.setStatus(pass ? "APPROVED" : "REJECTED");
        version.setReviewedAt(LocalDateTime.now());
        version.setUpdatedAt(LocalDateTime.now());
        boolean setAsBase = pass && !Boolean.FALSE.equals(request.setAsBase());
        if (setAsBase) {
            version.setOwnerType("BASE");
            version.setOwnerId(courseware.getOrgId());
        }
        versionMapper.updateById(version);

        CoursewareReview review = new CoursewareReview();
        review.setOrgId(courseware.getOrgId() == 0 ? UserContext.orgId() : courseware.getOrgId());
        review.setCoursewareId(courseware.getId());
        review.setVersionId(version.getId());
        review.setReviewerId(UserContext.userId());
        review.setResult(pass ? "PASS" : "REJECT");
        review.setComment(trimToNull(request.comment()));
        review.setCreatedAt(LocalDateTime.now());
        reviewMapper.insert(review);

        if (setAsBase) {
            archiveOtherBases(courseware.getId(), version.getId());
            courseware.setLatestBaseVersionId(version.getId());
            courseware.setPageCount(version.getPageCount());
            courseware.setUpdatedAt(LocalDateTime.now());
            coursewareMapper.updateById(courseware);
        }
        closeReviewTodo(version.getId());
        todoService.create(UserContext.orgId(), null, "COURSEWARE_REVIEW_RESULT",
                (pass ? "课件改版已通过：" : "课件改版被驳回：") + courseware.getTitle(),
                (pass ? (setAsBase ? "已设为机构新基线，后续老师打开即用这一版。" : "已通过审核，保留为个人版本。")
                        : ("驳回意见：" + (request.comment() == null ? "请按教研要求调整后再提交" : request.comment()))),
                "COURSEWARE_VERSION", version.getId(), version.getCreatedBy(), LocalDateTime.now().plusDays(3));

        Map<String, Object> view = versionBrief(version);
        view.put("coursewareId", courseware.getId());
        view.put("latestBaseVersionId", courseware.getLatestBaseVersionId());
        return view;
    }

    public Map<String, Object> rollback(Long coursewareId, Long versionId) {
        Courseware courseware = requireCourseware(coursewareId);
        if (!canManage(courseware)) {
            throw new BizException(403, "只有校长或平台管理员可以回滚基线");
        }
        CoursewareVersion version = requireVersion(versionId);
        if (!Objects.equals(version.getCoursewareId(), coursewareId)) {
            throw new BizException("版本不属于该课件");
        }
        if (!"BASE".equals(version.getOwnerType())) {
            throw new BizException("只有基线版本可以设为当前基线");
        }
        version.setStatus("APPROVED");
        version.setReviewedAt(LocalDateTime.now());
        version.setUpdatedAt(LocalDateTime.now());
        versionMapper.updateById(version);
        archiveOtherBases(coursewareId, versionId);
        courseware.setLatestBaseVersionId(versionId);
        courseware.setPageCount(version.getPageCount());
        courseware.setUpdatedAt(LocalDateTime.now());
        coursewareMapper.updateById(courseware);
        return versionBrief(version);
    }

    public Map<String, Object> archiveCourseware(Long id) {
        Courseware courseware = requireCourseware(id);
        if (!canManage(courseware)) {
            throw new BizException(403, "只有校长或平台管理员可以下架课件");
        }
        courseware.setStatus("ARCHIVED");
        courseware.setUpdatedAt(LocalDateTime.now());
        coursewareMapper.updateById(courseware);
        return Map.of("id", id);
    }

    // ---------------- 授权 ----------------

    public record GrantRequest(String targetType, Long targetId, Integer canTeach,
                               Integer canEdit, LocalDateTime expireAt) {
    }

    public Map<String, Object> addGrant(Long coursewareId, GrantRequest request) {
        Courseware courseware = requireCourseware(coursewareId);
        if (!canManage(courseware)) {
            throw new BizException(403, "只有校长或平台管理员可以配置授权");
        }
        String targetType = request.targetType() == null ? "ORG" : request.targetType().toUpperCase();
        if (!List.of("ORG", "CAMPUS", "ROLE", "USER").contains(targetType)) {
            throw new BizException("授权对象类型不正确");
        }
        if (("CAMPUS".equals(targetType) || "USER".equals(targetType)) && request.targetId() == null) {
            throw new BizException("请选择授权对象");
        }
        CoursewareGrant grant = new CoursewareGrant();
        grant.setOrgId(courseware.getOrgId() == 0 ? UserContext.orgId() : courseware.getOrgId());
        grant.setCoursewareId(coursewareId);
        grant.setTargetType(targetType);
        grant.setTargetId("ROLE".equals(targetType) ? null : request.targetId());
        grant.setCanTeach(request.canTeach() == null || request.canTeach() == 1 ? 1 : 0);
        grant.setCanEdit(request.canEdit() != null && request.canEdit() == 1 ? 1 : 0);
        grant.setExpireAt(request.expireAt());
        grant.setCreatedBy(UserContext.userId());
        grant.setCreatedAt(LocalDateTime.now());
        grantMapper.insert(grant);
        return grantView(grant, userNames(Set.of(grant.getCreatedBy())));
    }

    public Map<String, Object> deleteGrant(Long grantId) {
        CoursewareGrant grant = grantMapper.selectById(grantId);
        if (grant == null) {
            throw new BizException("授权记录不存在");
        }
        Courseware courseware = requireCourseware(grant.getCoursewareId());
        if (!canManage(courseware)) {
            throw new BizException(403, "只有校长或平台管理员可以取消授权");
        }
        grantMapper.deleteById(grantId);
        return Map.of("id", grantId);
    }

    private List<Map<String, Object>> grantViews(Courseware courseware) {
        List<CoursewareGrant> grants = grantMapper.selectList(new LambdaQueryWrapper<CoursewareGrant>()
                .eq(CoursewareGrant::getCoursewareId, courseware.getId())
                .orderByDesc(CoursewareGrant::getId));
        Map<Long, String> names = userNames(grants.stream().map(CoursewareGrant::getCreatedBy)
                .collect(Collectors.toCollection(LinkedHashSet::new)));
        Set<Long> userIds = grants.stream().filter(g -> "USER".equals(g.getTargetType()))
                .map(CoursewareGrant::getTargetId).collect(Collectors.toCollection(LinkedHashSet::new));
        Map<Long, String> targetUsers = userNames(userIds);
        return grants.stream().map(g -> {
            Map<String, Object> view = grantView(g, names);
            if ("USER".equals(g.getTargetType())) {
                view.put("targetName", targetUsers.getOrDefault(g.getTargetId(), ""));
            }
            return view;
        }).toList();
    }

    private Map<String, Object> grantView(CoursewareGrant grant, Map<Long, String> names) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", grant.getId());
        view.put("targetType", grant.getTargetType());
        view.put("targetId", grant.getTargetId());
        view.put("canTeach", grant.getCanTeach());
        view.put("canEdit", grant.getCanEdit());
        view.put("expireAt", grant.getExpireAt());
        view.put("createdByName", names.getOrDefault(grant.getCreatedBy(), ""));
        view.put("createdAt", grant.getCreatedAt());
        return view;
    }

    // ---------------- 播放 ----------------

    public Map<String, Object> play(Long coursewareId, Long versionId, HttpServletRequest request, boolean preview) {
        Courseware courseware = requireCourseware(coursewareId);
        // 平台公海课件对所有机构免费预览，上课/派发仍需授权
        boolean platformPreview = preview && "PLATFORM".equals(courseware.getVisibility());
        CoursewareVersion version;
        if (versionId != null) {
            version = requireVersion(versionId);
            if (!Objects.equals(version.getCoursewareId(), coursewareId)) {
                throw new BizException("版本不属于该课件");
            }
            boolean mine = "PERSONAL".equals(version.getOwnerType())
                    && Objects.equals(version.getOwnerId(), UserContext.userId());
            if (!mine && !canManage(courseware)) {
                if ("PERSONAL".equals(version.getOwnerType())) {
                    throw new BizException(403, "其他老师的个人改版不对你开放");
                }
                if (!canTeach(courseware) && !platformPreview) {
                    throw new BizException(403, "该课件未授权给你使用");
                }
                if (!"APPROVED".equals(version.getStatus())) {
                    throw new BizException(403, "该版本尚未通过审核");
                }
            }
        } else {
            if (!canTeach(courseware) && !platformPreview) {
                throw new BizException(403, "该课件未授权给你使用");
            }
            Long baseId = courseware.getLatestBaseVersionId();
            if (baseId == null) {
                throw new BizException("该课件还没有可用版本");
            }
            version = requireVersion(baseId);
        }
        // 校长/平台的预览与审核对比不计入老师授课日志，日志只看真实使用
        CoursewareAccessLog accessLog = null;
        if (!canManage(courseware) && !platformPreview) {
            accessLog = new CoursewareAccessLog();
            accessLog.setOrgId(UserContext.orgId());
            accessLog.setCoursewareId(coursewareId);
            accessLog.setVersionId(version.getId());
            accessLog.setUserId(UserContext.userId());
            accessLog.setPageNo(1);
            accessLog.setDuration(0);
            accessLog.setIp(clientIp(request));
            accessLog.setDevice(deviceOf(request));
            accessLog.setCreatedAt(LocalDateTime.now());
            accessLogMapper.insert(accessLog);
        }

        String playToken = jwtUtil.generatePlayToken(UserContext.userId(), UserContext.orgId(),
                version.getId(), accessLog == null ? null : accessLog.getId(), playTokenMinutes);
        SysUser user = userMapper.selectById(UserContext.userId());
        String phone = user == null || user.getPhone() == null ? "" : user.getPhone();
        String tail = phone.length() >= 4 ? phone.substring(phone.length() - 4) : phone;

        int pageCount = version.getPageCount() == null ? 0 : version.getPageCount();
        CoursewareDocMeta meta = readMeta(version);
        normalizeMeta(meta, pageCount);
        List<Map<String, Object>> pages = new ArrayList<>();
        for (int i = 1; i <= pageCount; i++) {
            Map<String, Object> page = new LinkedHashMap<>();
            page.put("no", i);
            page.put("url", "/api/coursewares/pages/" + version.getId() + "/" + i);
            page.put("media", mediaViews(version.getId(), meta, i));
            pages.add(page);
        }
        VersionContent content = contentSafe(version);
        CoursewareScene scene = sceneService.ensureScene(content.scene, pageCount, content.overlays());
        Map<String, Object> watermark = new LinkedHashMap<>();
        watermark.put("name", UserContext.get().name());
        watermark.put("phoneTail", tail);
        watermark.put("time", LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")));
        watermark.put("code", "U" + UserContext.userId() + "-L"
                + (accessLog == null ? "0" : accessLog.getId()));

        Map<String, Object> view = new LinkedHashMap<>();
        view.put("coursewareId", coursewareId);
        view.put("title", courseware.getTitle());
        view.put("versionId", version.getId());
        view.put("versionNo", version.getVersionNo());
        view.put("versionStatus", version.getStatus());
        view.put("ownerType", version.getOwnerType());
        view.put("pageCount", pageCount);
        view.put("playToken", playToken);
        view.put("expireMinutes", playTokenMinutes);
        view.put("accessLogId", accessLog == null ? null : accessLog.getId());
        view.put("pages", pages);
        view.put("watermark", watermark);
        view.put("notes", content.notes() == null ? Map.of() : content.notes());
        view.put("summary", content.summary() == null ? "" : content.summary());
        view.put("overlays", deriveOverlays(scene));
        view.put("scene", scene);
        view.put("revision", version.getRevision() == null ? 0 : version.getRevision());
        view.put("annotationSaveEnabled", annotationSaveEnabled && !platformPreview);
        return view;
    }

    public byte[] page(String playToken, Long versionId, int pageNo, HttpServletRequest request) {
        JwtUtil.PlayClaim claim = jwtUtil.parsePlayToken(playToken);
        if (!Objects.equals(claim.userId(), UserContext.userId())) {
            throw new BizException(403, "播放凭证与当前账号不匹配");
        }
        if (!Objects.equals(claim.versionId(), versionId)) {
            throw new BizException(403, "播放凭证与课件版本不匹配");
        }
        CoursewareVersion version = requireVersion(versionId);
        Courseware courseware = requireCourseware(version.getCoursewareId());
        int pageCount = version.getPageCount() == null ? 0 : version.getPageCount();
        if (pageNo < 1 || pageNo > pageCount) {
            throw new BizException(404, "页码超出范围");
        }
        Path file = storage.pageFile(version.getDirRef(), pageNo);
        if (!CoursewareWatermark.exists(file)) {
            throw new BizException(404, "页图不存在，请重新上传课件");
        }
        String mark = "QIMINGAI U" + UserContext.userId() + " L" + (claim.logId() == null ? "-" : claim.logId())
                + " " + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd HH:mm"));
        byte[] bytes = CoursewareWatermark.stamp(file, mark.length() > 96 ? mark.substring(0, 96) : mark);
        updateAccess(claim.logId(), pageNo);
        return bytes;
    }

    private void updateAccess(Long logId, int pageNo) {
        if (logId == null) {
            return;
        }
        CoursewareAccessLog log = accessLogMapper.selectById(logId);
        if (log == null) {
            return;
        }
        if (pageNo > (log.getPageNo() == null ? 1 : log.getPageNo())) {
            log.setPageNo(pageNo);
        }
        if (log.getCreatedAt() != null) {
            long seconds = java.time.Duration.between(log.getCreatedAt(), LocalDateTime.now()).getSeconds();
            log.setDuration((int) Math.min(Integer.MAX_VALUE, seconds));
        }
        accessLogMapper.updateById(log);
    }

    public Map<String, Object> access(Long versionId, Integer pageNo, Integer duration) {
        requireVersion(versionId);
        CoursewareAccessLog last = accessLogMapper.selectOne(new LambdaQueryWrapper<CoursewareAccessLog>()
                .eq(CoursewareAccessLog::getVersionId, versionId)
                .eq(CoursewareAccessLog::getUserId, UserContext.userId())
                .orderByDesc(CoursewareAccessLog::getId)
                .last("limit 1"));
        if (last == null) {
            return Map.of("ok", true);
        }
        if (pageNo != null) {
            last.setPageNo(pageNo);
        }
        if (duration != null) {
            last.setDuration(duration);
        } else if (last.getCreatedAt() != null) {
            long seconds = java.time.Duration.between(last.getCreatedAt(), LocalDateTime.now()).getSeconds();
            last.setDuration((int) Math.min(Integer.MAX_VALUE, seconds));
        }
        accessLogMapper.updateById(last);
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("ok", true);
        view.put("logId", last.getId());
        return view;
    }

    /**
     * 课件封面：可见性与课件库列表（{@link #list}）保持同一口径——
     * 本机构私海（org_id = 当前企业）+ 平台公海（org_id = 0）都能读，其他机构的私海课件一律 403。
     * 列表并不按「授权 / 校区」二次收窄，封面也不能按授权收窄，否则老师能看到的卡片会破图。
     */
    public byte[] cover(Long coursewareId) {
        Courseware courseware = coursewareId == null ? null : coursewareMapper.selectById(coursewareId);
        if (courseware == null || ("ARCHIVED".equals(courseware.getStatus()) && !canManage(courseware))) {
            throw new BizException(404, "课件不存在或已下架");
        }
        boolean platformPool = courseware.getOrgId() == null || Objects.equals(0L, courseware.getOrgId());
        boolean sameOrg = Objects.equals(courseware.getOrgId(), UserContext.orgId());
        if (!platformPool && !sameOrg) {
            throw new BizException(403, "该课件不属于当前机构，无法查看封面");
        }
        CoursewareVersion base = courseware.getLatestBaseVersionId() == null ? null
                : versionMapper.selectById(courseware.getLatestBaseVersionId());
        if (base == null) {
            throw new BizException(404, "课件还没有封面");
        }
        try {
            CoursewareScene scene = sceneForVersion(base);
            byte[] jpg = sceneRenderer.renderPageJpg(scene, base, 0, 1280);
            return CoursewareWatermark.stamp(jpg, "QIMINGAI · U" + UserContext.userId() + " · "
                    + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd")));
        } catch (Exception e) {
            Path file = storage.pageFile(base.getDirRef(), 1);
            if (!CoursewareWatermark.exists(file)) {
                throw new BizException(404, "封面不存在");
            }
            return CoursewareWatermark.stamp(file, "QIMINGAI · U" + UserContext.userId() + " · "
                    + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd")));
        }
    }

    // ---------------- 访问日志 ----------------

    /**
     * 访问日志分页：page 从 1 开始，size 默认 20、上限 100，由数据库层 LIMIT 分页，
     * total 与统计口径按同一套筛选条件全量计算，不再只统计被截断的前 300 条
     */
    public Map<String, Object> logs(Long coursewareId, Long versionId, Long userId, Integer days,
                                    long page, long size) {
        if (!canViewLogs()) {
            throw new BizException(403, "当前角色未开通课件访问日志菜单权限，请联系校长在「系统设置 · 角色与权限」中开启");
        }
        int span = days == null || days <= 0 ? 7 : Math.min(days, 90);
        long current = Math.max(1, page);
        long pageSize = Math.min(100, Math.max(1, size));
        LocalDateTime since = LocalDateTime.now().minusDays(span);
        Page<CoursewareAccessLog> result = accessLogMapper.selectPage(Page.of(current, pageSize),
                logQuery(coursewareId, versionId, userId, since).orderByDesc(CoursewareAccessLog::getId));
        List<CoursewareAccessLog> rows = result.getRecords();
        Set<Long> coursewareIds = rows.stream().map(CoursewareAccessLog::getCoursewareId)
                .filter(Objects::nonNull).collect(Collectors.toCollection(LinkedHashSet::new));
        Set<Long> versionIds = rows.stream().map(CoursewareAccessLog::getVersionId)
                .filter(Objects::nonNull).collect(Collectors.toCollection(LinkedHashSet::new));
        Map<Long, Courseware> coursewares = coursewareIds.isEmpty() ? Map.of()
                : coursewareMapper.selectBatchIds(coursewareIds).stream()
                .collect(Collectors.toMap(Courseware::getId, Function.identity()));
        Map<Long, CoursewareVersion> versions = versionIds.isEmpty() ? Map.of()
                : versionMapper.selectBatchIds(versionIds).stream()
                .collect(Collectors.toMap(CoursewareVersion::getId, Function.identity()));
        Map<Long, String> names = userNames(rows.stream().map(CoursewareAccessLog::getUserId)
                .collect(Collectors.toCollection(LinkedHashSet::new)));
        List<Map<String, Object>> items = rows.stream().map(row -> {
            Courseware courseware = coursewares.get(row.getCoursewareId());
            CoursewareVersion version = versions.get(row.getVersionId());
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", row.getId());
            item.put("coursewareId", row.getCoursewareId());
            item.put("coursewareTitle", courseware == null ? "" : courseware.getTitle());
            item.put("versionId", row.getVersionId());
            item.put("versionNo", version == null ? null : version.getVersionNo());
            item.put("teacherName", names.getOrDefault(row.getUserId(), ""));
            item.put("pageNo", row.getPageNo());
            item.put("duration", row.getDuration());
            item.put("ip", row.getIp());
            item.put("device", row.getDevice());
            item.put("createdAt", row.getCreatedAt());
            return item;
        }).toList();
        long total = result.getTotal();
        // 老师数只取 user_id 列去重，避免把整窗口中转成对象；今日播放按同一筛选条件单独计数
        long teachers = accessLogMapper.selectList(logQuery(coursewareId, versionId, userId, since)
                        .select(CoursewareAccessLog::getUserId)).stream()
                .map(CoursewareAccessLog::getUserId).filter(Objects::nonNull).distinct().count();
        long today = accessLogMapper.selectCount(logQuery(coursewareId, versionId, userId,
                LocalDate.now().atStartOfDay()));
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("total", total);
        stats.put("teachers", teachers);
        stats.put("today", today);
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("items", items);
        view.put("total", total);
        view.put("page", current);
        view.put("size", pageSize);
        view.put("stats", stats);
        return view;
    }

    /**
     * 日志筛选条件：时间窗口 + 课件 / 版本 / 人员，分页与统计共用同一套条件，保证「共 N 条」与表格、统计卡一致
     */
    private LambdaQueryWrapper<CoursewareAccessLog> logQuery(Long coursewareId, Long versionId, Long userId,
                                                             LocalDateTime since) {
        return new LambdaQueryWrapper<CoursewareAccessLog>()
                .eq(CoursewareAccessLog::getOrgId, UserContext.orgId())
                .ge(CoursewareAccessLog::getCreatedAt, since)
                .eq(coursewareId != null, CoursewareAccessLog::getCoursewareId, coursewareId)
                .eq(versionId != null, CoursewareAccessLog::getVersionId, versionId)
                .eq(userId != null, CoursewareAccessLog::getUserId, userId);
    }

    // ---------------- 在线轻编辑 / PPT 媒体 / AI 改版建议 / 批注 ----------------

    public Map<String, Object> editData(Long versionId) {
        CoursewareVersion version = requireEditableVersion(versionId);
        Courseware courseware = requireCourseware(version.getCoursewareId());
        int pageCount = version.getPageCount() == null ? 0 : version.getPageCount();
        CoursewareDocMeta meta = readMeta(version);
        normalizeMeta(meta, pageCount);
        VersionContent content = contentSafe(version);
        CoursewareScene scene = sceneService.ensureScene(content.scene, pageCount, content.overlays());
        String playToken = jwtUtil.generatePlayToken(UserContext.userId(), UserContext.orgId(),
                version.getId(), null, playTokenMinutes);
        List<Map<String, Object>> pages = new ArrayList<>();
        for (int i = 1; i <= pageCount; i++) {
            Map<String, Object> page = new LinkedHashMap<>();
            page.put("no", i);
            page.put("url", "/api/coursewares/pages/" + version.getId() + "/" + i);
            page.put("media", mediaViews(version.getId(), meta, i));
            pages.add(page);
        }
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("coursewareId", courseware.getId());
        view.put("title", courseware.getTitle());
        view.put("subject", courseware.getSubject());
        view.put("stage", courseware.getStage());
        view.put("versionId", version.getId());
        view.put("versionNo", version.getVersionNo());
        view.put("versionStatus", version.getStatus());
        view.put("pageCount", pageCount);
        view.put("playToken", playToken);
        view.put("pages", pages);
        view.put("notes", content.notes());
        view.put("summary", content.summary() == null ? "" : content.summary());
        view.put("overlays", deriveOverlays(scene));
        view.put("scene", scene);
        view.put("revision", version.getRevision() == null ? 0 : version.getRevision());
        view.put("pageTexts", meta.pageTexts);
        return view;
    }

    public record TextPageRequest(String title, List<String> bullets, Integer index) {
    }

    public record StructuredPageRequest(String title, List<String> bullets, Integer index, String layout,
                                        CoursewareScene.Page page) {
    }

    /**
     * 结构化新增页：支持前端模板 / 学科工具直接提交完整 scene 页面
     */
    public Map<String, Object> addStructuredPage(Long versionId, StructuredPageRequest request) {
        CoursewareVersion version = requireEditableVersion(versionId);
        String title = request == null ? null : trimToNull(request.title());
        if (title == null) {
            title = "新增页面";
        }
        title = truncateText(title, 40);
        List<String> bullets = cleanBullets(request.bullets());
        CoursewareScene.Page page = request != null && request.page() != null
                ? request.page()
                : sceneService.nativeTextPage(title, bullets, "classroom");
        if (request != null && request.layout() != null && !request.layout().isBlank()) {
            page.layout = truncateText(request.layout().trim(), 30);
        }
        return insertStructuredPage(versionId, request == null || request.index() == null ? null : request.index() - 1,
                title, bullets, page);
    }

    public Map<String, Object> addTextPage(Long versionId, TextPageRequest request) {
        CoursewareVersion version = requireEditableVersion(versionId);
        String title = request == null ? null : trimToNull(request.title());
        if (title == null) {
            throw new BizException("请填写新页面的标题");
        }
        title = truncateText(title, 40);
        List<String> bullets = cleanBullets(request.bullets());
        for (String bullet : bullets) {
            if (bullet.length() > 120) {
                throw new BizException("每一条要点最多 120 个字");
            }
        }
        CoursewareDocMeta meta = readMeta(version);
        VersionContent content = contentSafe(version);
        int count = version.getPageCount() == null ? 0 : version.getPageCount();
        normalizeMeta(meta, count);
        if (count >= 300) {
            throw new BizException("课件最多 300 页");
        }
        int index = request.index() == null ? count + 1 : Math.max(1, Math.min(count + 1, request.index()));
        int[] ref = referenceSize(version.getDirRef(), count);
        CoursewareScene scene = sceneService.ensureScene(content.scene, count, content.overlays());
        try {
            insertTextPageAt(version, meta, content, scene, index, title, bullets, ref, count);
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            log.warn("add text page failed: {}", e.getMessage());
            throw new BizException(500, "新增文字页失败，请稍后重试");
        }
        saveVersionEdits(version, meta, content);
        return editData(versionId);
    }

    public Map<String, Object> addImagePage(Long versionId, org.springframework.web.multipart.MultipartFile file, Integer index) {
        CoursewareVersion version = requireEditableVersion(versionId);
        if (file == null || file.isEmpty()) {
            throw new BizException("请选择要新增的页面图片");
        }
        if (file.getSize() > 20L * 1024 * 1024) {
            throw new BizException("单页图片不能超过 20MB");
        }
        CoursewareDocMeta meta = readMeta(version);
        VersionContent content = contentSafe(version);
        int count = version.getPageCount() == null ? 0 : version.getPageCount();
        normalizeMeta(meta, count);
        if (count >= 300) {
            throw new BizException("课件最多 300 页");
        }
        int insertAt = index == null ? count + 1 : Math.max(1, Math.min(count + 1, index));
        CoursewareScene scene = sceneService.ensureScene(content.scene, count, content.overlays());
        Path temp = null;
        try {
            temp = Files.createTempFile("cw-page-add-", ".jpg");
            try (InputStream in = file.getInputStream()) {
                convertService.convertImageToPage(in, temp);
            }
            shiftPagesUp(version.getDirRef(), count, insertAt);
            Files.move(temp, storage.pageFile(version.getDirRef(), insertAt), StandardCopyOption.REPLACE_EXISTING);
            meta.pageTexts.add(insertAt - 1, "");
            meta.media = shiftPageMapInsert(meta.media, insertAt);
            content.notes = shiftPageMapInsert(content.notes, insertAt);
            scene.pages.add(insertAt - 1, sceneService.imagePage());
            content.scene = scene;
            version.setPageCount(count + 1);
            saveVersionEdits(version, meta, content);
            return editData(versionId);
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            log.warn("add image page failed: {}", e.getMessage());
            throw new BizException(500, "新增页面失败，请确认上传的是 JPG / PNG / WEBP 图片");
        } finally {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (Exception ignored) {
                    // 忽略临时文件清理
                }
            }
        }
    }

    public Map<String, Object> replacePageImage(Long versionId, int pageNo, org.springframework.web.multipart.MultipartFile file) {
        CoursewareVersion version = requireEditableVersion(versionId);
        if (file == null || file.isEmpty()) {
            throw new BizException("请选择替换后的页面图片");
        }
        if (file.getSize() > 20L * 1024 * 1024) {
            throw new BizException("单页图片不能超过 20MB");
        }
        int count = version.getPageCount() == null ? 0 : version.getPageCount();
        if (pageNo < 1 || pageNo > count) {
            throw new BizException("页码超出范围");
        }
        CoursewareDocMeta meta = readMeta(version);
        normalizeMeta(meta, count);
        VersionContent content = contentSafe(version);
        CoursewareScene scene = sceneService.ensureScene(content.scene, count, content.overlays());
        Path temp = null;
        try {
            temp = Files.createTempFile("cw-page-replace-", ".jpg");
            try (InputStream in = file.getInputStream()) {
                convertService.convertImageToPage(in, temp);
            }
            Files.move(temp, storage.pageFile(version.getDirRef(), pageNo), StandardCopyOption.REPLACE_EXISTING);
            meta.pageTexts.set(pageNo - 1, "");
            meta.media.remove(String.valueOf(pageNo));
            CoursewareScene.Page page = scene.pageAt(pageNo);
            if (page != null) {
                page.background.type = "image";
                page.layout = "image";
                page.elements = new ArrayList<>();
            }
            content.scene = scene;
            saveVersionEdits(version, meta, content);
            return editData(versionId);
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            log.warn("replace page failed: {}", e.getMessage());
            throw new BizException(500, "替换页面失败，请确认上传的是 JPG / PNG / WEBP 图片");
        } finally {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (Exception ignored) {
                    // 忽略
                }
            }
        }
    }

    public Map<String, Object> deletePage(Long versionId, int pageNo) {
        CoursewareVersion version = requireEditableVersion(versionId);
        int count = version.getPageCount() == null ? 0 : version.getPageCount();
        if (count <= 1) {
            throw new BizException("课件至少保留 1 页");
        }
        if (pageNo < 1 || pageNo > count) {
            throw new BizException("页码超出范围");
        }
        CoursewareDocMeta meta = readMeta(version);
        normalizeMeta(meta, count);
        VersionContent content = contentSafe(version);
        CoursewareScene scene = sceneService.ensureScene(content.scene, count, content.overlays());
        try {
            Files.deleteIfExists(storage.pageFile(version.getDirRef(), pageNo));
            for (int n = pageNo + 1; n <= count; n++) {
                Path src = storage.pageFile(version.getDirRef(), n);
                Path dst = storage.pageFile(version.getDirRef(), n - 1);
                if (Files.exists(src)) {
                    Files.move(src, dst, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        } catch (Exception e) {
            throw new BizException(500, "删除页面失败，请稍后重试");
        }
        if (pageNo - 1 < meta.pageTexts.size()) {
            meta.pageTexts.remove(pageNo - 1);
        }
        meta.media = shiftPageMapDelete(meta.media, pageNo);
        content.notes = shiftPageMapDelete(content.notes, pageNo);
        if (pageNo - 1 < scene.pages.size()) {
            scene.pages.remove(pageNo - 1);
        }
        content.scene = scene;
        version.setPageCount(count - 1);
        saveVersionEdits(version, meta, content);
        return editData(versionId);
    }

    public Map<String, Object> movePage(Long versionId, int pageNo, String direction) {
        CoursewareVersion version = requireEditableVersion(versionId);
        int count = version.getPageCount() == null ? 0 : version.getPageCount();
        if (pageNo < 1 || pageNo > count) {
            throw new BizException("页码超出范围");
        }
        String dir = direction == null ? "" : direction.trim().toUpperCase();
        int target = "UP".equals(dir) ? pageNo - 1 : ("DOWN".equals(dir) ? pageNo + 1 : pageNo);
        if (target == pageNo) {
            throw new BizException("移动方向不正确");
        }
        if (target < 1 || target > count) {
            throw new BizException("UP".equals(dir) ? "已经是第一页" : "已经是最后一页");
        }
        CoursewareDocMeta meta = readMeta(version);
        normalizeMeta(meta, count);
        VersionContent content = contentSafe(version);
        CoursewareScene scene = sceneService.ensureScene(content.scene, count, content.overlays());
        try {
            Path a = storage.pageFile(version.getDirRef(), pageNo);
            Path b = storage.pageFile(version.getDirRef(), target);
            Path tmp = storage.versionDir(version.getDirRef()).resolve("p-swap-" + UUID.randomUUID().toString().replace("-", "") + ".jpg");
            if (Files.exists(a)) {
                Files.move(a, tmp, StandardCopyOption.REPLACE_EXISTING);
                if (Files.exists(b)) {
                    Files.move(b, a, StandardCopyOption.REPLACE_EXISTING);
                }
                Files.move(tmp, b, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception e) {
            throw new BizException(500, "调整页序失败，请稍后重试");
        }
        String textA = meta.pageTexts.get(pageNo - 1);
        meta.pageTexts.set(pageNo - 1, meta.pageTexts.get(target - 1));
        meta.pageTexts.set(target - 1, textA);
        meta.media = swapPageMap(meta.media, pageNo, target);
        content.notes = swapPageMap(content.notes, pageNo, target);
        if (pageNo - 1 < scene.pages.size() && target - 1 < scene.pages.size()) {
            CoursewareScene.Page tmpPage = scene.pages.get(pageNo - 1);
            scene.pages.set(pageNo - 1, scene.pages.get(target - 1));
            scene.pages.set(target - 1, tmpPage);
        }
        content.scene = scene;
        saveVersionEdits(version, meta, content);
        return editData(versionId);
    }

    /**
     * 页面拖拽排序：order 为新顺序对应的旧页码数组（1-based）
     */
    public Map<String, Object> reorderPages(Long versionId, List<Integer> order) {
        CoursewareVersion version = requireEditableVersion(versionId);
        int count = version.getPageCount() == null ? 0 : version.getPageCount();
        if (order == null || order.size() != count) {
            throw new BizException("页序参数不完整，请刷新后重试");
        }
        Set<Integer> seen = new LinkedHashSet<>();
        for (Integer no : order) {
            if (no == null || no < 1 || no > count || !seen.add(no)) {
                throw new BizException("页序参数不正确，请刷新后重试");
            }
        }
        boolean same = true;
        for (int i = 0; i < count; i++) {
            if (order.get(i) != i + 1) {
                same = false;
                break;
            }
        }
        if (same) {
            return editData(versionId);
        }
        CoursewareDocMeta meta = readMeta(version);
        normalizeMeta(meta, count);
        VersionContent content = contentSafe(version);
        CoursewareScene scene = sceneService.ensureScene(content.scene, count, content.overlays());
        Path dir = storage.versionDir(version.getDirRef());
        Path tmpDir = dir.resolve("p-reorder-" + UUID.randomUUID().toString().replace("-", ""));
        try {
            Files.createDirectories(tmpDir);
            for (int n = 1; n <= count; n++) {
                Path src = storage.pageFile(version.getDirRef(), n);
                if (Files.exists(src)) {
                    Files.copy(src, tmpDir.resolve("old" + n + ".jpg"), StandardCopyOption.REPLACE_EXISTING);
                }
            }
            for (int newNo = 1; newNo <= count; newNo++) {
                int oldNo = order.get(newNo - 1);
                Path from = tmpDir.resolve("old" + oldNo + ".jpg");
                if (Files.exists(from)) {
                    Files.copy(from, storage.pageFile(version.getDirRef(), newNo), StandardCopyOption.REPLACE_EXISTING);
                }
            }
            storage.deleteDir(tmpDir);
        } catch (Exception e) {
            log.warn("reorder pages failed: {}", e.getMessage());
            throw new BizException(500, "调整页序失败，请稍后重试");
        }
        meta.pageTexts = reorderList(meta.pageTexts, order);
        meta.media = reorderMap(meta.media, order);
        content.notes = reorderMap(content.notes, order);
        scene.pages = reorderList(scene.pages, order);
        content.scene = scene;
        saveVersionEdits(version, meta, content);
        return editData(versionId);
    }

    public Map<String, Object> duplicatePage(Long versionId, int pageNo) {
        CoursewareVersion version = requireEditableVersion(versionId);
        int count = version.getPageCount() == null ? 0 : version.getPageCount();
        if (pageNo < 1 || pageNo > count) {
            throw new BizException("页码超出范围");
        }
        if (count >= CoursewareScene.MAX_PAGES) {
            throw new BizException("课件最多 300 页");
        }
        CoursewareDocMeta meta = readMeta(version);
        normalizeMeta(meta, count);
        VersionContent content = contentSafe(version);
        CoursewareScene scene = sceneService.ensureScene(content.scene, count, content.overlays());
        try {
            shiftPagesUp(version.getDirRef(), count, pageNo + 1);
            Path src = storage.pageFile(version.getDirRef(), pageNo);
            if (Files.exists(src)) {
                Files.copy(src, storage.pageFile(version.getDirRef(), pageNo + 1), StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception e) {
            log.warn("duplicate page file failed: {}", e.getMessage());
            throw new BizException(500, "复制页面失败，请稍后重试");
        }
        String text = pageNo - 1 < meta.pageTexts.size() ? meta.pageTexts.get(pageNo - 1) : "";
        meta.pageTexts.add(pageNo, text);
        meta.media = shiftPageMapInsert(meta.media, pageNo + 1);
        if (meta.media.containsKey(String.valueOf(pageNo))) {
            meta.media.put(String.valueOf(pageNo + 1), meta.media.get(String.valueOf(pageNo)));
        }
        content.notes = shiftPageMapInsert(content.notes, pageNo + 1);
        if (content.notes.containsKey(String.valueOf(pageNo))) {
            content.notes.put(String.valueOf(pageNo + 1), content.notes.get(String.valueOf(pageNo)));
        }
        CoursewareScene.Page sourcePage = scene.pageAt(pageNo);
        CoursewareScene.Page copy = new CoursewareScene.Page();
        copy.id = sceneService.newId("pg");
        if (sourcePage != null) {
            copy.layout = sourcePage.layout;
            copy.background.type = sourcePage.background.type;
            copy.background.color = sourcePage.background.color;
            copy.background.color2 = sourcePage.background.color2;
            copy.background.angle = sourcePage.background.angle;
            int z = 1;
            for (CoursewareScene.Element el : sourcePage.elements) {
                CoursewareScene.Element cloned = el.copy();
                cloned.id = sceneService.newId("el");
                cloned.z = z++;
                copy.elements.add(cloned);
            }
        }
        scene.pages.add(pageNo, copy);
        content.scene = scene;
        version.setPageCount(count + 1);
        saveVersionEdits(version, meta, content);
        return editData(versionId);
    }

    /**
     * 插入一页结构化页面（AI 生成页 / 练习页等）：仍生成一张占位页图用于封面兜底，
     * 实际编辑与播放使用传入的 scene 页面。
     */
    public Map<String, Object> insertStructuredPage(Long versionId, Integer afterPage, String title,
                                                    List<String> bullets, CoursewareScene.Page customPage) {
        CoursewareVersion version = requireEditableVersion(versionId);
        CoursewareDocMeta meta = readMeta(version);
        VersionContent content = contentSafe(version);
        int count = version.getPageCount() == null ? 0 : version.getPageCount();
        normalizeMeta(meta, count);
        if (count >= CoursewareScene.MAX_PAGES) {
            throw new BizException("课件最多 300 页");
        }
        int index = afterPage == null ? count + 1 : Math.max(1, Math.min(count + 1, afterPage + 1));
        int[] ref = referenceSize(version.getDirRef(), count);
        CoursewareScene scene = sceneService.ensureScene(content.scene, count, content.overlays());
        try {
            insertTextPageAt(version, meta, content, scene, index, title, bullets, ref, count);
            if (customPage != null) {
                customPage.id = sceneService.newId("pg");
                scene.pages.set(index - 1, customPage);
                content.scene = scene;
            }
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            log.warn("insert structured page failed: {}", e.getMessage());
            throw new BizException(500, "新增页面失败，请稍后重试");
        }
        saveVersionEdits(version, meta, content);
        return editData(versionId);
    }

    private <T> List<T> reorderList(List<T> source, List<Integer> order) {
        List<T> out = new ArrayList<>();
        if (source == null) {
            return out;
        }
        for (Integer oldNo : order) {
            int idx = oldNo - 1;
            if (idx >= 0 && idx < source.size()) {
                out.add(source.get(idx));
            }
        }
        return out;
    }

    private <T> Map<String, T> reorderMap(Map<String, T> source, List<Integer> order) {
        Map<String, T> out = new LinkedHashMap<>();
        if (source == null) {
            return out;
        }
        for (int newIdx = 0; newIdx < order.size(); newIdx++) {
            int oldNo = order.get(newIdx);
            T value = source.get(String.valueOf(oldNo));
            if (value != null) {
                out.put(String.valueOf(newIdx + 1), value);
            }
        }
        return out;
    }

    public record MediaFile(Path path, String contentType) {
    }

    public MediaFile media(String playToken, Long versionId, String name) {
        JwtUtil.PlayClaim claim = jwtUtil.parsePlayToken(playToken);
        if (!Objects.equals(claim.userId(), UserContext.userId())) {
            throw new BizException(403, "播放凭证与当前账号不匹配");
        }
        if (!Objects.equals(claim.versionId(), versionId)) {
            throw new BizException(403, "播放凭证与课件版本不匹配");
        }
        CoursewareVersion version = requireVersion(versionId);
        requireCourseware(version.getCoursewareId());
        if (name == null || !name.matches("[A-Za-z0-9._-]{1,160}") || name.contains("..")) {
            throw new BizException(400, "媒体参数不正确");
        }
        Path mediaDir = storage.versionDir(version.getDirRef()).resolve("media").normalize();
        Path file = mediaDir.resolve(name).normalize();
        if (!file.startsWith(mediaDir) || !Files.isRegularFile(file)) {
            throw new BizException(404, "课件音视频不存在");
        }
        String lower = name.toLowerCase();
        String type = lower.endsWith(".mp4") ? "video/mp4"
                : lower.endsWith(".m4v") ? "video/x-m4v"
                : lower.endsWith(".webm") ? "video/webm"
                : lower.endsWith(".mov") ? "video/quicktime"
                : lower.endsWith(".mp3") ? "audio/mpeg"
                : lower.endsWith(".m4a") ? "audio/mp4"
                : lower.endsWith(".wav") ? "audio/wav"
                : lower.endsWith(".ogg") ? "audio/ogg"
                : lower.endsWith(".aac") ? "audio/aac"
                : "application/octet-stream";
        return new MediaFile(file, type);
    }

    // ---------------- AI 课件改版建议 ----------------

    public record AiChange(String type, Integer pageNo, Integer afterPage, String content,
                           String style, String title, List<String> bullets) {
    }

    public record AiApplyRequest(String title, List<AiChange> changes) {
    }

    public Map<String, Object> aiSuggest(Long versionId) {
        CoursewareVersion version = requireEditableVersion(versionId);
        Courseware courseware = requireCourseware(version.getCoursewareId());
        int pageCount = version.getPageCount() == null ? 0 : version.getPageCount();
        CoursewareDocMeta meta = readMeta(version);
        normalizeMeta(meta, pageCount);
        VersionContent content = contentSafe(version);

        Map<String, Object> fallback = fallbackAiResult(courseware, pageCount);
        String fallbackJson;
        try {
            fallbackJson = objectMapper.writeValueAsString(fallback);
        } catch (Exception e) {
            throw new BizException(500, "AI 改版建议生成失败");
        }

        StringBuilder facts = new StringBuilder();
        facts.append("课件名称：").append(courseware.getTitle()).append("\n");
        if (courseware.getSubject() != null && !courseware.getSubject().isBlank()) {
            facts.append("学科：").append(courseware.getSubject()).append("\n");
        }
        if (courseware.getStage() != null && !courseware.getStage().isBlank()) {
            facts.append("阶段：").append(courseware.getStage()).append("\n");
        }
        if (courseware.getDescription() != null && !courseware.getDescription().isBlank()) {
            facts.append("课件说明：").append(truncateText(courseware.getDescription(), 300)).append("\n");
        }
        facts.append("总页数：").append(pageCount).append("\n");
        if (content.summary() != null && !content.summary().isBlank()) {
            facts.append("当前改版说明：").append(truncateText(content.summary(), 400)).append("\n");
        }
        int limitPages = Math.min(pageCount, 30);
        for (int i = 1; i <= limitPages; i++) {
            String text = i - 1 < meta.pageTexts.size() ? meta.pageTexts.get(i - 1) : "";
            String note = content.notes().getOrDefault(String.valueOf(i), "");
            List<PageOverlay> ovs = content.overlays().getOrDefault(String.valueOf(i), List.of());
            String overlayText = ovs.stream().map(PageOverlay::text).filter(Objects::nonNull)
                    .collect(Collectors.joining("；"));
            if (text.isBlank() && note.isBlank() && overlayText.isBlank()) {
                continue;
            }
            facts.append("第").append(i).append("页：");
            if (!text.isBlank()) {
                facts.append("页面内容=").append(truncateText(text, 260)).append(" ");
            }
            if (!note.isBlank()) {
                facts.append("讲授备注=").append(truncateText(note, 140)).append(" ");
            }
            if (!overlayText.isBlank()) {
                facts.append("页面贴片=").append(truncateText(overlayText, 120));
            }
            facts.append("\n");
        }
        String factsText = facts.length() > 6500 ? facts.substring(0, 6500) : facts.toString();
        String system = "你是教培机构教研员，负责帮助老师优化课件改版。只输出一个 JSON 对象，不要 markdown 代码块、不要解释文字。"
                + "JSON 结构：{\"summary\":\"总体诊断，80字内\",\"suggestions\":["
                + "{\"id\":\"s1\",\"title\":\"方案名（12字内）\",\"focus\":\"教学节奏/课堂互动/分层练习/表达优化 之一\","
                + "\"reason\":\"针对哪些页、解决什么问题（80字内）\",\"items\":[\"要点1\",\"要点2\",\"要点3\"],"
                + "\"basis\":[\"依据1：第X页页面内容\",\"依据2：教材常规教学法或课程标准\"],"
                + "\"changes\":["
                + "{\"type\":\"NOTE\",\"pageNo\":1,\"content\":\"补充的讲授备注\"},"
                + "{\"type\":\"OVERLAY\",\"pageNo\":1,\"content\":\"可贴在页面上的简洁提示（40字内）\",\"style\":\"TOP/BOTTOM/CENTER\"},"
                + "{\"type\":\"NEW_PAGE\",\"afterPage\":1,\"title\":\"补充页标题\",\"bullets\":[\"要点1\",\"要点2\"]}"
                + "]}]}。"
                + "固定输出 3 个方案，分别侧重教学节奏、课堂互动、分层练习；pageNo/afterPage 必须在 1 到总页数之间；"
                + "每个方案 changes 1~4 条；basis 写清实际参考的页码内容或教学法依据；所有内容必须基于【课件依据】与公开教材通用教学法"
                + "（导入—呈现—操练—输出—总结、互动反馈、分层练习），不得编造未出现的教材知识点；"
                + "不得评价学生；不得承诺提分；如依据不足用通用教学改进表述。";
        AiGateway.AiText text = aiGateway.chat("courseware_revision", system,
                "【课件依据】\n" + factsText + "\n请输出 3 个改版方案 JSON。", fallbackJson, 3000);
        Map<String, Object> result = normalizeAiResult(text.content(), fallback, pageCount);
        result.put("source", text.source());
        return result;
    }

    public Map<String, Object> aiApply(Long versionId, AiApplyRequest request) {
        CoursewareVersion version = requireEditableVersion(versionId);
        if (request == null || request.changes() == null || request.changes().isEmpty()) {
            throw new BizException("请选择要采纳的改版建议");
        }
        int originalCount = version.getPageCount() == null ? 0 : version.getPageCount();
        if (originalCount <= 0) {
            throw new BizException("课件还没有页面");
        }
        CoursewareDocMeta meta = readMeta(version);
        normalizeMeta(meta, originalCount);
        VersionContent content = contentSafe(version);
        CoursewareScene scene = sceneService.ensureScene(content.scene, originalCount, content.overlays());
        int[] ref = referenceSize(version.getDirRef(), originalCount);
        int applied = 0;
        List<AiChange> newPages = new ArrayList<>();
        for (AiChange ch : request.changes()) {
            if (ch == null || ch.type() == null) {
                continue;
            }
            String type = ch.type().trim().toUpperCase();
            if ("NOTE".equals(type)) {
                Integer page = clampPage(ch.pageNo(), originalCount);
                String text = truncateText(ch.content() == null ? "" : ch.content().trim(), 300);
                if (page == null || text.isEmpty()) {
                    continue;
                }
                String key = String.valueOf(page);
                String old = content.notes().getOrDefault(key, "");
                if (!old.contains(text)) {
                    content.notes().put(key, old.isBlank() ? text : old + "\n" + text);
                }
                applied++;
            } else if ("OVERLAY".equals(type)) {
                Integer page = clampPage(ch.pageNo(), originalCount);
                String text = truncateText(ch.content() == null ? "" : ch.content().trim(), 80);
                if (page == null || text.isEmpty()) {
                    continue;
                }
                String style = ch.style() == null ? "BOTTOM" : ch.style().trim().toUpperCase();
                if (!List.of("TOP", "BOTTOM", "CENTER").contains(style)) {
                    style = "BOTTOM";
                }
                CoursewareScene.Page target = scene.pageAt(page);
                if (target == null) {
                    continue;
                }
                if (target.elements.size() >= CoursewareScene.MAX_ELEMENTS_PER_PAGE) {
                    target.elements.remove(0);
                }
                target.elements.add(overlayElementForStyle(text, style, target));
                applied++;
            } else if ("NEW_PAGE".equals(type)) {
                newPages.add(ch);
            }
        }
        // 新增页按插入位置从后往前处理，避免前面的插入影响后面的页号
        newPages.sort(Comparator.comparingInt((AiChange ch) ->
                ch.afterPage() == null ? originalCount : ch.afterPage()).reversed());
        int currentCount = originalCount;
        for (AiChange ch : newPages) {
            if (currentCount >= 300) {
                break;
            }
            String title = trimToNull(ch.title());
            if (title == null) {
                title = "课堂补充";
            }
            title = truncateText(title, 30);
            List<String> bullets = cleanBullets(ch.bullets()).stream().map(b -> truncateText(b, 120)).toList();
            if (bullets.isEmpty() && ch.content() != null && !ch.content().isBlank()) {
                bullets = List.of(truncateText(ch.content().trim(), 120));
            }
            int after = ch.afterPage() == null ? originalCount : Math.max(1, Math.min(originalCount, ch.afterPage()));
            int index = Math.min(currentCount + 1, after + 1);
            try {
                insertTextPageAt(version, meta, content, scene, index, title, bullets, ref, currentCount);
                currentCount++;
                applied++;
            } catch (Exception e) {
                log.warn("ai apply new page failed: {}", e.getMessage());
                throw new BizException(500, "AI 补充页生成失败，请稍后重试");
            }
        }
        content.scene = scene;
        saveVersionEdits(version, meta, content);
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("versionId", version.getId());
        view.put("applied", applied);
        view.put("pageCount", version.getPageCount());
        return view;
    }

    // ---------------- 授课批注层 ----------------

    public Map<String, Object> annotations(Long versionId) {
        CoursewareVersion version = requireVersion(versionId);
        Courseware courseware = requireCourseware(version.getCoursewareId());
        requirePlayerAccess(version, courseware);
        CoursewareAnnotation row = annotationMapper.selectOne(new LambdaQueryWrapper<CoursewareAnnotation>()
                .eq(CoursewareAnnotation::getVersionId, versionId)
                .eq(CoursewareAnnotation::getUserId, UserContext.userId())
                .last("limit 1"));
        Object pages = Map.of();
        if (row != null && row.getPagesJson() != null && !row.getPagesJson().isBlank()) {
            try {
                pages = objectMapper.readValue(row.getPagesJson(), Map.class);
            } catch (Exception ignored) {
                pages = Map.of();
            }
        }
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("enabled", annotationSaveEnabled);
        view.put("pages", pages);
        return view;
    }

    public Map<String, Object> saveAnnotations(Long versionId, Map<String, Object> body) {
        if (!annotationSaveEnabled) {
            throw new BizException(403, "批注保存功能未开启");
        }
        CoursewareVersion version = requireVersion(versionId);
        Courseware courseware = requireCourseware(version.getCoursewareId());
        requirePlayerAccess(version, courseware);
        Object pages = body == null ? null : body.get("pages");
        if (!(pages instanceof Map<?, ?> map)) {
            throw new BizException("批注数据格式不正确");
        }
        String json;
        try {
            json = objectMapper.writeValueAsString(map);
        } catch (Exception e) {
            throw new BizException("批注保存失败");
        }
        if (json.length() > 1_500_000) {
            throw new BizException("批注内容过大，请清理部分页面批注后再保存");
        }
        CoursewareAnnotation row = annotationMapper.selectOne(new LambdaQueryWrapper<CoursewareAnnotation>()
                .eq(CoursewareAnnotation::getVersionId, versionId)
                .eq(CoursewareAnnotation::getUserId, UserContext.userId())
                .last("limit 1"));
        LocalDateTime now = LocalDateTime.now();
        if (row == null) {
            row = new CoursewareAnnotation();
            row.setOrgId(UserContext.orgId());
            row.setCoursewareId(courseware.getId());
            row.setVersionId(versionId);
            row.setUserId(UserContext.userId());
            row.setPagesJson(json);
            row.setUpdatedAt(now);
            annotationMapper.insert(row);
        } else {
            row.setPagesJson(json);
            row.setUpdatedAt(now);
            annotationMapper.updateById(row);
        }
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("ok", true);
        view.put("updatedAt", now);
        return view;
    }

    // ---------------- 内部工具 ----------------

    private CoursewareDocMeta readMeta(CoursewareVersion version) {
        if (version == null || version.getMetaJson() == null || version.getMetaJson().isBlank()) {
            return new CoursewareDocMeta();
        }
        try {
            CoursewareDocMeta meta = objectMapper.readValue(version.getMetaJson(), CoursewareDocMeta.class);
            if (meta.pageTexts == null) {
                meta.pageTexts = new ArrayList<>();
            }
            if (meta.media == null) {
                meta.media = new LinkedHashMap<>();
            }
            return meta;
        } catch (Exception e) {
            return new CoursewareDocMeta();
        }
    }

    private void normalizeMeta(CoursewareDocMeta meta, int pageCount) {
        if (meta.pageTexts == null) {
            meta.pageTexts = new ArrayList<>();
        }
        while (meta.pageTexts.size() < pageCount) {
            meta.pageTexts.add("");
        }
        if (meta.pageTexts.size() > pageCount) {
            meta.pageTexts = new ArrayList<>(meta.pageTexts.subList(0, pageCount));
        }
        Map<String, List<CoursewareDocMeta.Media>> fixed = new LinkedHashMap<>();
        if (meta.media != null) {
            for (Map.Entry<String, List<CoursewareDocMeta.Media>> entry : meta.media.entrySet()) {
                try {
                    int pageNo = Integer.parseInt(entry.getKey());
                    if (pageNo >= 1 && pageNo <= pageCount && entry.getValue() != null && !entry.getValue().isEmpty()) {
                        fixed.put(String.valueOf(pageNo), entry.getValue());
                    }
                } catch (Exception ignored) {
                    // 忽略非法页码
                }
            }
        }
        meta.media = fixed;
    }

    private String readTempMetaJson(String token, int pages) {
        if (token == null || !token.matches("[a-zA-Z0-9]{8,64}")) {
            return null;
        }
        Path file = storage.tempPages(token).resolve("meta.json");
        if (!Files.isRegularFile(file)) {
            return null;
        }
        try {
            CoursewareDocMeta meta = objectMapper.readValue(Files.readString(file), CoursewareDocMeta.class);
            normalizeMeta(meta, pages);
            return objectMapper.writeValueAsString(meta);
        } catch (Exception e) {
            return null;
        }
    }

    private List<Map<String, Object>> mediaViews(Long versionId, CoursewareDocMeta meta, int pageNo) {
        List<CoursewareDocMeta.Media> list = meta.media.get(String.valueOf(pageNo));
        if (list == null || list.isEmpty()) {
            return List.of();
        }
        List<Map<String, Object>> views = new ArrayList<>();
        for (CoursewareDocMeta.Media media : list) {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("name", media.name);
            view.put("type", media.type);
            view.put("mime", media.mime);
            view.put("label", media.label);
            view.put("url", "/api/coursewares/pages/" + versionId + "/media/" + media.name);
            views.add(view);
        }
        return views;
    }

    public CoursewareVersion requireEditableVersion(Long versionId) {
        CoursewareVersion version = requireVersion(versionId);
        Courseware courseware = requireCourseware(version.getCoursewareId());
        boolean owner = Objects.equals(version.getCreatedBy(), UserContext.userId())
                || Objects.equals(version.getOwnerId(), UserContext.userId());
        if (!owner && !canManage(courseware)) {
            throw new BizException(403, "只能修改自己创建的版本");
        }
        if (!List.of("DRAFT", "REJECTED").contains(version.getStatus())) {
            throw new BizException("已提交审核或已生效的版本不能在线修改，请重新派生一版");
        }
        return version;
    }

    public void requirePlayerAccess(CoursewareVersion version, Courseware courseware) {
        String role = UserContext.get().role();
        if ("PARENT".equals(role) || !hasCoursewareAccess()) {
            throw new BizException(403, "当前角色未开通课件库菜单权限，请联系校长在「系统设置 · 角色与权限」中开启");
        }
        boolean mine = "PERSONAL".equals(version.getOwnerType())
                && Objects.equals(version.getOwnerId(), UserContext.userId());
        if (mine || canManage(courseware)) {
            return;
        }
        if (!"APPROVED".equals(version.getStatus())) {
            throw new BizException(403, "该版本尚未通过审核");
        }
        if (!canTeach(courseware)) {
            throw new BizException(403, "该课件未授权给你使用");
        }
    }

    private VersionContent contentSafe(CoursewareVersion version) {
        VersionContent raw = readContent(version.getContentJson());
        Map<String, String> notes = raw == null || raw.notes() == null
                ? new LinkedHashMap<>() : new LinkedHashMap<>(raw.notes());
        Map<String, List<PageOverlay>> overlays = new LinkedHashMap<>();
        if (raw != null && raw.overlays() != null) {
            for (Map.Entry<String, List<PageOverlay>> entry : raw.overlays().entrySet()) {
                overlays.put(entry.getKey(), new ArrayList<>(entry.getValue() == null ? List.of() : entry.getValue()));
            }
        }
        VersionContent out = new VersionContent(raw == null || raw.summary() == null ? "" : raw.summary(), notes, overlays);
        out.scene = raw == null ? null : raw.scene;
        return out;
    }

    /**
     * 从 scene 派生旧的 overlays 结构，保证 AI 建议、旧审核页等读取方兼容
     */
    private Map<String, List<PageOverlay>> deriveOverlays(CoursewareScene scene) {
        Map<String, List<PageOverlay>> out = new LinkedHashMap<>();
        if (scene == null || scene.pages == null) {
            return out;
        }
        for (int i = 0; i < scene.pages.size(); i++) {
            CoursewareScene.Page page = scene.pages.get(i);
            if (page == null || page.elements == null) {
                continue;
            }
            List<PageOverlay> list = new ArrayList<>();
            for (CoursewareScene.Element el : page.elements) {
                if (el == null || !"text".equals(el.type) || !el.visible
                        || el.text == null || el.text.isBlank()) {
                    continue;
                }
                list.add(new PageOverlay(el.id, el.text, el.x, el.y, el.w, el.fontSize,
                        stripHash(el.color), stripHash(el.bg), el.bold));
                if (list.size() >= 40) {
                    break;
                }
            }
            if (!list.isEmpty()) {
                out.put(String.valueOf(i + 1), list);
            }
        }
        return out;
    }

    private String stripHash(String hex) {
        if (hex == null) {
            return "";
        }
        String v = hex.trim();
        return v.startsWith("#") ? v.substring(1) : v;
    }

    private void syncMetaTextsFromScene(CoursewareDocMeta meta, CoursewareScene scene) {
        if (meta == null || scene == null || scene.pages == null) {
            return;
        }
        for (int i = 0; i < scene.pages.size() && i < meta.pageTexts.size(); i++) {
            CoursewareScene.Page page = scene.pages.get(i);
            if (page == null || (page.background != null && "image".equals(page.background.type))) {
                continue;
            }
            String text = sceneService.pageText(page);
            if (text != null && !text.isBlank()) {
                meta.pageTexts.set(i, truncateText(text, 2000));
            }
        }
    }

    private CoursewareScene readTempScene(String token, int pages) {
        if (token == null || !token.matches("[a-zA-Z0-9]{8,64}")) {
            return null;
        }
        Path file = storage.tempPages(token).resolve("scene.json");
        if (!Files.isRegularFile(file)) {
            return null;
        }
        try {
            CoursewareScene scene = objectMapper.readValue(Files.readString(file), CoursewareScene.class);
            return sceneService.ensureScene(scene, pages, null);
        } catch (Exception e) {
            log.warn("read temp scene failed: {}", e.getMessage());
            return null;
        }
    }

    private CoursewareScene.Element overlayElementForStyle(String text, String style, CoursewareScene.Page target) {
        int z = 1;
        for (CoursewareScene.Element el : target.elements) {
            z = Math.max(z, el.z + 1);
        }
        CoursewareScene.Element el = new CoursewareScene.Element();
        el.id = sceneService.newId("el");
        el.type = "text";
        el.name = "AI 文字贴片";
        el.text = text;
        el.color = "#FFFFFF";
        el.bg = "#0F172A";
        el.fontSize = 2.6;
        el.align = "center";
        el.valign = "middle";
        el.z = z;
        switch (style == null ? "BOTTOM" : style) {
            case "TOP" -> {
                el.x = 8;
                el.y = 6;
                el.w = 84;
                el.h = 9;
            }
            case "CENTER" -> {
                el.x = 14;
                el.y = 40;
                el.w = 72;
                el.h = 12;
                el.fontSize = 3.0;
            }
            default -> {
                el.x = 8;
                el.y = 80;
                el.w = 84;
                el.h = 9;
            }
        }
        return el;
    }

    private Map<String, String> sanitizeNotes(Map<String, String> notes, int pageCount) {
        Map<String, String> out = new LinkedHashMap<>();
        if (notes == null) {
            return out;
        }
        for (Map.Entry<String, String> entry : notes.entrySet()) {
            try {
                int pageNo = Integer.parseInt(entry.getKey());
                if (pageNo < 1 || pageNo > Math.max(1, pageCount)) {
                    continue;
                }
                String value = entry.getValue() == null ? "" : truncateText(entry.getValue().trim(), 2000);
                if (!value.isEmpty()) {
                    out.put(String.valueOf(pageNo), value);
                }
            } catch (Exception ignored) {
                // 忽略非法页码
            }
        }
        return out;
    }

    private Map<String, List<PageOverlay>> sanitizeOverlays(Map<String, List<PageOverlay>> overlays, int pageCount) {
        Map<String, List<PageOverlay>> out = new LinkedHashMap<>();
        if (overlays == null) {
            return out;
        }
        for (Map.Entry<String, List<PageOverlay>> entry : overlays.entrySet()) {
            try {
                int pageNo = Integer.parseInt(entry.getKey());
                if (pageNo < 1 || pageNo > Math.max(1, pageCount)) {
                    continue;
                }
                List<PageOverlay> list = new ArrayList<>();
                List<PageOverlay> source = entry.getValue();
                if (source != null) {
                    for (PageOverlay ov : source) {
                        if (ov == null) {
                            continue;
                        }
                        String text = truncateText(ov.text() == null ? "" : ov.text().trim(), 500);
                        if (text.isEmpty()) {
                            continue;
                        }
                        String id = ov.id() == null || ov.id().isBlank()
                                ? "ov-" + UUID.randomUUID().toString().replace("-", "").substring(0, 8)
                                : truncateText(ov.id().trim(), 40);
                        list.add(new PageOverlay(id, text,
                                clampNum(ov.x(), 0, 98, 10),
                                clampNum(ov.y(), 0, 98, 50),
                                clampNum(ov.w(), 4, 100, 40),
                                clampNum(ov.fontSize(), 1.0, 12.0, 2.8),
                                validHex(ov.color(), "FFFFFF"),
                                validHex(ov.bg(), ""),
                                ov.bold() != null && ov.bold()));
                        if (list.size() >= 20) {
                            break;
                        }
                    }
                }
                if (!list.isEmpty()) {
                    out.put(String.valueOf(pageNo), list);
                }
            } catch (Exception ignored) {
                // 忽略非法页码
            }
        }
        return out;
    }

    private void saveVersionEdits(CoursewareVersion version, CoursewareDocMeta meta, VersionContent content) {
        try {
            if (content.scene != null) {
                content.scene = sceneService.sanitize(content.scene, version.getPageCount() == null ? 0 : version.getPageCount());
                content.overlays = deriveOverlays(content.scene);
            }
            content.revision = null;
            version.setMetaJson(objectMapper.writeValueAsString(meta));
            version.setContentJson(objectMapper.writeValueAsString(content));
        } catch (Exception e) {
            throw new BizException(500, "课件内容保存失败");
        }
        version.setRevision((version.getRevision() == null ? 0 : version.getRevision()) + 1);
        version.setUpdatedAt(LocalDateTime.now());
        versionMapper.updateById(version);
    }

    private int[] referenceSize(String dirRef, int count) {
        int width = 1280;
        int height = 720;
        try {
            if (count > 0) {
                Path first = storage.pageFile(dirRef, 1);
                if (Files.isRegularFile(first)) {
                    BufferedImage image = ImageIO.read(first.toFile());
                    if (image != null) {
                        width = image.getWidth();
                        height = image.getHeight();
                        image.flush();
                    }
                }
            }
        } catch (Exception ignored) {
            // 读取参考尺寸失败时使用默认 16:9
        }
        return new int[]{width, height};
    }

    private void shiftPagesUp(String dirRef, int count, int index) throws Exception {
        for (int n = count; n >= index; n--) {
            Path src = storage.pageFile(dirRef, n);
            Path dst = storage.pageFile(dirRef, n + 1);
            if (Files.exists(src)) {
                Files.move(src, dst, StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    private void insertTextPageAt(CoursewareVersion version, CoursewareDocMeta meta, VersionContent content,
                                  CoursewareScene scene, int index, String title, List<String> bullets,
                                  int[] ref, int count) throws Exception {
        Path dir = storage.versionDir(version.getDirRef());
        Path temp = dir.resolve("p-new-" + UUID.randomUUID().toString().replace("-", "") + ".jpg");
        try {
            // 兼容旧封面 / 兜底页图：仍生成一张占位图；新编辑器与授课器按 scene 的结构化页面渲染
            CoursewarePageRenderer.render(temp, title, bullets, ref[0], ref[1], pageFontPath);
            shiftPagesUp(version.getDirRef(), count, index);
            Files.move(temp, storage.pageFile(version.getDirRef(), index), StandardCopyOption.REPLACE_EXISTING);
        } finally {
            try {
                Files.deleteIfExists(temp);
            } catch (Exception ignored) {
                // 忽略临时文件
            }
        }
        meta.pageTexts.add(index - 1, buildPageText(title, bullets));
        meta.media = shiftPageMapInsert(meta.media, index);
        content.notes = shiftPageMapInsert(content.notes, index);
        scene.pages.add(index - 1, sceneService.nativeTextPage(title, bullets, scene.theme));
        content.scene = scene;
        version.setPageCount(count + 1);
    }

    private String buildPageText(String title, List<String> bullets) {
        String text = title + (bullets == null || bullets.isEmpty() ? "" : " " + String.join(" ", bullets));
        return truncateText(text, 2000);
    }

    private <T> Map<String, T> shiftPageMapInsert(Map<String, T> source, int index) {
        Map<String, T> out = new LinkedHashMap<>();
        if (source != null) {
            for (Map.Entry<String, T> entry : source.entrySet()) {
                try {
                    int pageNo = Integer.parseInt(entry.getKey());
                    if (pageNo < 1) {
                        continue;
                    }
                    out.put(String.valueOf(pageNo >= index ? pageNo + 1 : pageNo), entry.getValue());
                } catch (Exception ignored) {
                    // 忽略非法页码
                }
            }
        }
        return out;
    }

    private <T> Map<String, T> shiftPageMapDelete(Map<String, T> source, int deletedPage) {
        Map<String, T> out = new LinkedHashMap<>();
        if (source != null) {
            for (Map.Entry<String, T> entry : source.entrySet()) {
                try {
                    int pageNo = Integer.parseInt(entry.getKey());
                    if (pageNo < 1 || pageNo == deletedPage) {
                        continue;
                    }
                    out.put(String.valueOf(pageNo > deletedPage ? pageNo - 1 : pageNo), entry.getValue());
                } catch (Exception ignored) {
                    // 忽略非法页码
                }
            }
        }
        return out;
    }

    private <T> Map<String, T> swapPageMap(Map<String, T> source, int pageA, int pageB) {
        Map<String, T> out = new LinkedHashMap<>();
        if (source != null) {
            for (Map.Entry<String, T> entry : source.entrySet()) {
                try {
                    int pageNo = Integer.parseInt(entry.getKey());
                    int next = pageNo == pageA ? pageB : (pageNo == pageB ? pageA : pageNo);
                    out.put(String.valueOf(next), entry.getValue());
                } catch (Exception ignored) {
                    // 忽略非法页码
                }
            }
        }
        return out;
    }

    private List<String> cleanBullets(List<String> source) {
        List<String> out = new ArrayList<>();
        if (source != null) {
            for (String value : source) {
                if (value == null) {
                    continue;
                }
                String text = value.trim();
                if (!text.isEmpty()) {
                    out.add(text);
                }
                if (out.size() >= 8) {
                    break;
                }
            }
        }
        return out;
    }

    private Integer clampPage(Integer pageNo, int pageCount) {
        if (pageCount <= 0) {
            return null;
        }
        int value = pageNo == null ? 1 : pageNo;
        return Math.max(1, Math.min(pageCount, value));
    }

    private PageOverlay overlayForStyle(String text, String style) {
        String id = "ov-" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        return switch (style) {
            case "TOP" -> new PageOverlay(id, text, 8.0, 6.0, 84.0, 2.6, "FFFFFF", "0F172A", false);
            case "CENTER" -> new PageOverlay(id, text, 14.0, 38.0, 72.0, 3.0, "FFFFFF", "0F172A", false);
            default -> new PageOverlay(id, text, 8.0, 78.0, 84.0, 2.6, "FFFFFF", "0F172A", false);
        };
    }

    private Map<String, Object> fallbackAiResult(Courseware courseware, int pageCount) {
        int total = Math.max(1, pageCount);
        int first = 1;
        int mid = Math.max(1, Math.min(total, (total + 1) / 2));
        int last = total;
        String subject = courseware.getSubject() == null || courseware.getSubject().isBlank()
                ? "本课" : courseware.getSubject();

        List<Map<String, Object>> suggestions = new ArrayList<>();
        suggestions.add(suggestion("教学节奏优化", "教学节奏",
                "围绕开场复习、重点讲解与收尾回顾，给当前课件补上可执行的节奏提示",
                List.of("开场 2 分钟回顾旧知", "重点页放慢节奏并增加提问", "结尾留 2 分钟复述与作业说明"),
                List.of(noteChange(first, "开场先用 1-2 分钟回顾上节内容，再自然过渡到本页主题。"),
                        noteChange(mid, "讲解到本页重点时放慢节奏，先提问再总结，确认学生理解后再翻页。")),
                List.of("第 " + first + " / " + mid + " 页页面内容与讲授备注", "公开教材通用教学法：导入—呈现—操练—输出—总结")));
        suggestions.add(suggestion("课堂互动设计", "课堂互动",
                "在关键页增加可操作的互动提问与即时反馈，提升学生开口与参与度",
                List.of("重点页加入一问一答", "两人一组练习", "随机抽查并给出具体表扬"),
                List.of(overlayChange(mid, "互动提问：请用" + subject + "本课重点说一句完整的话", "BOTTOM"),
                        noteChange(mid, "本页安排 2 分钟同伴互问互答，老师巡场纠正发音与表达。")),
                List.of("第 " + mid + " 页页面内容", "公开教材通用教学法：同伴互动与即时反馈")));
        Map<String, Object> newPage = new LinkedHashMap<>();
        newPage.put("type", "NEW_PAGE");
        newPage.put("afterPage", last);
        newPage.put("title", "课堂巩固与分层练习");
        newPage.put("bullets", List.of("回顾本课核心词汇与句型", "完成 3 道基础巩固题", "分层挑战：用本课重点说 2-3 句话"));
        suggestions.add(suggestion("补充分层练习页", "分层练习",
                "在课件结尾补充一页课堂巩固与分层练习，方便当堂检测与课后布置",
                List.of("基础题覆盖核心句型", "挑战题鼓励完整表达", "页面可直接投屏或圈画讲解"),
                List.of(newPage),
                List.of("当前课件共 " + total + " 页的页面文本", "公开教材通用教学法：课堂巩固与分层练习")));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("summary", "当前课件共 " + total + " 页，可从教学节奏、课堂互动、分层练习三个方向优化。");
        result.put("suggestions", suggestions);
        return result;
    }

    private Map<String, Object> suggestion(String title, String focus, String reason,
                                           List<String> items, List<Map<String, Object>> changes,
                                           List<String> basis) {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("title", title);
        s.put("focus", focus);
        s.put("reason", reason);
        s.put("items", items);
        s.put("basis", basis);
        s.put("changes", changes);
        return s;
    }

    private Map<String, Object> noteChange(int pageNo, String content) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", "NOTE");
        m.put("pageNo", pageNo);
        m.put("content", content);
        return m;
    }

    private Map<String, Object> overlayChange(int pageNo, String content, String style) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", "OVERLAY");
        m.put("pageNo", pageNo);
        m.put("content", content);
        m.put("style", style);
        return m;
    }

    private Map<String, Object> normalizeAiResult(String content, Map<String, Object> fallback, int pageCount) {
        JsonNode root = parseJsonNode(content);
        List<Map<String, Object>> modelSuggestions = new ArrayList<>();
        String summary = "";
        if (root != null) {
            summary = root.path("summary").asText("").trim();
            JsonNode arr = root.path("suggestions");
            if (arr.isArray()) {
                for (JsonNode node : arr) {
                    Map<String, Object> s = normalizeSuggestion(node, modelSuggestions.size() + 1, pageCount);
                    if (s != null) {
                        modelSuggestions.add(s);
                    }
                    if (modelSuggestions.size() >= 3) {
                        break;
                    }
                }
            }
        }
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> fb = (List<Map<String, Object>>) fallback.getOrDefault("suggestions", List.of());
        for (Map<String, Object> item : fb) {
            if (modelSuggestions.size() >= 3) {
                break;
            }
            modelSuggestions.add(item);
        }
        for (int i = 0; i < modelSuggestions.size(); i++) {
            modelSuggestions.get(i).putIfAbsent("id", "s" + (i + 1));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("summary", summary.isBlank() ? String.valueOf(fallback.getOrDefault("summary", "")) : truncateText(summary, 200));
        out.put("suggestions", modelSuggestions);
        return out;
    }

    private Map<String, Object> normalizeSuggestion(JsonNode node, int index, int pageCount) {
        if (node == null || !node.isObject()) {
            return null;
        }
        String title = truncateText(node.path("title").asText("").trim(), 30);
        if (title.isBlank()) {
            title = "优化方案 " + index;
        }
        String focus = truncateText(node.path("focus").asText("").trim(), 20);
        String reason = truncateText(node.path("reason").asText("").trim(), 160);
        List<String> items = new ArrayList<>();
        JsonNode itemsNode = node.path("items");
        if (itemsNode.isArray()) {
            for (JsonNode item : itemsNode) {
                String text = truncateText(item.asText("").trim(), 120);
                if (!text.isBlank()) {
                    items.add(text);
                }
                if (items.size() >= 5) {
                    break;
                }
            }
        }
        List<String> basis = new ArrayList<>();
        JsonNode basisNode = node.path("basis");
        if (basisNode.isArray()) {
            for (JsonNode item : basisNode) {
                String text = truncateText(item.asText("").trim(), 100);
                if (!text.isBlank()) {
                    basis.add(text);
                }
                if (basis.size() >= 4) {
                    break;
                }
            }
        }
        if (basis.isEmpty()) {
            basis.add("当前课件页面文本与讲授备注");
            basis.add("公开教材通用教学法");
        }
        List<Map<String, Object>> changes = new ArrayList<>();
        JsonNode changesNode = node.path("changes");
        if (changesNode.isArray()) {
            for (JsonNode change : changesNode) {
                String type = change.path("type").asText("").trim().toUpperCase();
                if ("NOTE".equals(type)) {
                    Integer page = clampPage(change.path("pageNo").asInt(1), pageCount);
                    String text = truncateText(change.path("content").asText("").trim(), 300);
                    if (page != null && !text.isBlank()) {
                        Map<String, Object> ch = new LinkedHashMap<>();
                        ch.put("type", "NOTE");
                        ch.put("pageNo", page);
                        ch.put("content", text);
                        changes.add(ch);
                    }
                } else if ("OVERLAY".equals(type)) {
                    Integer page = clampPage(change.path("pageNo").asInt(1), pageCount);
                    String text = truncateText(change.path("content").asText("").trim(), 80);
                    String style = change.path("style").asText("BOTTOM").trim().toUpperCase();
                    if (!List.of("TOP", "BOTTOM", "CENTER").contains(style)) {
                        style = "BOTTOM";
                    }
                    if (page != null && !text.isBlank()) {
                        Map<String, Object> ch = new LinkedHashMap<>();
                        ch.put("type", "OVERLAY");
                        ch.put("pageNo", page);
                        ch.put("content", text);
                        ch.put("style", style);
                        changes.add(ch);
                    }
                } else if ("NEW_PAGE".equals(type)) {
                    String newTitle = truncateText(change.path("title").asText("").trim(), 30);
                    List<String> bullets = new ArrayList<>();
                    JsonNode bulletsNode = change.path("bullets");
                    if (bulletsNode.isArray()) {
                        for (JsonNode bullet : bulletsNode) {
                            String text = truncateText(bullet.asText("").trim(), 80);
                            if (!text.isBlank()) {
                                bullets.add(text);
                            }
                            if (bullets.size() >= 6) {
                                break;
                            }
                        }
                    }
                    if (newTitle.isBlank() && bullets.isEmpty()) {
                        continue;
                    }
                    Integer afterPage = clampPage(change.path("afterPage").asInt(pageCount), pageCount);
                    Map<String, Object> ch = new LinkedHashMap<>();
                    ch.put("type", "NEW_PAGE");
                    ch.put("afterPage", afterPage == null ? 1 : afterPage);
                    ch.put("title", newTitle.isBlank() ? "课堂补充" : newTitle);
                    ch.put("bullets", bullets);
                    changes.add(ch);
                }
                if (changes.size() >= 4) {
                    break;
                }
            }
        }
        if (changes.isEmpty()) {
            return null;
        }
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("id", "s" + index);
        s.put("title", title);
        s.put("focus", focus.isBlank() ? "改版优化" : focus);
        s.put("reason", reason);
        s.put("items", items);
        s.put("basis", basis);
        s.put("changes", changes);
        return s;
    }

    private JsonNode parseJsonNode(String content) {
        if (content == null || content.isBlank()) {
            return null;
        }
        String text = content.trim();
        if (text.startsWith("```")) {
            text = text.replaceAll("^```[a-zA-Z]*\\s*", "").replaceAll("\\s*```$", "");
        }
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return null;
        }
        try {
            return objectMapper.readTree(text.substring(start, end + 1));
        } catch (Exception e) {
            return null;
        }
    }

    private String truncateText(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    private double clampNum(Double value, double min, double max, double fallback) {
        double num = value == null || value.isNaN() ? fallback : value;
        return Math.max(min, Math.min(max, num));
    }

    private String validHex(String value, String fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        String hex = value.trim();
        if (hex.startsWith("#")) {
            hex = hex.substring(1);
        }
        return hex.matches("[0-9a-fA-F]{6}") ? hex.toUpperCase() : fallback;
    }

    public Courseware requireCourseware(Long id) {
        Courseware courseware = id == null ? null : coursewareMapper.selectById(id);
        if (courseware == null || "ARCHIVED".equals(courseware.getStatus())
                && !canManage(courseware)) {
            throw new BizException(404, "课件不存在或已下架");
        }
        if (courseware.getOrgId() != null && courseware.getOrgId() != 0
                && !Objects.equals(courseware.getOrgId(), UserContext.orgId())) {
            throw new BizException(404, "课件不存在");
        }
        return courseware;
    }

    public CoursewareVersion requireVersion(Long id) {
        CoursewareVersion version = id == null ? null : versionMapper.selectById(id);
        if (version == null) {
            throw new BizException(404, "课件版本不存在");
        }
        return version;
    }

    public CoursewareScene sceneForVersion(CoursewareVersion version) {
        VersionContent content = contentSafe(version);
        int pageCount = version.getPageCount() == null ? 0 : version.getPageCount();
        return sceneService.ensureScene(content.scene, pageCount, content.overlays());
    }

    public VersionContent contentForVersion(CoursewareVersion version) {
        return contentSafe(version);
    }

    public boolean canManage(Courseware courseware) {
        if (courseware == null) {
            return false;
        }
        if ("PLATFORM".equals(courseware.getVisibility())) {
            return scopeService.isPlatformAdmin();
        }
        if (scopeService.isBoss() || scopeService.isPlatformAdmin()) {
            return true;
        }
        return scopeService.hasMenu("/pc/courseware-review");
    }

    private boolean canTeach(Courseware courseware) {
        if (canManage(courseware)) {
            return true;
        }
        if (scopeService.hasMenu("/pc/coursewares")) {
            return matchesGrant(courseware, false);
        }
        return false;
    }

    private boolean canDerive(Courseware courseware) {
        if (canManage(courseware)) {
            return true;
        }
        if (scopeService.hasMenu("/pc/coursewares")) {
            return matchesGrant(courseware, true);
        }
        return false;
    }

    /**
     * 没有配置任何授权时，视为对全机构老师开放；一旦配置授权，就按授权与到期时间判断
     */
    private boolean matchesGrant(Courseware courseware, boolean needEdit) {
        List<CoursewareGrant> grants = grantMapper.selectList(new LambdaQueryWrapper<CoursewareGrant>()
                .eq(CoursewareGrant::getCoursewareId, courseware.getId())
                .eq(CoursewareGrant::getOrgId, UserContext.orgId()));
        if (grants.isEmpty()) {
            return true;
        }
        LocalDateTime now = LocalDateTime.now();
        Long campusId = CampusContext.get();
        for (CoursewareGrant grant : grants) {
            if (grant.getExpireAt() != null && grant.getExpireAt().isBefore(now)) {
                continue;
            }
            if (needEdit && (grant.getCanEdit() == null || grant.getCanEdit() == 0)) {
                continue;
            }
            if (!needEdit && (grant.getCanTeach() == null || grant.getCanTeach() == 0)) {
                continue;
            }
            String type = grant.getTargetType();
            if ("ORG".equals(type)) {
                return true;
            }
            if ("ROLE".equals(type)) {
                return true;
            }
            if ("CAMPUS".equals(type) && campusId != null && Objects.equals(grant.getTargetId(), campusId)) {
                return true;
            }
            if ("USER".equals(type) && Objects.equals(grant.getTargetId(), UserContext.userId())) {
                return true;
            }
        }
        return false;
    }

    /**
     * 公海课件对机构是否开放：没有配置授权即视为全平台可用，配置后需要有效的机构级授权
     */
    private boolean orgGranted(Courseware courseware) {
        List<CoursewareGrant> grants = grantMapper.selectList(new LambdaQueryWrapper<CoursewareGrant>()
                .eq(CoursewareGrant::getCoursewareId, courseware.getId())
                .eq(CoursewareGrant::getOrgId, UserContext.orgId()));
        if (grants.isEmpty()) {
            return true;
        }
        LocalDateTime now = LocalDateTime.now();
        return grants.stream().anyMatch(g -> "ORG".equals(g.getTargetType())
                && (g.getExpireAt() == null || g.getExpireAt().isAfter(now))
                && g.getCanTeach() != null && g.getCanTeach() == 1);
    }

    private void archiveOtherBases(Long coursewareId, Long keepVersionId) {
        versionMapper.update(null, new LambdaUpdateWrapper<CoursewareVersion>()
                .eq(CoursewareVersion::getCoursewareId, coursewareId)
                .eq(CoursewareVersion::getOwnerType, "BASE")
                .ne(CoursewareVersion::getId, keepVersionId)
                .ne(CoursewareVersion::getStatus, "ARCHIVED")
                .set(CoursewareVersion::getStatus, "ARCHIVED"));
    }

    private int nextVersionNo(Long coursewareId) {
        CoursewareVersion last = versionMapper.selectOne(new LambdaQueryWrapper<CoursewareVersion>()
                .eq(CoursewareVersion::getCoursewareId, coursewareId)
                .orderByDesc(CoursewareVersion::getVersionNo)
                .last("limit 1"));
        return last == null || last.getVersionNo() == null ? 1 : last.getVersionNo() + 1;
    }

    private int countTempPages(String token) {
        if (token == null || token.isBlank() || !token.matches("[a-zA-Z0-9]{8,64}")) {
            return 0;
        }
        Path dir = storage.tempPages(token);
        if (!Files.exists(dir)) {
            return 0;
        }
        try (Stream<Path> stream = Files.list(dir)) {
            return (int) stream.filter(p -> p.getFileName().toString().matches("p\\d+\\.jpg")).count();
        } catch (Exception e) {
            return 0;
        }
    }

    /** 课件查看 / 授课 / 改版：校长、平台管理员，或角色菜单里勾选了课件库 / 教研审核 */
    private boolean hasCoursewareAccess() {
        return scopeService.isBoss() || scopeService.isPlatformAdmin()
                || scopeService.hasMenu("/pc/coursewares") || scopeService.hasMenu("/pc/courseware-review");
    }

    /** 教研审核 / 基线维护 / 授权 / 导入私海：校长、平台管理员，或勾选了教研审核菜单 */
    private boolean canReview() {
        return scopeService.isBoss() || scopeService.isPlatformAdmin()
                || scopeService.hasMenu("/pc/courseware-review");
    }

    /** 访问日志：校长、平台管理员，或勾选了访问日志菜单 */
    private boolean canViewLogs() {
        return scopeService.isBoss() || scopeService.isPlatformAdmin()
                || scopeService.hasMenu("/pc/courseware-logs");
    }

    private void requireManager() {
        if (!canReview()) {
            throw new BizException(403, "当前角色未开通教研审核菜单权限，请联系校长在「系统设置 · 角色与权限」中开启");
        }
    }

    private void requireCoursewareRole() {
        String role = UserContext.get().role();
        if ("PARENT".equals(role) || !hasCoursewareAccess()) {
            throw new BizException(403, "当前角色未开通课件库菜单权限，请联系校长在「系统设置 · 角色与权限」中开启");
        }
    }

    private VersionContent readContent(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(json, VersionContent.class);
        } catch (Exception e) {
            return null;
        }
    }

    private Map<Long, String> userNames(Collection<Long> ids) {
        Set<Long> clean = ids == null ? Set.of() : ids.stream().filter(Objects::nonNull)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        if (clean.isEmpty()) {
            return new HashMap<>();
        }
        return userMapper.selectBatchIds(clean).stream()
                .collect(Collectors.toMap(SysUser::getId, SysUser::getName, (a, b) -> a));
    }

    private void closeReviewTodo(Long versionId) {
        try {
            todoMapper.update(null, new LambdaUpdateWrapper<SysTodo>()
                    .eq(SysTodo::getRefType, "COURSEWARE_VERSION")
                    .eq(SysTodo::getRefId, versionId)
                    .eq(SysTodo::getType, "COURSEWARE_REVIEW")
                    .eq(SysTodo::getStatus, "PENDING")
                    .set(SysTodo::getStatus, "DONE")
                    .set(SysTodo::getDoneAt, LocalDateTime.now())
                    .set(SysTodo::getDoneBy, UserContext.userId()));
        } catch (Exception e) {
            log.warn("close courseware review todo failed: {}", e.getMessage());
        }
    }

    private void cleanTempIfNeeded() {
        long now = System.currentTimeMillis();
        long last = TEMP_CLEAN_AT.get();
        if (now - last > 3600_000L && TEMP_CLEAN_AT.compareAndSet(last, now)) {
            try {
                storage.cleanStaleTemp();
            } catch (Exception e) {
                log.warn("clean courseware temp failed: {}", e.getMessage());
            }
        }
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private String clientIp(HttpServletRequest request) {
        if (request == null) {
            return "";
        }
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }

    private String deviceOf(HttpServletRequest request) {
        if (request == null) {
            return "";
        }
        String ua = request.getHeader("User-Agent");
        if (ua == null) {
            return "";
        }
        return ua.length() > 190 ? ua.substring(0, 190) : ua;
    }
}
