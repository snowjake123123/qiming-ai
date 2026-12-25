package com.qiming.ai.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.Campus;
import com.qiming.ai.entity.SysDepartment;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.CampusMapper;
import com.qiming.ai.mapper.SysDepartmentMapper;
import com.qiming.ai.mapper.SysUserMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 平台部门管理：校区下的部门树，支持本地维护与企微自动同步部门
 */
@RestController
@RequestMapping("/api/departments")
@RequiredArgsConstructor
public class DepartmentController {

    private final SysDepartmentMapper departmentMapper;
    private final CampusMapper campusMapper;
    private final SysUserMapper userMapper;
    private final ScopeService scopeService;

    @GetMapping
    public Result<Map<String, Object>> list(@RequestParam(required = false) Long campusId,
                                            @RequestParam(required = false) String keyword) {
        requireManager();
        Long orgId = UserContext.orgId();
        List<SysDepartment> rows = departmentMapper.selectList(new LambdaQueryWrapper<SysDepartment>()
                .eq(SysDepartment::getOrgId, orgId));
        Map<Long, Campus> campusMap = new LinkedHashMap<>();
        for (Campus campus : campusMapper.selectList(new LambdaQueryWrapper<Campus>()
                .eq(Campus::getOrgId, orgId))) {
            campusMap.put(campus.getId(), campus);
        }
        List<SysUser> staff = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getOrgId, orgId)
                .ne(SysUser::getRole, "PARENT")
                .ne(SysUser::getRole, "PLATFORM_ADMIN"));
        Map<Long, SysUser> userMap = new LinkedHashMap<>();
        Map<Long, Integer> memberCount = new LinkedHashMap<>();
        for (SysUser user : staff) {
            userMap.put(user.getId(), user);
            if (user.getDepartmentId() != null) {
                memberCount.merge(user.getDepartmentId(), 1, Integer::sum);
            }
        }
        String kw = keyword == null ? "" : keyword.trim().toLowerCase();
        List<Map<String, Object>> items = new ArrayList<>();
        for (Map<String, Object> row : treeRows(rows, campusMap, userMap, memberCount, campusId, kw)) {
            items.add(row);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", items);
        result.put("total", rows.size());
        result.put("mappedWecomCount", rows.stream().filter(d -> d.getWecomDeptId() != null).count());
        return Result.ok(result);
    }

    @PostMapping
    public Result<Map<String, Object>> create(@RequestBody Map<String, Object> body) {
        requireManager();
        Long orgId = UserContext.orgId();
        SysDepartment dept = new SysDepartment();
        dept.setOrgId(orgId);
        applyBody(orgId, dept, body, null);
        dept.setSource("LOCAL");
        dept.setCreatedAt(LocalDateTime.now());
        dept.setUpdatedAt(LocalDateTime.now());
        departmentMapper.insert(dept);
        return Result.ok(view(dept));
    }

    @PutMapping("/{id}")
    public Result<Map<String, Object>> update(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        requireManager();
        Long orgId = UserContext.orgId();
        SysDepartment dept = requireDept(orgId, id);
        applyBody(orgId, dept, body, id);
        dept.setUpdatedAt(LocalDateTime.now());
        departmentMapper.updateById(dept);
        // updateById 默认忽略 null，取消校区/负责人需要用 UpdateWrapper 显式置空
        if (dept.getCampusId() == null || dept.getLeaderId() == null) {
            LambdaUpdateWrapper<SysDepartment> clear = new LambdaUpdateWrapper<SysDepartment>()
                    .eq(SysDepartment::getId, id);
            if (dept.getCampusId() == null) {
                clear.set(SysDepartment::getCampusId, null);
            }
            if (dept.getLeaderId() == null) {
                clear.set(SysDepartment::getLeaderId, null);
            }
            departmentMapper.update(null, clear);
        }
        return Result.ok(view(dept));
    }

    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable Long id) {
        requireManager();
        Long orgId = UserContext.orgId();
        SysDepartment dept = requireDept(orgId, id);
        Long children = departmentMapper.selectCount(new LambdaQueryWrapper<SysDepartment>()
                .eq(SysDepartment::getOrgId, orgId)
                .eq(SysDepartment::getParentId, id));
        if (children != null && children > 0) {
            throw new BizException("该部门下还有子部门，请先调整或删除子部门");
        }
        Long members = userMapper.selectCount(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getOrgId, orgId)
                .eq(SysUser::getDepartmentId, id));
        if (members != null && members > 0) {
            throw new BizException("该部门下还有 " + members + " 位员工，请先调整员工部门");
        }
        departmentMapper.deleteById(dept.getId());
        return Result.ok();
    }

    private void requireManager() {
        if (!scopeService.canManageWecom()) {
            throw new BizException(403, "仅校长、平台管理员可维护部门");
        }
    }

    private SysDepartment requireDept(Long orgId, Long id) {
        SysDepartment dept = departmentMapper.selectOne(new LambdaQueryWrapper<SysDepartment>()
                .eq(SysDepartment::getOrgId, orgId)
                .eq(SysDepartment::getId, id).last("limit 1"));
        if (dept == null) {
            throw new BizException("部门不存在");
        }
        return dept;
    }

    private void applyBody(Long orgId, SysDepartment dept, Map<String, Object> body, Long selfId) {
        String name = text(body.get("name"));
        if (name.isEmpty()) {
            throw new BizException("请填写部门名称");
        }
        if (name.length() > 60) {
            throw new BizException("部门名称最多 60 个字符");
        }
        dept.setName(name);
        dept.setCode(text(body.get("code")));
        Long campusId = longValue(body.get("campusId"));
        if (campusId != null && campusId > 0) {
            Campus campus = campusMapper.selectOne(new LambdaQueryWrapper<Campus>()
                    .eq(Campus::getOrgId, orgId).eq(Campus::getId, campusId).last("limit 1"));
            if (campus == null) {
                throw new BizException("校区不存在或不属于当前机构");
            }
            dept.setCampusId(campusId);
        } else {
            dept.setCampusId(null);
        }
        Long parentId = longValue(body.get("parentId"));
        if (parentId != null && parentId > 0) {
            if (Objects.equals(parentId, selfId)) {
                throw new BizException("上级部门不能是自己");
            }
            SysDepartment parent = requireDept(orgId, parentId);
            if (selfId != null && createsCycle(orgId, selfId, parent)) {
                throw new BizException("上级部门不能是自己的下级部门");
            }
            dept.setParentId(parent.getId());
        } else {
            dept.setParentId(0L);
        }
        Long leaderId = longValue(body.get("leaderId"));
        if (leaderId != null && leaderId > 0) {
            SysUser leader = userMapper.selectOne(new LambdaQueryWrapper<SysUser>()
                    .eq(SysUser::getOrgId, orgId).eq(SysUser::getId, leaderId).last("limit 1"));
            if (leader == null) {
                throw new BizException("部门负责人不存在");
            }
            dept.setLeaderId(leaderId);
        } else {
            dept.setLeaderId(null);
        }
        Object sort = body.get("sortNo");
        try {
            dept.setSortNo(sort == null || String.valueOf(sort).isBlank() ? 0 : Integer.parseInt(String.valueOf(sort).trim()));
        } catch (NumberFormatException e) {
            dept.setSortNo(0);
        }
        String status = text(body.get("status")).toUpperCase();
        dept.setStatus("DISABLED".equals(status) ? "DISABLED" : "ACTIVE");
    }

    private boolean createsCycle(Long orgId, Long selfId, SysDepartment parent) {
        Set<Long> visited = new HashSet<>();
        SysDepartment current = parent;
        while (current != null && current.getParentId() != null && current.getParentId() > 0) {
            if (Objects.equals(current.getId(), selfId)) {
                return true;
            }
            if (!visited.add(current.getId())) {
                return true;
            }
            current = departmentMapper.selectOne(new LambdaQueryWrapper<SysDepartment>()
                    .eq(SysDepartment::getOrgId, orgId)
                    .eq(SysDepartment::getId, current.getParentId()).last("limit 1"));
        }
        return current != null && Objects.equals(current.getId(), selfId);
    }

    private List<Map<String, Object>> treeRows(List<SysDepartment> rows, Map<Long, Campus> campusMap,
                                               Map<Long, SysUser> userMap, Map<Long, Integer> memberCount,
                                               Long campusFilter, String keyword) {
        Map<Long, SysDepartment> byId = new LinkedHashMap<>();
        for (SysDepartment row : rows) {
            byId.put(row.getId(), row);
        }
        Comparator<SysDepartment> comparator = Comparator
                .comparingInt((SysDepartment d) -> d.getSortNo() == null ? 0 : d.getSortNo())
                .thenComparingLong(d -> d.getId() == null ? 0L : d.getId());
        Map<Long, List<SysDepartment>> children = new LinkedHashMap<>();
        List<SysDepartment> roots = new ArrayList<>();
        for (SysDepartment row : rows) {
            Long parentId = row.getParentId() == null ? 0L : row.getParentId();
            if (parentId <= 0 || !byId.containsKey(parentId)) {
                roots.add(row);
            } else {
                children.computeIfAbsent(parentId, key -> new ArrayList<>()).add(row);
            }
        }
        roots.sort(comparator);
        children.values().forEach(list -> list.sort(comparator));
        List<Map<String, Object>> result = new ArrayList<>();
        Set<Long> visited = new HashSet<>();
        for (SysDepartment root : roots) {
            appendRow(result, root, 0, "", children, campusMap, userMap, memberCount, campusFilter, keyword, visited);
        }
        for (SysDepartment row : rows) {
            if (!visited.contains(row.getId())) {
                appendRow(result, row, 0, "", children, campusMap, userMap, memberCount, campusFilter, keyword, visited);
            }
        }
        return result;
    }

    private void appendRow(List<Map<String, Object>> result, SysDepartment dept, int depth, String parentPath,
                           Map<Long, List<SysDepartment>> children, Map<Long, Campus> campusMap,
                           Map<Long, SysUser> userMap, Map<Long, Integer> memberCount, Long campusFilter,
                           String keyword, Set<Long> visited) {
        if (dept == null || dept.getId() == null || !visited.add(dept.getId())) {
            return;
        }
        String path = parentPath.isEmpty() ? dept.getName() : parentPath + " / " + dept.getName();
        Campus campus = dept.getCampusId() == null ? null : campusMap.get(dept.getCampusId());
        SysUser leader = dept.getLeaderId() == null ? null : userMap.get(dept.getLeaderId());
        boolean matchCampus = campusFilter == null || Objects.equals(dept.getCampusId(), campusFilter);
        boolean matchKeyword = keyword == null || keyword.isEmpty()
                || (dept.getName() + " " + (campus == null ? "" : campus.getName())).toLowerCase().contains(keyword);
        if (matchCampus && matchKeyword) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", dept.getId());
            row.put("campusId", dept.getCampusId());
            row.put("campusName", campus == null ? "" : campus.getName());
            row.put("parentId", dept.getParentId() == null ? 0L : dept.getParentId());
            row.put("name", dept.getName());
            row.put("code", dept.getCode() == null ? "" : dept.getCode());
            row.put("leaderId", dept.getLeaderId());
            row.put("leaderName", leader == null ? "" : leader.getName());
            row.put("sortNo", dept.getSortNo() == null ? 0 : dept.getSortNo());
            row.put("status", dept.getStatus() == null ? "ACTIVE" : dept.getStatus());
            row.put("wecomDeptId", dept.getWecomDeptId());
            row.put("source", dept.getSource() == null ? "LOCAL" : dept.getSource());
            row.put("depth", depth);
            row.put("path", path);
            row.put("memberCount", memberCount.getOrDefault(dept.getId(), 0));
            result.add(row);
        }
        for (SysDepartment child : children.getOrDefault(dept.getId(), List.of())) {
            appendRow(result, child, depth + 1, path, children, campusMap, userMap, memberCount,
                    campusFilter, keyword, visited);
        }
    }

    private Map<String, Object> view(SysDepartment dept) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", dept.getId());
        row.put("name", dept.getName());
        row.put("campusId", dept.getCampusId());
        row.put("parentId", dept.getParentId());
        row.put("code", dept.getCode());
        row.put("leaderId", dept.getLeaderId());
        row.put("sortNo", dept.getSortNo());
        row.put("status", dept.getStatus());
        row.put("wecomDeptId", dept.getWecomDeptId());
        row.put("source", dept.getSource());
        return row;
    }

    private String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private Long longValue(Object raw) {
        if (raw == null) {
            return null;
        }
        String value = String.valueOf(raw).trim();
        if (value.isEmpty() || "null".equals(value)) {
            return null;
        }
        try {
            return Long.valueOf(value);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
