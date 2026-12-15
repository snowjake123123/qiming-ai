package com.qiming.ai.controller;

import com.qiming.ai.common.Result;
import com.qiming.ai.common.SubjectProfile;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.Org;
import com.qiming.ai.mapper.OrgMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 学科画像：前端按机构品类渲染成长维度、打卡形式、测验题型与文案
 */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class SubjectController {

    private final OrgMapper orgMapper;

    @GetMapping("/subjects")
    public Result<List<Map<String, Object>>> subjects() {
        return Result.ok(SubjectProfile.all().stream().map(SubjectProfile::view).toList());
    }

    /**
     * 当前机构默认学科画像（机构品类），课程未单独指定学科时按它处理
     */
    @GetMapping("/subject-profile")
    public Result<Map<String, Object>> current() {
        Org org = orgMapper.selectById(UserContext.orgId());
        SubjectProfile.Profile profile = SubjectProfile.of(org == null ? null : org.getCategory());
        Map<String, Object> view = new LinkedHashMap<>(SubjectProfile.view(profile));
        view.put("orgCategory", org == null || org.getCategory() == null ? "" : org.getCategory());
        return Result.ok(view);
    }
}
