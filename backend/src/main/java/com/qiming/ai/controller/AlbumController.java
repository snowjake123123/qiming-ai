package com.qiming.ai.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.Campus;
import com.qiming.ai.entity.EduAlbumItem;
import com.qiming.ai.entity.EduClass;
import com.qiming.ai.entity.Org;
import com.qiming.ai.entity.Student;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.CampusMapper;
import com.qiming.ai.mapper.EduAlbumItemMapper;
import com.qiming.ai.mapper.EduClassMapper;
import com.qiming.ai.mapper.OrgMapper;
import com.qiming.ai.mapper.StudentMapper;
import com.qiming.ai.mapper.SysUserMapper;
import com.qiming.ai.service.CampusService;
import com.qiming.ai.service.NotificationService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 课堂照片 / 视频相册：按班级或学员归档，单条可生成家长免登录查看的分享链接
 */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class AlbumController {

    private final EduAlbumItemMapper albumMapper;
    private final StudentMapper studentMapper;
    private final EduClassMapper classMapper;
    private final SysUserMapper userMapper;
    private final OrgMapper orgMapper;
    private final CampusMapper campusMapper;
    private final ScopeService scopeService;
    private final CampusService campusService;
    private final NotificationService notificationService;

    @Value("${qiming.upload-dir:./uploads}")
    private String uploadDir;

    @GetMapping("/albums")
    public Result<List<Map<String, Object>>> list(@RequestParam(required = false) Long classId,
                                                  @RequestParam(required = false) Long studentId,
                                                  @RequestParam(required = false) String type) {
        if (scopeService.isParent()) {
            throw new BizException(403, "家长请通过分享链接查看相册");
        }
        LambdaQueryWrapper<EduAlbumItem> query = new LambdaQueryWrapper<EduAlbumItem>()
                .eq(EduAlbumItem::getOrgId, UserContext.orgId())
                .eq(classId != null, EduAlbumItem::getClassId, classId)
                .eq(studentId != null, EduAlbumItem::getStudentId, studentId)
                .eq(type != null && !type.isBlank() && !"ALL".equals(type), EduAlbumItem::getType, type)
                .orderByDesc(EduAlbumItem::getId)
                .last("limit 200");
        Long campus = scopeService.campusFilter();
        if (campus != null) {
            query.eq(EduAlbumItem::getCampusId, campus);
        }
        List<EduAlbumItem> items = albumMapper.selectList(query);
        if (scopeService.isTeacher()) {
            // 老师只看自己班级 / 自己上传 / 自己负责学员的相册
            List<Long> myClassIds = scopeService.visibleClassIds();
            Set<Long> myStudents = scopeService.visibleStudentIds() == null ? Set.of()
                    : Set.copyOf(scopeService.visibleStudentIds());
            Long me = UserContext.userId();
            items = items.stream()
                    .filter(item -> Objects.equals(item.getCreatedBy(), me)
                            || (item.getClassId() != null && myClassIds != null && myClassIds.contains(item.getClassId()))
                            || (item.getStudentId() != null && myStudents.contains(item.getStudentId())))
                    .toList();
        }
        return Result.ok(view(items));
    }

    public record SaveRequest(Long classId, Long studentId, Long lessonId, String type,
                              String url, String title) {
    }

    @PostMapping("/albums")
    public Result<Map<String, Object>> create(@RequestBody SaveRequest request) {
        if (scopeService.isParent() || scopeService.isSales()) {
            throw new BizException(403, "仅校长、老师或平台管理员可上传课堂相册");
        }
        String url = request.url() == null ? "" : request.url().trim();
        if (url.isEmpty()) {
            throw new BizException("请先上传照片或视频");
        }
        Student student = null;
        if (request.studentId() != null) {
            student = studentMapper.selectById(request.studentId());
            if (student == null || !Objects.equals(student.getOrgId(), UserContext.orgId())) {
                throw new BizException("学员不存在");
            }
            if (!scopeService.canAccessStudent(student)) {
                throw new BizException(403, "该学员不在你负责的班级");
            }
        }
        EduClass clazz = null;
        Long classId = request.classId() != null ? request.classId()
                : (student == null ? null : student.getClassId());
        if (classId != null) {
            clazz = classMapper.selectById(classId);
            if (clazz == null || !Objects.equals(clazz.getOrgId(), UserContext.orgId())) {
                throw new BizException("班级不存在");
            }
        }
        EduAlbumItem item = new EduAlbumItem();
        item.setOrgId(UserContext.orgId());
        item.setCampusId(student != null && student.getCampusId() != null ? student.getCampusId()
                : (clazz != null && clazz.getCampusId() != null ? clazz.getCampusId() : campusService.currentCampusId()));
        item.setClassId(classId);
        item.setStudentId(student == null ? null : student.getId());
        item.setLessonId(request.lessonId());
        item.setType("VIDEO".equalsIgnoreCase(request.type()) ? "VIDEO" : "PHOTO");
        item.setUrl(url);
        item.setTitle(request.title() == null || request.title().isBlank()
                ? (student == null ? "课堂记录" : student.getName() + " 的课堂记录") : request.title().trim());
        item.setCreatedBy(UserContext.userId());
        item.setCreatedAt(LocalDateTime.now());
        albumMapper.insert(item);
        if (student != null) {
            notificationService.notifyStudent(item.getOrgId(), student.getId(), "ALBUM",
                    "新的课堂相册", item.getTitle(), "ALBUM", item.getId());
        } else {
            notificationService.notifyClass(item.getOrgId(), classId, "ALBUM",
                    "新的课堂相册", item.getTitle(), "ALBUM", item.getId());
        }
        return Result.ok(Map.of("id", item.getId()));
    }

    @DeleteMapping("/albums/{id}")
    public Result<Map<String, Object>> remove(@PathVariable Long id) {
        EduAlbumItem item = requireItem(id);
        boolean manager = scopeService.isBoss() || scopeService.isPlatformAdmin();
        if (!manager && !Objects.equals(item.getCreatedBy(), UserContext.userId())) {
            throw new BizException(403, "只能删除自己上传的相册内容");
        }
        albumMapper.deleteById(id);
        return Result.ok(Map.of("id", id));
    }

    /**
     * 生成家长查看链接：同一条内容重复分享返回同一个 token
     */
    @PostMapping("/albums/{id}/share")
    public Result<Map<String, Object>> share(@PathVariable Long id) {
        EduAlbumItem item = requireItem(id);
        if (item.getShareToken() == null || item.getShareToken().isBlank()) {
            item.setShareToken(UUID.randomUUID().toString().replace("-", ""));
            albumMapper.updateById(item);
        }
        return Result.ok(Map.of("token", item.getShareToken()));
    }

    @GetMapping("/public/album/{token}")
    public Result<Map<String, Object>> publicView(@PathVariable String token) {
        EduAlbumItem item = albumMapper.selectOne(new LambdaQueryWrapper<EduAlbumItem>()
                .eq(EduAlbumItem::getShareToken, token).last("limit 1"));
        if (item == null) {
            throw new BizException(404, "链接已失效，请联系老师重新分享");
        }
        Org org = orgMapper.selectById(item.getOrgId());
        Student student = item.getStudentId() == null ? null : studentMapper.selectById(item.getStudentId());
        Campus campus = item.getCampusId() == null ? null : campusMapper.selectById(item.getCampusId());
        List<EduAlbumItem> more = item.getStudentId() == null ? List.of()
                : albumMapper.selectList(new LambdaQueryWrapper<EduAlbumItem>()
                .eq(EduAlbumItem::getOrgId, item.getOrgId())
                .eq(EduAlbumItem::getStudentId, item.getStudentId())
                .ne(EduAlbumItem::getId, item.getId())
                .orderByDesc(EduAlbumItem::getId).last("limit 11"));
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("orgName", org == null ? "启明AI 合作机构" : org.getName());
        view.put("campusName", campus == null ? "" : campus.getName());
        view.put("studentName", student == null ? "学员" : student.getName());
        view.put("title", item.getTitle());
        view.put("type", item.getType());
        view.put("url", publicFileUrl(token, item.getId()));
        view.put("createdAt", item.getCreatedAt());
        final String shareToken = token;
        view.put("more", more.stream().map(m -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", m.getId());
            row.put("type", m.getType());
            row.put("url", publicFileUrl(shareToken, m.getId()));
            row.put("title", m.getTitle());
            row.put("createdAt", m.getCreatedAt());
            return row;
        }).toList());
        return Result.ok(view);
    }

    /**
     * 家长查看分享时不需要登录：按分享 token + 内容 id 流式返回图片/视频
     */
    @GetMapping("/public/album/{token}/file/{itemId}")
    public ResponseEntity<Resource> publicFile(@PathVariable String token, @PathVariable Long itemId) {
        EduAlbumItem shared = albumMapper.selectOne(new LambdaQueryWrapper<EduAlbumItem>()
                .eq(EduAlbumItem::getShareToken, token).last("limit 1"));
        if (shared == null) {
            return ResponseEntity.notFound().build();
        }
        EduAlbumItem item = albumMapper.selectById(itemId);
        if (item == null || !Objects.equals(item.getOrgId(), shared.getOrgId())) {
            return ResponseEntity.notFound().build();
        }
        String[] parts = (item.getUrl() == null ? "" : item.getUrl()).split("/");
        if (parts.length < 4) {
            return ResponseEntity.notFound().build();
        }
        String name = parts[parts.length - 1];
        String date = parts[parts.length - 2];
        String org = parts[parts.length - 3];
        Path path = Paths.get(uploadDir, org, date, name).toAbsolutePath().normalize();
        if (!Files.exists(path)) {
            return ResponseEntity.notFound().build();
        }
        String lower = name.toLowerCase();
        MediaType type = lower.endsWith(".mp4") ? MediaType.parseMediaType("video/mp4")
                : lower.endsWith(".png") ? MediaType.IMAGE_PNG
                : lower.endsWith(".webp") ? MediaType.parseMediaType("image/webp")
                : MediaType.IMAGE_JPEG;
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, "max-age=3600")
                .contentType(type)
                .body(new FileSystemResource(path));
    }

    private String publicFileUrl(String token, Long itemId) {
        return "/api/public/album/" + token + "/file/" + itemId;
    }

    private List<Map<String, Object>> view(List<EduAlbumItem> items) {
        Map<Long, Student> students = studentMapper.selectList(new LambdaQueryWrapper<Student>()
                        .eq(Student::getOrgId, UserContext.orgId())).stream()
                .collect(Collectors.toMap(Student::getId, Function.identity()));
        Map<Long, String> classes = classMapper.selectList(new LambdaQueryWrapper<EduClass>()
                        .eq(EduClass::getOrgId, UserContext.orgId())).stream()
                .collect(Collectors.toMap(EduClass::getId, EduClass::getName));
        Map<Long, String> users = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getOrgId, UserContext.orgId())).stream()
                .collect(Collectors.toMap(SysUser::getId, SysUser::getName));
        return items.stream().map(item -> {
            Student student = item.getStudentId() == null ? null : students.get(item.getStudentId());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", item.getId());
            row.put("type", item.getType());
            row.put("url", item.getUrl());
            row.put("title", item.getTitle());
            row.put("classId", item.getClassId());
            row.put("className", item.getClassId() == null ? "" : classes.getOrDefault(item.getClassId(), ""));
            row.put("studentId", item.getStudentId());
            row.put("studentName", student == null ? "全班" : student.getName());
            row.put("lessonId", item.getLessonId());
            row.put("shareToken", item.getShareToken());
            row.put("createdByName", item.getCreatedBy() == null ? "" : users.getOrDefault(item.getCreatedBy(), ""));
            row.put("createdAt", item.getCreatedAt());
            return row;
        }).toList();
    }

    private EduAlbumItem requireItem(Long id) {
        EduAlbumItem item = albumMapper.selectById(id);
        if (item == null || !Objects.equals(item.getOrgId(), UserContext.orgId())) {
            throw new BizException("相册内容不存在");
        }
        return item;
    }
}
