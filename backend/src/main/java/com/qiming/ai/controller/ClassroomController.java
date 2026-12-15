package com.qiming.ai.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.Classroom;
import com.qiming.ai.entity.EduClass;
import com.qiming.ai.mapper.ClassroomMapper;
import com.qiming.ai.mapper.EduClassMapper;
import com.qiming.ai.service.CampusService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 教室资源：排课时选教室，并做同时段教室冲突校验
 */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class ClassroomController {

    private final ClassroomMapper classroomMapper;
    private final EduClassMapper classMapper;
    private final ScopeService scopeService;
    private final CampusService campusService;

    @GetMapping("/classrooms")
    public Result<List<Map<String, Object>>> list() {
        List<Classroom> rooms = classroomMapper.selectList(new LambdaQueryWrapper<Classroom>()
                .eq(Classroom::getOrgId, UserContext.orgId())
                .orderByAsc(Classroom::getId));
        Map<Long, Long> usage = new java.util.HashMap<>();
        classMapper.selectList(new LambdaQueryWrapper<EduClass>()
                        .eq(EduClass::getOrgId, UserContext.orgId()).isNotNull(EduClass::getRoomId))
                .forEach(c -> usage.merge(c.getRoomId(), 1L, Long::sum));
        return Result.ok(rooms.stream().map(room -> {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("id", room.getId());
            view.put("name", room.getName());
            view.put("campusId", room.getCampusId());
            view.put("capacity", room.getCapacity());
            view.put("location", room.getLocation());
            view.put("status", room.getStatus());
            view.put("classCount", usage.getOrDefault(room.getId(), 0L));
            return view;
        }).toList());
    }

    public record SaveRequest(String name, Integer capacity, String location, String status, Long campusId) {
    }

    @PostMapping("/classrooms")
    public Result<Map<String, Object>> create(@RequestBody SaveRequest request) {
        requireManager();
        String name = request.name() == null ? "" : request.name().trim();
        if (name.isEmpty()) {
            throw new BizException("请填写教室名称");
        }
        ensureNameFree(name, null);
        Classroom room = new Classroom();
        room.setOrgId(UserContext.orgId());
        room.setName(name);
        room.setCapacity(request.capacity() == null ? 0 : Math.max(0, request.capacity()));
        room.setLocation(request.location());
        room.setStatus(request.status() == null || request.status().isBlank() ? "ACTIVE" : request.status());
        // 教室归属当前校区：1对1 跨校区调度时按校区筛可选教室
        room.setCampusId(request.campusId() != null ? request.campusId() : campusService.currentCampusId());
        room.setCreatedAt(LocalDateTime.now());
        classroomMapper.insert(room);
        return Result.ok(Map.of("id", room.getId()));
    }

    @PutMapping("/classrooms/{id}")
    public Result<Map<String, Object>> update(@PathVariable Long id, @RequestBody SaveRequest request) {
        requireManager();
        Classroom room = requireRoom(id);
        if (request.name() != null && !request.name().isBlank()) {
            ensureNameFree(request.name().trim(), id);
            room.setName(request.name().trim());
        }
        if (request.capacity() != null) {
            room.setCapacity(Math.max(0, request.capacity()));
        }
        if (request.location() != null) {
            room.setLocation(request.location());
        }
        if (request.status() != null && !request.status().isBlank()) {
            room.setStatus(request.status());
        }
        if (request.campusId() != null) {
            room.setCampusId(request.campusId());
        }
        classroomMapper.updateById(room);
        return Result.ok(Map.of("id", room.getId()));
    }

    @DeleteMapping("/classrooms/{id}")
    public Result<Map<String, Object>> delete(@PathVariable Long id) {
        requireManager();
        requireRoom(id);
        long used = classMapper.selectCount(new LambdaQueryWrapper<EduClass>()
                .eq(EduClass::getOrgId, UserContext.orgId()).eq(EduClass::getRoomId, id));
        if (used > 0) {
            throw new BizException("该教室已被 " + used + " 个班级设为固定教室，请先调整班级教室");
        }
        classroomMapper.deleteById(id);
        return Result.ok(Map.of("deleted", id));
    }

    private Classroom requireRoom(Long id) {
        Classroom room = classroomMapper.selectById(id);
        if (room == null || !Objects.equals(room.getOrgId(), UserContext.orgId())) {
            throw new BizException("教室不存在");
        }
        return room;
    }

    private void ensureNameFree(String name, Long excludeId) {
        Classroom exists = classroomMapper.selectOne(new LambdaQueryWrapper<Classroom>()
                .eq(Classroom::getOrgId, UserContext.orgId())
                .eq(Classroom::getName, name).last("limit 1"));
        if (exists != null && !Objects.equals(exists.getId(), excludeId)) {
            throw new BizException("已存在同名教室：" + name);
        }
    }

    private void requireManager() {
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin()) {
            throw new BizException(403, "仅校长或平台管理员可维护教室");
        }
    }
}
