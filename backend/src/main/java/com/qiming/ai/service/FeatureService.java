package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.entity.OrgFeatureFlag;
import com.qiming.ai.entity.OrgPackage;
import com.qiming.ai.mapper.OrgFeatureFlagMapper;
import com.qiming.ai.mapper.OrgPackageMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 企业套餐与功能开关：后端按套餐校验，前端菜单按开通情况显示
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class FeatureService {

    /** 套餐里按需开通的功能，前端菜单只显示已开通的入口 */
    public static final Map<String, String> FEATURES = new LinkedHashMap<>();
    static {
        FEATURES.put("courseware", "课件库与在线授课");
        FEATURES.put("ai_quality", "企微 AI 质检");
        FEATURES.put("script_library", "销售话术库");
        FEATURES.put("multi_intake", "多平台线索接入");
        FEATURES.put("post_assessment", "课后动态测评");
        FEATURES.put("renewal_support", "续费支撑报告");
        FEATURES.put("business_ask", "AI 经营问数");
        FEATURES.put("wecom_ai_bot", "企微 AI 助理");
    }

    public enum Plan {
        BASIC("BASIC", "基础版", 5000, Set.of("courseware"),
                "适合刚起步的单校区，线索、接待、备课与课件在线化"),
        STANDARD("STANDARD", "标准版", 20000,
                Set.of("courseware", "ai_quality", "script_library", "multi_intake", "post_assessment", "wecom_ai_bot"),
                "适合成长期机构，增加企微质检、话术库、多平台接入、课后测评与企微 AI 助理"),
        FLAGSHIP("FLAGSHIP", "旗舰版", 50000,
                Set.of("courseware", "ai_quality", "script_library", "multi_intake", "post_assessment",
                        "renewal_support", "business_ask", "wecom_ai_bot"),
                "适合多校区规模化经营，增加续费支撑、AI 经营问数与企微 AI 助理");

        private final String code;
        private final String label;
        private final int monthlyCredits;
        private final Set<String> features;
        private final String description;

        Plan(String code, String label, int monthlyCredits, Set<String> features, String description) {
            this.code = code;
            this.label = label;
            this.monthlyCredits = monthlyCredits;
            this.features = features;
            this.description = description;
        }

        public String code() {
            return code;
        }

        public String label() {
            return label;
        }

        public int monthlyCredits() {
            return monthlyCredits;
        }

        public Set<String> features() {
            return features;
        }

        public String description() {
            return description;
        }
    }

    private final OrgPackageMapper packageMapper;
    private final OrgFeatureFlagMapper flagMapper;

    public static Plan plan(String code) {
        for (Plan plan : Plan.values()) {
            if (plan.code().equalsIgnoreCase(code)) {
                return plan;
            }
        }
        return Plan.FLAGSHIP;
    }

    /** 没有套餐记录的存量企业按旗舰版处理，避免历史功能被误关 */
    public Plan planOf(Long orgId) {
        OrgPackage current = currentPackage(orgId);
        return current == null ? Plan.FLAGSHIP : plan(current.getPackageCode());
    }

    public OrgPackage currentPackage(Long orgId) {
        return packageMapper.selectOne(new LambdaQueryWrapper<OrgPackage>()
                .eq(OrgPackage::getOrgId, orgId)
                .eq(OrgPackage::getStatus, "ACTIVE")
                .orderByDesc(OrgPackage::getId)
                .last("limit 1"));
    }

    public int monthlyCredits(Long orgId) {
        return planOf(orgId).monthlyCredits();
    }

    public Map<String, Boolean> flags(Long orgId) {
        Set<String> enabled = new LinkedHashSet<>(planOf(orgId).features());
        List<OrgFeatureFlag> overrides = flagMapper.selectList(new LambdaQueryWrapper<OrgFeatureFlag>()
                .eq(OrgFeatureFlag::getOrgId, orgId));
        for (OrgFeatureFlag flag : overrides) {
            if (flag.getEnabled() != null && flag.getEnabled() == 0) {
                enabled.remove(flag.getFeatureCode());
            } else {
                enabled.add(flag.getFeatureCode());
            }
        }
        Map<String, Boolean> result = new LinkedHashMap<>();
        FEATURES.keySet().forEach(code -> result.put(code, enabled.contains(code)));
        return result;
    }

    public void require(Long orgId, String feature) {
        if (!flags(orgId).getOrDefault(feature, true)) {
            throw new BizException(403, "当前套餐未开通「" + FEATURES.getOrDefault(feature, feature)
                    + "」，请联系平台管理员升级套餐");
        }
    }

    public void setFlag(Long orgId, String feature, boolean enabled) {
        if (!FEATURES.containsKey(feature)) {
            throw new BizException("不支持的功能：" + feature);
        }
        OrgFeatureFlag flag = flagMapper.selectOne(new LambdaQueryWrapper<OrgFeatureFlag>()
                .eq(OrgFeatureFlag::getOrgId, orgId)
                .eq(OrgFeatureFlag::getFeatureCode, feature)
                .last("limit 1"));
        if (flag == null) {
            flag = new OrgFeatureFlag();
            flag.setOrgId(orgId);
            flag.setFeatureCode(feature);
        }
        flag.setEnabled(enabled ? 1 : 0);
        flag.setUpdatedAt(LocalDateTime.now());
        if (flag.getId() == null) {
            flagMapper.insert(flag);
        } else {
            flagMapper.updateById(flag);
        }
    }

    public Map<String, Object> activate(Long orgId, String code) {
        Plan plan = plan(code);
        OrgPackage current = currentPackage(orgId);
        // 旧套餐的功能集合：没有套餐记录的存量企业按旗舰版处理，与 planOf 保持一致
        Set<String> previousFeatures = current == null
                ? Plan.FLAGSHIP.features() : plan(current.getPackageCode()).features();
        if (current == null) {
            current = new OrgPackage();
            current.setOrgId(orgId);
            current.setPackageCode(plan.code());
            current.setStatus("ACTIVE");
            current.setStartAt(LocalDateTime.now());
            current.setUpdatedAt(LocalDateTime.now());
            packageMapper.insert(current);
        } else {
            current.setPackageCode(plan.code());
            current.setStatus("ACTIVE");
            current.setStartAt(LocalDateTime.now());
            current.setUpdatedAt(LocalDateTime.now());
            packageMapper.updateById(current);
        }
        Set<String> disabled = new LinkedHashSet<>(previousFeatures);
        disabled.removeAll(plan.features());
        List<Map<String, Object>> disabledFeatures = disabled.stream().map(featureCode -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("code", featureCode);
            item.put("name", FEATURES.getOrDefault(featureCode, featureCode));
            return item;
        }).toList();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("packageCode", plan.code());
        result.put("packageName", plan.label());
        result.put("monthlyCredits", plan.monthlyCredits());
        result.put("features", flags(orgId));
        // 相对旧套餐被关闭的功能：只做提示，历史数据不删除
        result.put("disabledFeatures", disabledFeatures);
        return result;
    }

    public List<Map<String, Object>> catalog() {
        return java.util.Arrays.stream(Plan.values()).map(plan -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("code", plan.code());
            item.put("name", plan.label());
            item.put("monthlyCredits", plan.monthlyCredits());
            item.put("description", plan.description());
            item.put("features", plan.features().stream().sorted().toList());
            item.put("featureNames", plan.features().stream().sorted()
                    .map(code -> FEATURES.getOrDefault(code, code)).toList());
            return item;
        }).toList();
    }

    public static boolean equalsPlan(String a, Plan b) {
        return a != null && Objects.equals(a.toUpperCase(), b.code());
    }
}
