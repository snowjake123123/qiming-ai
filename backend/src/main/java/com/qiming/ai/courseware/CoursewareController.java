package com.qiming.ai.courseware;

import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 课件在线化：上传转换、公海私海、版本迭代、教研审核、授权、播放与访问日志
 */
@RestController
@RequestMapping("/api/coursewares")
@RequiredArgsConstructor
public class CoursewareController {

    private final CoursewareService coursewareService;
    private final CoursewareAssetService assetService;
    private final CoursewareExportService exportService;
    private final CoursewareCollabService collabService;
    private final CoursewareAiService aiService;

    @PostMapping("/upload")
    public Result<Map<String, Object>> upload(@RequestParam("file") MultipartFile file) {
        return Result.ok(coursewareService.upload(file));
    }

    @GetMapping(value = "/preview/{token}/{pageNo}", produces = MediaType.IMAGE_JPEG_VALUE)
    public ResponseEntity<byte[]> preview(@PathVariable String token, @PathVariable int pageNo) {
        return image(coursewareService.previewPage(token, pageNo));
    }

    @GetMapping
    public Result<Map<String, Object>> list(@RequestParam(required = false) String keyword,
                                            @RequestParam(required = false) String visibility,
                                            @RequestParam(required = false, defaultValue = "false") boolean mine) {
        // 关键词用于 like 全表匹配，超长会拖慢查询，统一限制 50 个字
        if (keyword != null && keyword.trim().length() > 50) {
            throw new BizException(400, "搜索关键词最多 50 个字");
        }
        return Result.ok(coursewareService.list(keyword, visibility, mine));
    }

    @GetMapping("/reviews")
    public Result<List<Map<String, Object>>> reviews() {
        return Result.ok(coursewareService.reviewQueue());
    }

    @GetMapping("/review-stats")
    public Result<Map<String, Object>> reviewStats() {
        return Result.ok(coursewareService.reviewStats());
    }

    @GetMapping("/review-history")
    public Result<List<Map<String, Object>>> reviewHistory(@RequestParam(required = false) Integer days) {
        return Result.ok(coursewareService.reviewHistory(days));
    }

    @GetMapping("/logs")
    public Result<Map<String, Object>> logs(@RequestParam(required = false) Long coursewareId,
                                            @RequestParam(required = false) Long versionId,
                                            @RequestParam(required = false) Long userId,
                                            @RequestParam(required = false) Integer days,
                                            @RequestParam(defaultValue = "1") long page,
                                            @RequestParam(defaultValue = "20") long size) {
        return Result.ok(coursewareService.logs(coursewareId, versionId, userId, days, page, size));
    }

    @GetMapping("/{id}")
    public Result<Map<String, Object>> detail(@PathVariable Long id) {
        return Result.ok(coursewareService.detail(id));
    }

    @PostMapping
    public Result<Map<String, Object>> create(@RequestBody CoursewareService.CreateRequest request) {
        return Result.ok(coursewareService.create(request));
    }

    @PostMapping("/{id}/versions")
    public Result<Map<String, Object>> addVersion(@PathVariable Long id,
                                                  @RequestBody CoursewareService.AddVersionRequest request) {
        return Result.ok(coursewareService.addBaseVersion(id, request));
    }

    @PostMapping("/{id}/derive")
    public Result<Map<String, Object>> derive(@PathVariable Long id,
                                              @RequestBody CoursewareService.DeriveRequest request) {
        return Result.ok(coursewareService.derive(id, request));
    }

    @PostMapping("/{id}/clone")
    public Result<Map<String, Object>> clone(@PathVariable Long id) {
        return Result.ok(coursewareService.cloneToOrg(id));
    }

    @PostMapping("/{id}/rollback")
    public Result<Map<String, Object>> rollback(@PathVariable Long id, @RequestParam Long versionId) {
        return Result.ok(coursewareService.rollback(id, versionId));
    }

    @DeleteMapping("/{id}")
    public Result<Map<String, Object>> archive(@PathVariable Long id) {
        return Result.ok(coursewareService.archiveCourseware(id));
    }

    @PutMapping("/versions/{versionId}/content")
    public Result<Map<String, Object>> updateContent(@PathVariable Long versionId,
                                                     @RequestBody CoursewareService.VersionContent content) {
        return Result.ok(coursewareService.updateContent(versionId, content));
    }

    @PostMapping("/versions/{versionId}/submit")
    public Result<Map<String, Object>> submit(@PathVariable Long versionId) {
        return Result.ok(coursewareService.submit(versionId));
    }

    @PostMapping("/versions/{versionId}/review")
    public Result<Map<String, Object>> review(@PathVariable Long versionId,
                                              @RequestBody CoursewareService.ReviewRequest request) {
        return Result.ok(coursewareService.review(versionId, request));
    }

    @GetMapping("/{id}/grants")
    public Result<Map<String, Object>> grants(@PathVariable Long id) {
        return Result.ok(coursewareService.detail(id));
    }

    @PostMapping("/{id}/grants")
    public Result<Map<String, Object>> addGrant(@PathVariable Long id,
                                                @RequestBody CoursewareService.GrantRequest request) {
        return Result.ok(coursewareService.addGrant(id, request));
    }

    @DeleteMapping("/grants/{grantId}")
    public Result<Map<String, Object>> deleteGrant(@PathVariable Long grantId) {
        return Result.ok(coursewareService.deleteGrant(grantId));
    }

    @PostMapping("/{id}/play")
    public Result<Map<String, Object>> play(@PathVariable Long id,
                                            @RequestParam(required = false) Long versionId,
                                            @RequestParam(required = false, defaultValue = "false") boolean preview,
                                            HttpServletRequest request) {
        return Result.ok(coursewareService.play(id, versionId, request, preview));
    }

    @GetMapping(value = "/pages/{versionId}/{pageNo}", produces = MediaType.IMAGE_JPEG_VALUE)
    public ResponseEntity<byte[]> page(@PathVariable Long versionId, @PathVariable int pageNo,
                                       @RequestParam("pt") String playToken,
                                       HttpServletRequest request) {
        return image(coursewareService.page(playToken, versionId, pageNo, request));
    }

    @GetMapping("/pages/{versionId}/media/{name}")
    public ResponseEntity<Resource> media(@PathVariable Long versionId, @PathVariable String name,
                                          @RequestParam("pt") String playToken) {
        CoursewareService.MediaFile file = coursewareService.media(playToken, versionId, name);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(file.contentType()))
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.ACCEPT_RANGES, "bytes")
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline")
                .body(new FileSystemResource(file.path()));
    }

    // ---------------- 在线轻编辑 / AI 改版建议 / 批注层 ----------------

    @GetMapping("/versions/{versionId}/edit")
    public Result<Map<String, Object>> editData(@PathVariable Long versionId) {
        return Result.ok(coursewareService.editData(versionId));
    }

    @PostMapping("/versions/{versionId}/pages/text")
    public Result<Map<String, Object>> addTextPage(@PathVariable Long versionId,
                                                   @RequestBody CoursewareService.TextPageRequest request) {
        return Result.ok(coursewareService.addTextPage(versionId, request));
    }

    @PostMapping("/versions/{versionId}/pages/image")
    public Result<Map<String, Object>> addImagePage(@PathVariable Long versionId,
                                                    @RequestParam("file") MultipartFile file,
                                                    @RequestParam(required = false) Integer index) {
        return Result.ok(coursewareService.addImagePage(versionId, file, index));
    }

    @PostMapping("/versions/{versionId}/pages/{pageNo}/replace")
    public Result<Map<String, Object>> replacePage(@PathVariable Long versionId, @PathVariable int pageNo,
                                                   @RequestParam("file") MultipartFile file) {
        return Result.ok(coursewareService.replacePageImage(versionId, pageNo, file));
    }

    @DeleteMapping("/versions/{versionId}/pages/{pageNo}")
    public Result<Map<String, Object>> deletePage(@PathVariable Long versionId, @PathVariable int pageNo) {
        return Result.ok(coursewareService.deletePage(versionId, pageNo));
    }

    @PostMapping("/versions/{versionId}/pages/{pageNo}/move")
    public Result<Map<String, Object>> movePage(@PathVariable Long versionId, @PathVariable int pageNo,
                                                @RequestBody Map<String, Object> body) {
        String direction = body == null ? null : String.valueOf(body.getOrDefault("direction", ""));
        return Result.ok(coursewareService.movePage(versionId, pageNo, direction));
    }

    @PostMapping("/versions/{versionId}/pages/reorder")
    public Result<Map<String, Object>> reorderPages(@PathVariable Long versionId,
                                                    @RequestBody Map<String, Object> body) {
        List<Integer> order = new ArrayList<>();
        Object raw = body == null ? null : body.get("order");
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                try {
                    order.add(Integer.valueOf(String.valueOf(item)));
                } catch (Exception e) {
                    throw new BizException("页序参数不正确");
                }
            }
        }
        return Result.ok(coursewareService.reorderPages(versionId, order));
    }

    @PostMapping("/versions/{versionId}/pages/{pageNo}/duplicate")
    public Result<Map<String, Object>> duplicatePage(@PathVariable Long versionId, @PathVariable int pageNo) {
        return Result.ok(coursewareService.duplicatePage(versionId, pageNo));
    }

    @PostMapping("/versions/{versionId}/pages/structured")
    public Result<Map<String, Object>> addStructuredPage(@PathVariable Long versionId,
                                                         @RequestBody CoursewareService.StructuredPageRequest request) {
        return Result.ok(coursewareService.addStructuredPage(versionId, request));
    }

    @GetMapping("/versions/{versionId}/diff")
    public Result<Map<String, Object>> diff(@PathVariable Long versionId) {
        return Result.ok(collabService.diff(versionId));
    }

    @GetMapping("/versions/{versionId}/export")
    public ResponseEntity<byte[]> export(@PathVariable Long versionId,
                                         @RequestParam(required = false, defaultValue = "pdf") String format) {
        CoursewareExportService.ExportFile file = exportService.export(versionId, format);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(file.contentType()))
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(file.filename(), StandardCharsets.UTF_8).build().toString())
                .cacheControl(CacheControl.noStore())
                .body(file.bytes());
    }

    // ---------------- 素材库 ----------------

    @GetMapping("/assets")
    public Result<List<Map<String, Object>>> assets() {
        return Result.ok(assetService.list());
    }

    @PostMapping("/assets")
    public Result<Map<String, Object>> uploadAsset(@RequestParam("file") MultipartFile file,
                                                   @RequestParam(required = false) Long coursewareId) {
        return Result.ok(assetService.upload(file, coursewareId));
    }

    @GetMapping("/assets/{id}/file")
    public ResponseEntity<Resource> assetFile(@PathVariable Long id) {
        CoursewareAssetService.AssetFile file = assetService.file(id);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(file.mime() == null ? "application/octet-stream" : file.mime()))
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.ACCEPT_RANGES, "bytes")
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline")
                .body(new FileSystemResource(file.path()));
    }

    @DeleteMapping("/assets/{id}")
    public Result<Map<String, Object>> deleteAsset(@PathVariable Long id) {
        assetService.delete(id);
        return Result.ok(Map.of("ok", true));
    }

    // ---------------- 评论 / @ / 版本对比 / 课堂答题 ----------------

    @GetMapping("/versions/{versionId}/comments")
    public Result<List<Map<String, Object>>> comments(@PathVariable Long versionId) {
        return Result.ok(collabService.comments(versionId));
    }

    @PostMapping("/versions/{versionId}/comments")
    public Result<Map<String, Object>> addComment(@PathVariable Long versionId,
                                                  @RequestBody Map<String, Object> body) {
        return Result.ok(collabService.addComment(versionId, body));
    }

    @PostMapping("/versions/{versionId}/comments/{commentId}/resolve")
    public Result<Map<String, Object>> resolveComment(@PathVariable Long versionId, @PathVariable Long commentId,
                                                      @RequestBody(required = false) Map<String, Object> body) {
        boolean resolved = body == null || body.get("resolved") == null
                || Boolean.parseBoolean(String.valueOf(body.get("resolved")));
        return Result.ok(collabService.resolveComment(versionId, commentId, resolved));
    }

    @DeleteMapping("/versions/{versionId}/comments/{commentId}")
    public Result<Map<String, Object>> deleteComment(@PathVariable Long versionId, @PathVariable Long commentId) {
        return Result.ok(collabService.deleteComment(versionId, commentId));
    }

    @GetMapping("/versions/{versionId}/mention-users")
    public Result<List<Map<String, Object>>> mentionUsers(@PathVariable Long versionId) {
        return Result.ok(collabService.mentionUsers(versionId));
    }

    @PostMapping("/versions/{versionId}/quiz-response")
    public Result<Map<String, Object>> quizResponse(@PathVariable Long versionId,
                                                    @RequestBody Map<String, Object> body) {
        return Result.ok(collabService.submitQuizResponse(versionId, body));
    }

    @GetMapping("/versions/{versionId}/quiz-stats")
    public Result<Map<String, Object>> quizStats(@PathVariable Long versionId) {
        return Result.ok(collabService.quizStats(versionId));
    }

    @PostMapping("/versions/{versionId}/ai-suggest")
    public Result<Map<String, Object>> aiSuggest(@PathVariable Long versionId) {
        return Result.ok(coursewareService.aiSuggest(versionId));
    }

    @PostMapping("/versions/{versionId}/ai-generate")
    public Result<Map<String, Object>> aiGenerate(@PathVariable Long versionId,
                                                  @RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(aiService.generate(versionId, body));
    }

    @PostMapping("/versions/{versionId}/ai-beautify")
    public Result<Map<String, Object>> aiBeautify(@PathVariable Long versionId,
                                                  @RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(aiService.beautify(versionId, body));
    }

    @PostMapping("/versions/{versionId}/ai-apply")
    public Result<Map<String, Object>> aiApply(@PathVariable Long versionId,
                                               @RequestBody CoursewareService.AiApplyRequest request) {
        return Result.ok(coursewareService.aiApply(versionId, request));
    }

    @GetMapping("/versions/{versionId}/annotations")
    public Result<Map<String, Object>> annotations(@PathVariable Long versionId) {
        return Result.ok(coursewareService.annotations(versionId));
    }

    @PutMapping("/versions/{versionId}/annotations")
    public Result<Map<String, Object>> saveAnnotations(@PathVariable Long versionId,
                                                       @RequestBody Map<String, Object> body) {
        return Result.ok(coursewareService.saveAnnotations(versionId, body));
    }

    @PostMapping("/access")
    public Result<Map<String, Object>> access(@RequestBody Map<String, Object> body) {
        Long versionId = body.get("versionId") == null ? null : Long.valueOf(body.get("versionId").toString());
        Integer pageNo = body.get("pageNo") == null ? null : Integer.valueOf(body.get("pageNo").toString());
        Integer duration = body.get("duration") == null ? null : Integer.valueOf(body.get("duration").toString());
        return Result.ok(coursewareService.access(versionId, pageNo, duration));
    }

    @GetMapping(value = "/{id}/cover", produces = MediaType.IMAGE_JPEG_VALUE)
    public ResponseEntity<byte[]> cover(@PathVariable Long id) {
        return image(coursewareService.cover(id));
    }

    private ResponseEntity<byte[]> image(byte[] bytes) {
        return ResponseEntity.ok()
                .contentType(MediaType.IMAGE_JPEG)
                .cacheControl(CacheControl.noStore())
                .header("Pragma", "no-cache")
                .header("X-Content-Type-Options", "nosniff")
                .body(bytes);
    }
}
