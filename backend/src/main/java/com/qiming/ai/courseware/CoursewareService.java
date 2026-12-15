package com.qiming.ai.courseware;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qiming.ai.auth.JwtUtil;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.CampusContext;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.Courseware;
import com.qiming.ai.entity.CoursewareAccessLog;
import com.qiming.ai.entity.CoursewareGrant;
import com.qiming.ai.entity.CoursewareReview;
import com.qiming.ai.entity.CoursewareVersion;
import com.qiming.ai.entity.SysTodo;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.CoursewareAccessLogMapper;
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

import java.nio.file.Files;
import java.nio.file.Path;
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
    private final JwtUtil jwtUtil;
    private final TodoService todoService;
    private final ScopeService scopeService;
    private final ObjectMapper objectMapper;

    @Value("${qiming.courseware.play-token-minutes:90}")
    private long playTokenMinutes;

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
        if ("PARENT".equals(role) || "SALES".equals(role)) {
            throw new BizException(403, "仅校长、老师与平台管理员可访问课件库");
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
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin()) {
            throw new BizException(403, "只有校长可以导入公海课件到本机构");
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
        if (!scopeService.isTeacher()) {
            throw new BizException(403, "只有老师可以在课件基础上做个人改版");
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
        version.setContentJson(source.getContentJson());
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
        CoursewareVersion version = requireVersion(versionId);
        Courseware courseware = requireCourseware(version.getCoursewareId());
        boolean owner = Objects.equals(version.getCreatedBy(), UserContext.userId());
        if (!owner && !canManage(courseware)) {
            throw new BizException(403, "只能修改自己创建的版本");
        }
        if (!List.of("DRAFT", "REJECTED").contains(version.getStatus())) {
            throw new BizException("已提交审核或已归档的版本不能修改，请重新派生一版");
        }
        try {
            version.setContentJson(objectMapper.writeValueAsString(content));
        } catch (Exception e) {
            throw new BizException("备注保存失败");
        }
        version.setUpdatedAt(LocalDateTime.now());
        versionMapper.updateById(version);
        return versionBrief(version);
    }

    public record VersionContent(String summary, Map<String, String> notes) {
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
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin()) {
            throw new BizException(403, "只有校长或平台管理员可以审核课件");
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
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin()) {
            throw new BizException(403, "只有校长或平台管理员可以查看审核记录");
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
        if (scopeService.isBoss() || scopeService.isPlatformAdmin()) {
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
        if (scopeService.isTeacher() && !platformPreview) {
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
        List<Map<String, Object>> pages = new ArrayList<>();
        for (int i = 1; i <= pageCount; i++) {
            Map<String, Object> page = new LinkedHashMap<>();
            page.put("no", i);
            page.put("url", "/api/coursewares/pages/" + version.getId() + "/" + i);
            pages.add(page);
        }
        VersionContent content = readContent(version.getContentJson());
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
        view.put("notes", content == null || content.notes() == null ? Map.of() : content.notes());
        view.put("summary", content == null ? "" : (content.summary() == null ? "" : content.summary()));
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
        Path file = storage.pageFile(base.getDirRef(), 1);
        if (!CoursewareWatermark.exists(file)) {
            throw new BizException(404, "封面不存在");
        }
        return CoursewareWatermark.stamp(file, "QIMINGAI · U" + UserContext.userId() + " · "
                + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd")));
    }

    // ---------------- 访问日志 ----------------

    /**
     * 访问日志分页：page 从 1 开始，size 默认 20、上限 100，由数据库层 LIMIT 分页，
     * total 与统计口径按同一套筛选条件全量计算，不再只统计被截断的前 300 条
     */
    public Map<String, Object> logs(Long coursewareId, Long versionId, Long userId, Integer days,
                                    long page, long size) {
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin()) {
            throw new BizException(403, "只有校长或平台管理员可以查看课件访问日志");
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

    // ---------------- 内部工具 ----------------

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

    private CoursewareVersion requireVersion(Long id) {
        CoursewareVersion version = id == null ? null : versionMapper.selectById(id);
        if (version == null) {
            throw new BizException(404, "课件版本不存在");
        }
        return version;
    }

    private boolean canManage(Courseware courseware) {
        if (courseware == null) {
            return false;
        }
        if ("PLATFORM".equals(courseware.getVisibility())) {
            return scopeService.isPlatformAdmin();
        }
        return scopeService.isBoss() || scopeService.isPlatformAdmin();
    }

    private boolean canTeach(Courseware courseware) {
        if (canManage(courseware)) {
            return true;
        }
        if (!scopeService.isTeacher()) {
            return false;
        }
        return matchesGrant(courseware, false);
    }

    private boolean canDerive(Courseware courseware) {
        if (canManage(courseware)) {
            return true;
        }
        if (!scopeService.isTeacher()) {
            return false;
        }
        return matchesGrant(courseware, true);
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

    private void requireManager() {
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin()) {
            throw new BizException(403, "仅校长或平台管理员可执行该操作");
        }
    }

    private void requireCoursewareRole() {
        String role = UserContext.get().role();
        if ("PARENT".equals(role) || "SALES".equals(role)) {
            throw new BizException(403, "仅校长、老师与平台管理员可操作课件");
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
