package com.qiming.ai.config;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.auth.PasswordUtil;
import com.qiming.ai.entity.Org;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.OrgMapper;
import com.qiming.ai.mapper.SysUserMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/**
 * 启动时补齐平台管理员账号（用户名固定 admin，初始密码默认 123456）。
 *
 * <p>按用户名而不是「是否已有 PLATFORM_ADMIN」判断：线上可能已存在其他平台账号，
 * 旧逻辑一旦命中有平台角色就跳过，导致登录页展示的 admin 始终不存在、平台侧无法进入。
 * 已存在的 admin 不会被静默改密；如需重置，设置
 * {@code qiming.platform-admin.reset-password=true} 后重启一次即可。</p>
 */
@Slf4j
@Component
@Order(100)
@RequiredArgsConstructor
public class PlatformAdminInitializer implements ApplicationRunner {

    private final SysUserMapper userMapper;
    private final OrgMapper orgMapper;

    /** 初始化密码：与登录页「初始密码 123456」保持一致，可用环境变量覆盖 */
    @Value("${qiming.platform-admin.password:123456}")
    private String defaultPassword;

    /** 显式重置已有 admin 的密码（默认关闭，避免每次启动改掉线上密码） */
    @Value("${qiming.platform-admin.reset-password:false}")
    private boolean resetPassword;

    @Override
    public void run(ApplicationArguments args) {
        SysUser admin = userMapper.selectOne(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getUsername, "admin")
                .last("limit 1"));
        if (admin != null) {
            if (!"PLATFORM_ADMIN".equals(admin.getRole())) {
                log.warn("username admin exists but role is {}, skip platform admin bootstrap", admin.getRole());
                return;
            }
            // 历史默认密码 admin888 与登录页「初始密码 123456」不一致：仅迁移仍在使用旧默认值的账号
            boolean legacyDefault = PasswordUtil.matches("admin888", admin.getPassword());
            if (legacyDefault || resetPassword) {
                admin.setPassword(PasswordUtil.encode(defaultPassword, "admin-salt"));
                userMapper.updateById(admin);
                log.warn("platform admin password updated to configured default"
                        + (legacyDefault ? " (migrated from legacy admin888)" : " by reset flag"));
            }
            return;
        }
        Org org = orgMapper.selectList(new LambdaQueryWrapper<Org>().orderByAsc(Org::getId).last("limit 1"))
                .stream().findFirst().orElse(null);
        if (org == null) {
            org = new Org();
            org.setName("默认企业");
            org.setCode("DEFAULT");
            org.setStatus("ACTIVE");
            org.setCreatedAt(LocalDateTime.now());
            orgMapper.insert(org);
        }
        SysUser created = new SysUser();
        created.setOrgId(org.getId());
        created.setName("平台管理员");
        created.setUsername("admin");
        created.setPassword(PasswordUtil.encode(defaultPassword, "admin-salt"));
        created.setRole("PLATFORM_ADMIN");
        created.setTitle("平台管理员");
        created.setStatus("ACTIVE");
        created.setCreatedAt(LocalDateTime.now());
        userMapper.insert(created);
        log.info("platform admin created: admin / {}", defaultPassword);
    }
}
