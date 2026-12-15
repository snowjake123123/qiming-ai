package com.qiming.ai.config;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.auth.PasswordUtil;
import com.qiming.ai.entity.Org;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.OrgMapper;
import com.qiming.ai.mapper.SysUserMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/**
 * 首次启动创建平台管理员，用于新建企业与分配账号
 */
@Slf4j
@Component
@Order(2)
@RequiredArgsConstructor
public class PlatformAdminInitializer implements ApplicationRunner {

    private final SysUserMapper userMapper;
    private final OrgMapper orgMapper;

    @Override
    public void run(ApplicationArguments args) {
        long exists = userMapper.selectCount(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getRole, "PLATFORM_ADMIN"));
        if (exists > 0) {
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
        SysUser admin = new SysUser();
        admin.setOrgId(org.getId());
        admin.setName("平台管理员");
        admin.setUsername("admin");
        admin.setPassword(PasswordUtil.encode("admin888", "admin-salt"));
        admin.setRole("PLATFORM_ADMIN");
        admin.setTitle("平台管理员");
        admin.setStatus("ACTIVE");
        admin.setCreatedAt(LocalDateTime.now());
        userMapper.insert(admin);
        log.info("platform admin created: admin / admin888");
    }
}
