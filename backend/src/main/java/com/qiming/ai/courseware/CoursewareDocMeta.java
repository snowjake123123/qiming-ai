package com.qiming.ai.courseware;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 课件版本扩展元数据：逐页提取出的文本（供 AI 改版建议参考）与 PPTX 内嵌音视频映射。
 * 随版本保存，不改动原文件，也不对外暴露原文件路径。
 */
public class CoursewareDocMeta {

    /** 每页提取到的文本，下标 0 对应第 1 页 */
    public List<String> pageTexts = new ArrayList<>();

    /** 页码（字符串）→ 该页内嵌音视频列表 */
    public Map<String, List<Media>> media = new LinkedHashMap<>();

    public static class Media {
        /** 受控存储下的文件名，如 media1.mp4 */
        public String name;
        /** 相对版本目录的路径：media/media1.mp4 */
        public String path;
        /** video / audio */
        public String type;
        public String mime;
        public String label;

        public Media() {
        }

        public Media(String name, String path, String type, String mime, String label) {
            this.name = name;
            this.path = path;
            this.type = type;
            this.mime = mime;
            this.label = label;
        }
    }
}
