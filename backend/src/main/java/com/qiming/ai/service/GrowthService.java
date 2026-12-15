package com.qiming.ai.service;

import com.qiming.ai.common.SubjectProfile;
import com.qiming.ai.entity.GrowthMetric;
import com.qiming.ai.mapper.GrowthMetricMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.Map;

/**
 * 把打卡评分、测评维度写入成长档案，让成长曲线随真实教学数据生长
 */
@Service
@RequiredArgsConstructor
public class GrowthService {

    private final GrowthMetricMapper growthMapper;

    private static final Map<String, String> LEGACY_DIMENSION_MAP = Map.of(
            "listening", "LISTENING",
            "speaking", "SPEAKING",
            "reading", "READING",
            "phonics", "PHONICS",
            "confidence", "CONFIDENCE",
            "habit", "HABIT");

    public void record(Long orgId, Long studentId, String dimension, Integer score) {
        if (orgId == null || studentId == null || score == null || score < 0 || score > 100) {
            return;
        }
        GrowthMetric metric = new GrowthMetric();
        metric.setOrgId(orgId);
        metric.setStudentId(studentId);
        metric.setTerm(term());
        metric.setDimension(dimension);
        metric.setScore(score);
        metric.setRecordedAt(LocalDate.now());
        growthMapper.insert(metric);
    }

    /**
     * 打卡/测验默认落到学科的主维度上：英语记口语，美术记造型，舞蹈记表现力等
     */
    public String primaryDimension(String subjectCode) {
        return switch (SubjectProfile.of(subjectCode).code()) {
            case "ART" -> "SHAPE";
            case "DANCE" -> "EXPRESSION";
            case "CALLIGRAPHY" -> "STROKE";
            case "MUSIC" -> "TUNING";
            case "STEM" -> "HANDS_ON";
            case "OTHER" -> "PRACTICE";
            default -> "SPEAKING";
        };
    }

    public void recordAssessment(Long orgId, Long studentId, Map<String, Integer> scores) {
        if (scores == null) {
            return;
        }
        scores.forEach((key, value) -> {
            String dimension = dimensionOf(key);
            if (dimension != null) {
                record(orgId, studentId, dimension, value);
            }
        });
    }

    /**
     * 兼容英语六维的旧 key，同时支持各学科新增的维度 key
     */
    private String dimensionOf(String key) {
        if (key == null || key.isBlank()) {
            return null;
        }
        String upper = key.trim().toUpperCase();
        boolean known = SubjectProfile.all().stream()
                .anyMatch(p -> p.dimensions().stream().anyMatch(d -> d.key().equals(upper)));
        if (known) {
            return upper;
        }
        return LEGACY_DIMENSION_MAP.get(key.trim().toLowerCase());
    }

    private String term() {
        LocalDate today = LocalDate.now();
        int month = today.getMonthValue();
        String season = month >= 2 && month <= 8 ? "春季" : "秋季";
        return today.getYear() + season;
    }
}
