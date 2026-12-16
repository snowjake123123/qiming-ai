package com.qiming.ai.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.CampusContext;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.RequireAction;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.service.ActionPermissionService;
import com.qiming.ai.entity.Campus;
import com.qiming.ai.entity.EduClass;
import com.qiming.ai.entity.Lead;
import com.qiming.ai.entity.Student;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.CampusMapper;
import com.qiming.ai.mapper.EduClassMapper;
import com.qiming.ai.mapper.LeadMapper;
import com.qiming.ai.mapper.StudentMapper;
import com.qiming.ai.mapper.SysUserMapper;
import com.qiming.ai.service.CampusService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 多校区：校区列表、切换（通过请求头 X-Campus-Id 生效）、增删改与停用
 */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class CampusController {

    private final CampusMapper campusMapper;
    private final CampusService campusService;
    private final StudentMapper studentMapper;
    private final EduClassMapper classMapper;
    private final LeadMapper leadMapper;
    private final SysUserMapper userMapper;
    private final ScopeService scopeService;
    private final ActionPermissionService actionPermissionService;

    public record SaveRequest(String name, String address, String phone, Long principalId, String status, Integer sortNo) {
    }

    @GetMapping("/campuses")
    public Result<Map<String, Object>> list() {
        Long orgId = UserContext.orgId();
        List<Campus> campuses = campusService.list(orgId);
        Map<Long, SysUser> users = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getOrgId, orgId)).stream()
                .collect(Collectors.toMap(SysUser::getId, Function.identity()));
        List<Map<String, Object>> items = campuses.stream().map(campus -> {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("id", campus.getId());
            view.put("name", campus.getName());
            view.put("address", campus.getAddress());
            view.put("phone", campus.getPhone());
            view.put("principalId", campus.getPrincipalId());
            SysUser principal = users.get(campus.getPrincipalId());
            view.put("principalName", principal == null ? "" : principal.getName());
            view.put("status", campus.getStatus() == null ? "ACTIVE" : campus.getStatus());
            view.put("sortNo", campus.getSortNo());
            view.put("createdAt", campus.getCreatedAt());
            view.put("studentCount", studentMapper.selectCount(new LambdaQueryWrapper<Student>()
                    .eq(Student::getOrgId, orgId).eq(Student::getCampusId, campus.getId())));
            view.put("classCount", classMapper.selectCount(new LambdaQueryWrapper<EduClass>()
                    .eq(EduClass::getOrgId, orgId).eq(EduClass::getCampusId, campus.getId())));
            view.put("leadCount", leadMapper.selectCount(new LambdaQueryWrapper<Lead>()
                    .eq(Lead::getOrgId, orgId).eq(Lead::getCampusId, campus.getId())
                    .eq(Lead::getDeleted, 0)));
            return view;
        }).toList();

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", items);
        result.put("current", CampusContext.get());
        result.put("defaultId", campusService.defaultCampusId(orgId));
        result.put("switcher", scopeService.isBoss() || scopeService.isPlatformAdmin());
        return Result.ok(result);
    }

    @RequireAction("campus.edit")
    @PostMapping("/campuses")
    public Result<Map<String, Object>> create(@RequestBody SaveRequest request) {
        requireManager();
        if (request.name() == null || request.name().isBlank()) {
            throw new BizException("请填写校区名称");
        }
        // 建档地址必填：合同、上课提醒、家长导航都依赖校区地址，缺失会导致对外文书不完整
        if (request.address() == null || request.address().isBlank()) {
            throw new BizException("请填写校区地址");
        }
        Long orgId = UserContext.orgId();
        String name = request.name().trim();
        long exists = campusMapper.selectCount(new LambdaQueryWrapper<Campus>()
                .eq(Campus::getOrgId, orgId).eq(Campus::getName, name));
        if (exists > 0) {
            throw new BizException("校区名称已存在：" + name);
        }
        Campus campus = new Campus();
        campus.setOrgId(orgId);
        campus.setName(name);
        campus.setAddress(request.address());
        campus.setPhone(request.phone());
        campus.setPrincipalId(checkPrincipal(request.principalId()));
        campus.setStatus("ACTIVE");
        campus.setSortNo(request.sortNo() == null ? nextSort(orgId) : request.sortNo());
        campus.setCreatedAt(LocalDateTime.now());
        campusMapper.insert(campus);
        return Result.ok(Map.of("id", campus.getId()));
    }

    @RequireAction("campus.edit")
    @PutMapping("/campuses/{id}")
    public Result<Map<String, Object>> update(@PathVariable Long id, @RequestBody SaveRequest request) {
        requireManager();
        Campus campus = campusService.require(UserContext.orgId(), id);
        if (request.name() != null && !request.name().isBlank()) {
            String name = request.name().trim();
            long exists = campusMapper.selectCount(new LambdaQueryWrapper<Campus>()
                    .eq(Campus::getOrgId, UserContext.orgId())
                    .eq(Campus::getName, name)
                    .ne(Campus::getId, id));
            if (exists > 0) {
                throw new BizException("校区名称已存在：" + name);
            }
            campus.setName(name);
        }
        if (request.address() != null) {
            if (request.address().isBlank()) {
                throw new BizException("请填写校区地址");
            }
            campus.setAddress(request.address().trim());
        }
        if (request.phone() != null) campus.setPhone(request.phone());
        if (request.principalId() != null) campus.setPrincipalId(checkPrincipal(request.principalId()));
        if (request.status() != null && !request.status().isBlank()) {
            String status = request.status().trim().toUpperCase();
            if (!List.of("ACTIVE", "DISABLED").contains(status)) {
                throw new BizException("校区状态不合法");
            }
            campus.setStatus(status);
        }
        if (request.sortNo() != null) campus.setSortNo(request.sortNo());
        campusMapper.updateById(campus);
        return Result.ok(Map.of("id", campus.getId()));
    }

    /**
     * 删除校区：已经有学员 / 班级 / 线索的校区只能停用，避免业务数据失去归属
     */
    @RequireAction("campus.edit")
    @DeleteMapping("/campuses/{id}")
    public Result<Map<String, Object>> delete(@PathVariable Long id) {
        requireManager();
        Long orgId = UserContext.orgId();
        Campus campus = campusService.require(orgId, id);
        long students = studentMapper.selectCount(new LambdaQueryWrapper<Student>()
                .eq(Student::getOrgId, orgId).eq(Student::getCampusId, id));
        long classes = classMapper.selectCount(new LambdaQueryWrapper<EduClass>()
                .eq(EduClass::getOrgId, orgId).eq(EduClass::getCampusId, id));
        long leads = leadMapper.selectCount(new LambdaQueryWrapper<Lead>()
                .eq(Lead::getOrgId, orgId).eq(Lead::getCampusId, id));
        if (students + classes + leads > 0) {
            throw new BizException("该校区下还有 " + students + " 名学员、" + classes + " 个班级、"
                    + leads + " 条线索，请先转移数据或改为停用");
        }
        long total = campusMapper.selectCount(new LambdaQueryWrapper<Campus>().eq(Campus::getOrgId, orgId));
        if (total <= 1) {
            throw new BizException("至少保留一个校区");
        }
        if ("ACTIVE".equals(campus.getStatus()) && Objects.equals(campusService.defaultCampusId(orgId), id)) {
            throw new BizException("默认校区不能直接删除，请先把其他校区设为默认");
        }
        campusMapper.deleteById(id);
        return Result.ok(Map.of("deleted", true));
    }

    private int nextSort(Long orgId) {
        List<Campus> campuses = campusService.list(orgId);
        return campuses.stream().mapToInt(c -> c.getSortNo() == null ? 0 : c.getSortNo()).max().orElse(0) + 1;
    }

    private Long checkPrincipal(Long principalId) {
        if (principalId == null) {
            return null;
        }
        SysUser user = userMapper.selectById(principalId);
        if (user == null || !Objects.equals(user.getOrgId(), UserContext.orgId())) {
            throw new BizException("负责人账号不存在");
        }
        return principalId;
    }

    private void requireManager() {
        if (actionPermissionService.passThroughLegacy()) {
            return;
        }
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin()) {
            throw actionPermissionService.legacyDenied("维护校区");
        }
    }
}
