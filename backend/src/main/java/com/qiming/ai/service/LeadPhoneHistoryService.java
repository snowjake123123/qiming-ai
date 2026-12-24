package com.qiming.ai.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 线索历史手机号：最新号码作为主号码，被替换的旧号码按时间顺序保存为号码列表，
 * 同时把旧号码、新号码与变更时间追加到备注，支持按历史号码搜索与直接拨打。
 */
@Service
@RequiredArgsConstructor
public class LeadPhoneHistoryService {

    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final int MAX_HISTORY = 30;
    /** crm_lead.remark 字段长度有限，追加时保留最新记录 */
    private static final int MAX_REMARK = 480;

    private final ObjectMapper objectMapper;

    public String formatTime(LocalDateTime time) {
        return (time == null ? LocalDateTime.now() : time).format(TIME_FMT);
    }

    /** 记录一次号码变更：existingJson 为原 phone_history，返回新的 JSON 数组（最新在前） */
    public String recordChange(String existingJson, String oldPhone, String newPhone,
                               String source, LocalDateTime time) {
        String oldTrim = trim(oldPhone);
        String newTrim = trim(newPhone);
        if (oldTrim.isEmpty() || oldTrim.equals(newTrim)) {
            return existingJson;
        }
        List<Map<String, Object>> list = new ArrayList<>(parse(existingJson));
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("phone", oldTrim);
        item.put("newPhone", newTrim);
        item.put("changedAt", formatTime(time));
        item.put("source", source == null ? "" : source.trim());
        list.add(0, item);
        if (list.size() > MAX_HISTORY) {
            list = new ArrayList<>(list.subList(0, MAX_HISTORY));
        }
        try {
            return objectMapper.writeValueAsString(list);
        } catch (Exception e) {
            return existingJson;
        }
    }

    public String phoneChangeRemark(String oldPhone, String newPhone, String source, LocalDateTime time) {
        String timeText = formatTime(time);
        String oldTrim = trim(oldPhone);
        String newTrim = trim(newPhone);
        String sourceText = source == null || source.isBlank() ? "" : "，" + source.trim();
        if (newTrim.isEmpty()) {
            return "手机号清空：原 " + oldTrim + "（" + timeText + sourceText + "）";
        }
        return "手机号变更：" + oldTrim + " → " + newTrim + "（" + timeText + sourceText + "）";
    }

    public String appendRemark(String remark, String entry) {
        if (entry == null || entry.isBlank()) {
            return remark == null ? "" : remark;
        }
        String base = remark == null ? "" : remark.trim();
        String merged = base.isEmpty() ? entry.trim() : base + "；" + entry.trim();
        if (merged.length() <= MAX_REMARK) {
            return merged;
        }
        return "…" + merged.substring(merged.length() - MAX_REMARK + 1);
    }

    public List<Map<String, Object>> parse(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            List<Map<String, Object>> list = objectMapper.readValue(
                    json, new TypeReference<List<Map<String, Object>>>() {});
            return list == null ? List.of() : list;
        } catch (Exception e) {
            return List.of();
        }
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }
}
