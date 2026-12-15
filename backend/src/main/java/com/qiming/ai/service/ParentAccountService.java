package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.auth.PasswordUtil;
import com.qiming.ai.entity.Student;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.SysUserMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 家长账号：账号即家长手机号，登录后只绑定自己孩子
 */
@Service
@RequiredArgsConstructor
public class ParentAccountService {

    private final SysUserMapper userMapper;

    public SysUser find(Long orgId, Long studentId) {
        if (orgId == null || studentId == null) {
            return null;
        }
        return userMapper.selectOne(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getOrgId, orgId)
                .eq(SysUser::getRole, "PARENT")
                .eq(SysUser::getStudentId, studentId)
                .last("limit 1"));
    }

    /**
     * 同一手机号只保留一个家长账号：第二个孩子建档时复用已有账号，
     * 家长通过「切换孩子」查看不同学员，不再生成 phone_2 这类重复账号
     */
    private SysUser findByPhone(Long orgId, String phone) {
        if (orgId == null || phone == null || phone.isBlank()) {
            return null;
        }
        return userMapper.selectOne(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getOrgId, orgId)
                .eq(SysUser::getRole, "PARENT")
                .eq(SysUser::getPhone, phone.trim())
                .orderByAsc(SysUser::getId)
                .last("limit 1"));
    }

    /**
     * 学员建档 / 导入时自动开通家长账号；家长手机号变更时同步账号
     */
    public Map<String, Object> ensure(Student student) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("created", false);
        if (student == null || student.getParentPhone() == null || student.getParentPhone().isBlank()) {
            return result;
        }
        String phone = student.getParentPhone().trim();
        SysUser user = find(student.getOrgId(), student.getId());
        if (user == null) {
            user = findByPhone(student.getOrgId(), phone);
        }
        if (user != null) {
            boolean changed = false;
            if (!phone.equals(user.getPhone())) {
                user.setPhone(phone);
                changed = true;
            }
            if (!phone.equals(user.getUsername()) && usernameAvailable(phone, user.getId())) {
                user.setUsername(phone);
                user.setPassword(PasswordUtil.encode(defaultPassword(phone), phone + "-salt"));
                changed = true;
            }
            String name = parentName(student);
            if (!name.equals(user.getName())) {
                user.setName(name);
                changed = true;
            }
            if (changed) {
                userMapper.updateById(user);
            }
            result.put("username", user.getUsername());
            result.put("initialPassword", null);
            result.put("status", user.getStatus());
            return result;
        }

        SysUser created = new SysUser();
        created.setOrgId(student.getOrgId());
        created.setStudentId(student.getId());
        created.setName(parentName(student));
        created.setUsername(nextUsername(phone, student.getOrgId(), student.getId()));
        created.setPassword(PasswordUtil.encode(defaultPassword(phone), created.getUsername() + "-salt"));
        created.setRole("PARENT");
        created.setPhone(phone);
        created.setTitle("家长");
        created.setStatus("ACTIVE");
        created.setCreatedAt(LocalDateTime.now());
        userMapper.insert(created);

        result.put("created", true);
        result.put("username", created.getUsername());
        result.put("initialPassword", defaultPassword(phone));
        result.put("status", created.getStatus());
        return result;
    }

    /**
     * 后台手动开通 / 重置家长密码
     */
    public Map<String, Object> reset(Student student) {
        Map<String, Object> result = ensure(student);
        SysUser user = find(student.getOrgId(), student.getId());
        if (user == null) {
            return result;
        }
        String password = defaultPassword(student.getParentPhone());
        user.setPassword(PasswordUtil.encode(password, user.getUsername() + "-salt"));
        user.setStatus("ACTIVE");
        userMapper.updateById(user);
        result.put("username", user.getUsername());
        result.put("initialPassword", password);
        result.put("status", user.getStatus());
        return result;
    }

    public Map<String, Object> view(Long orgId, Long studentId) {
        SysUser user = find(orgId, studentId);
        if (user == null) {
            return null;
        }
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("username", user.getUsername());
        view.put("status", user.getStatus());
        view.put("phone", user.getPhone());
        view.put("createdAt", user.getCreatedAt());
        return view;
    }

    public Map<Long, Map<String, Object>> views(Long orgId, List<Student> students) {
        Map<Long, Map<String, Object>> result = new LinkedHashMap<>();
        if (students == null || students.isEmpty()) {
            return result;
        }
        List<SysUser> users = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getOrgId, orgId)
                .eq(SysUser::getRole, "PARENT")
                .isNotNull(SysUser::getStudentId));
        for (SysUser user : users) {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("username", user.getUsername());
            view.put("status", user.getStatus());
            view.put("phone", user.getPhone());
            view.put("createdAt", user.getCreatedAt());
            result.put(user.getStudentId(), view);
        }
        return result;
    }

    private String parentName(Student student) {
        if (student.getParentName() != null && !student.getParentName().isBlank()) {
            return student.getParentName().trim();
        }
        return (student.getName() == null ? "学员" : student.getName()) + "家长";
    }

    private String defaultPassword(String phone) {
        if (phone == null) {
            return "123456";
        }
        String digits = phone.replaceAll("\\D", "");
        return digits.length() >= 6 ? digits.substring(digits.length() - 6) : "123456";
    }

    private String nextUsername(String phone, Long orgId, Long studentId) {
        String base = phone;
        if (usernameAvailable(base, null)) {
            return base;
        }
        if (usernameAvailable(base + "_" + orgId, null)) {
            return base + "_" + orgId;
        }
        return base + "_" + orgId + "_" + studentId;
    }

    private boolean usernameAvailable(String username, Long excludeUserId) {
        SysUser exists = userMapper.selectOne(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getUsername, username).last("limit 1"));
        return exists == null || (excludeUserId != null && Objects.equals(exists.getId(), excludeUserId));
    }
}
