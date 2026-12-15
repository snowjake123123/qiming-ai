package com.qiming.ai.courseware;

import com.qiming.ai.common.BizException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * 课件页图存储：原文件与页图分开存，原文件目录不对外提供下载
 */
@Slf4j
@Service
public class CoursewareStorageService {

    @Value("${qiming.upload-dir:./uploads}")
    private String uploadDir;

    public Path root() {
        return Paths.get(uploadDir, "courseware").toAbsolutePath().normalize();
    }

    public Path sourceRoot() {
        return Paths.get(uploadDir, "courseware-src").toAbsolutePath().normalize();
    }

    public String newToken() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    public Path tempPages(String token) {
        return root().resolve("_tmp").resolve(token);
    }

    public Path tempSource(Long orgId, String token, String ext) {
        return sourceRoot().resolve(String.valueOf(orgId)).resolve(token + "." + ext);
    }

    public String dirRef(Long orgId, Long coursewareId, Long versionId) {
        return orgId + "/" + coursewareId + "/" + versionId;
    }

    public Path versionDir(String dirRef) {
        Path path = root().resolve(dirRef).normalize();
        if (!path.startsWith(root())) {
            throw new BizException(500, "课件目录异常");
        }
        return path;
    }

    public Path pageFile(String dirRef, int pageNo) {
        return versionDir(dirRef).resolve("p" + pageNo + ".jpg");
    }

    public void promote(Path from, Path to) {
        try {
            Files.createDirectories(to.getParent());
            if (Files.exists(to)) {
                deleteDir(to);
            }
            try {
                Files.move(from, to, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException moveFailed) {
                copyDir(from, to);
                deleteDir(from);
            }
        } catch (IOException e) {
            log.error("courseware promote failed", e);
            throw new BizException(500, "课件页图保存失败：" + e.getMessage());
        }
    }

    public void copyDir(Path from, Path to) {
        try (Stream<Path> stream = Files.walk(from)) {
            for (Path source : stream.toList()) {
                Path target = to.resolve(from.relativize(source).toString());
                if (Files.isDirectory(source)) {
                    Files.createDirectories(target);
                } else {
                    Files.createDirectories(target.getParent());
                    Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        } catch (IOException e) {
            throw new BizException(500, "课件页图复制失败：" + e.getMessage());
        }
    }

    public void deleteDir(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (Stream<Path> stream = Files.walk(dir)) {
            stream.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // 单个文件删除失败不影响整体
                }
            });
        } catch (IOException ignored) {
            // 目录已不存在
        }
    }

    /**
     * 清理转换目录里超过 24 小时仍未落库的临时页图
     */
    public void cleanStaleTemp() {
        Path tmp = root().resolve("_tmp");
        if (!Files.exists(tmp)) {
            return;
        }
        long deadline = System.currentTimeMillis() - 24L * 3600_000L;
        try (Stream<Path> stream = Files.list(tmp)) {
            stream.filter(Files::isDirectory).forEach(dir -> {
                try {
                    if (Files.getLastModifiedTime(dir).toMillis() < deadline) {
                        deleteDir(dir);
                    }
                } catch (IOException ignored) {
                    // 忽略单个目录
                }
            });
        } catch (IOException ignored) {
            // 目录不存在时忽略
        }
    }
}
