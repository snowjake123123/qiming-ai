package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.CampusContext;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.Campus;
import com.qiming.ai.mapper.CampusMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Objects;

/**
 * 校区读写：一个机构可以有多个校区，默认校区用于新数据归属
 */
@Service
@RequiredArgsConstructor
public class CampusService {

    private final CampusMapper campusMapper;

    public List<Campus> list(Long orgId) {
        return campusMapper.selectList(new LambdaQueryWrapper<Campus>()
                .eq(Campus::getOrgId, orgId)
                .orderByAsc(Campus::getSortNo)
                .orderByAsc(Campus::getId));
    }

    /**
     * 机构默认校区：排序最靠前的启用校区
     */
    public Long defaultCampusId(Long orgId) {
        Campus campus = campusMapper.selectOne(new LambdaQueryWrapper<Campus>()
                .eq(Campus::getOrgId, orgId)
                .eq(Campus::getStatus, "ACTIVE")
                .orderByAsc(Campus::getSortNo)
                .orderByAsc(Campus::getId)
                .last("limit 1"));
        return campus == null ? -1L : campus.getId();
    }

    /**
     * 新建学员 / 线索 / 订单 / 班级时落到哪个校区：优先手动切换的校区，否则默认校区
     */
    public Long currentCampusId() {
        Long selected = CampusContext.get();
        if (selected != null && selected > 0) {
            return selected;
        }
        Long fallback = defaultCampusId(UserContext.orgId());
        return fallback != null && fallback > 0 ? fallback : null;
    }

    /**
     * 保证机构至少有一个「总部」校区：新开通的企业、员工管理都要有校区可归属
     */
    public Long ensureHeadquarters(Long orgId) {
        Campus existing = campusMapper.selectOne(new LambdaQueryWrapper<Campus>()
                .eq(Campus::getOrgId, orgId)
                .orderByAsc(Campus::getSortNo)
                .orderByAsc(Campus::getId)
                .last("limit 1"));
        if (existing != null) {
            return existing.getId();
        }
        Campus campus = new Campus();
        campus.setOrgId(orgId);
        campus.setName("总部");
        campus.setStatus("ACTIVE");
        campus.setSortNo(1);
        campus.setCreatedAt(java.time.LocalDateTime.now());
        campusMapper.insert(campus);
        return campus.getId();
    }

    public Campus require(Long orgId, Long id) {        Campus campus = campusMapper.selectById(id);
        if (campus == null || !Objects.equals(campus.getOrgId(), orgId)) {
            throw new BizException("校区不存在");
        }
        return campus;
    }

    public boolean belongs(Long orgId, Long campusId) {
        if (campusId == null) {
            return false;
        }
        Campus campus = campusMapper.selectById(campusId);
        return campus != null && Objects.equals(campus.getOrgId(), orgId);
    }
}
