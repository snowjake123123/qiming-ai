package com.qiming.ai.config;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.auth.JwtUtil;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.CampusContext;
import com.qiming.ai.common.LoginUser;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.Campus;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.CampusMapper;
import com.qiming.ai.mapper.OrgMapper;
import com.qiming.ai.mapper.SysUserMapper;
import com.qiming.ai.service.TvShareService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.Objects;

@Component
@RequiredArgsConstructor
public class AuthInterceptor implements HandlerInterceptor {

    private final JwtUtil jwtUtil;
    private final OrgMapper orgMapper;
    private final SysUserMapper userMapper;
    private final CampusMapper campusMapper;
    private final TvShareService tvShareService;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        try {
            return doPreHandle(request, response, handler);
        } catch (RuntimeException e) {
            // preHandle 抛异常时 Spring 不会回调 afterCompletion，ThreadLocal 必须在这里清掉，
            // 否则线程复用会把上一个请求的用户 / 校区带到下一个请求
            UserContext.clear();
            CampusContext.clear();
            throw e;
        }
    }

    private boolean doPreHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        // 仅精确放行 GET /api/tv/overview?token=机构投屏码；其它路径、方法和无 token 请求仍走登录校验。
        // 投屏码固定为 32 位 hex；JWT 仍走原解析逻辑。前端投屏模式会移除 Authorization，确保按只读身份请求。
        String queryToken = request.getParameter("token");
        if (isTvShareOverview(request)
                && queryToken != null && !queryToken.isBlank() && !isJwtLike(queryToken)) {
            var orgId = tvShareService.resolveOrgId(queryToken);
            if (orgId.isEmpty()) {
                throw new BizException(401, "投屏链接已失效，请重新获取");
            }
            UserContext.set(new LoginUser(0L, orgId.get(), "大屏投屏", TvShareService.ROLE_TV_SHARE));
            CampusContext.set(null);
            request.setAttribute("qm_tv_share", Boolean.TRUE);
            return true;
        }
        String token = bearerToken(request);
        if (token == null || token.isBlank()) {
            // <img> / <video> 等标签发起的 GET 请求带不了 Authorization 头（课件封面、页图），
            // 允许这类只读请求把登录 token 放在 query 上；写接口不接受 query token，避免 token 外泄后被复用
            if ("GET".equalsIgnoreCase(request.getMethod())) {
                token = request.getParameter("token");
            }
        }
        if (token == null || token.isBlank()) {
            throw new BizException(401, "未登录或登录已过期");
        }
        try {
            JwtUtil.ParsedToken parsed = jwtUtil.parseWithVersion(token);
            LoginUser user = parsed.user();
            String orgHeader = request.getHeader("X-Org-Id");
            if (orgHeader != null && !orgHeader.isBlank() && "PLATFORM_ADMIN".equals(user.role())) {
                try {
                    Long target = Long.valueOf(orgHeader.trim());
                    if (orgMapper.selectById(target) != null) {
                        user = new LoginUser(user.id(), target, user.name(), user.role());
                    }
                } catch (NumberFormatException ignored) {
                    // 企业编号非法时保持登录时的企业
                }
            }
            UserContext.set(user);
            // 离职交接后账号被停用：已登录的 token 也不能继续访问数据
            SysUser self = userMapper.selectById(user.id());
            if (self == null || "DISABLED".equalsIgnoreCase(self.getStatus())) {
                UserContext.clear();
                throw new BizException(401, "账号已停用或已离职，请联系企业管理员");
            }
            int currentVersion = self.getTokenVersion() == null ? 0 : self.getTokenVersion();
            if (currentVersion != parsed.tokenVersion()) {
                UserContext.clear();
                throw new BizException(401, "登录状态已失效，请重新登录");
            }
            CampusContext.set(resolveCampus(user, self, request));
            return true;
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(401, "登录状态无效，请重新登录");
        }
    }

    private String bearerToken(HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        return header != null && header.startsWith("Bearer ") ? header.substring(7) : null;
    }

    /** 精确匹配大屏概览；context-path 已由容器剥离，兼容是否带尾斜杠两种部署 */
    private boolean isTvShareOverview(HttpServletRequest request) {
        String path = request.getRequestURI();
        String context = request.getContextPath();
        if (context != null && !context.isEmpty() && path.startsWith(context)) {
            path = path.substring(context.length());
        }
        return "GET".equalsIgnoreCase(request.getMethod())
                && ("/api/tv/overview".equals(path) || "/api/tv/overview/".equals(path));
    }

    /** 登录 JWT 固定为三段；32 位投屏码不具备该结构，避免误查机构设置表 */
    private boolean isJwtLike(String token) {
        return token.chars().filter(ch -> ch == '.').count() == 2;
    }

    /**
     * 当前生效校区：
     * - 总部校长 / 平台管理员默认看全企业，可用请求头 X-Campus-Id 切到单个校区；
     * - 校区校长（非总部的校长账号）锁定自己的校区，避免越权看到其他校区数据；
     * - 其他角色锁定员工档案上的校区。
     */
    private Long resolveCampus(LoginUser user, SysUser self, HttpServletRequest request) {
        if ("BOSS".equals(user.role())) {
            Long own = self == null ? null : self.getCampusId();
            if (own != null && !isHeadquarters(user.orgId(), own)) {
                return own;
            }
        }
        boolean manager = "BOSS".equals(user.role()) || "PLATFORM_ADMIN".equals(user.role());
        if (!manager) {
            return self == null ? null : self.getCampusId();
        }
        String header = request.getHeader("X-Campus-Id");
        if (header == null || header.isBlank()) {
            return null;
        }
        try {
            Long campusId = Long.valueOf(header.trim());
            Campus campus = campusMapper.selectById(campusId);
            if (campus != null && Objects.equals(campus.getOrgId(), user.orgId())) {
                return campusId;
            }
        } catch (NumberFormatException ignored) {
            // 校区编号非法时按全企业处理
        }
        return null;
    }

    /**
     * 总部校长才能看全企业；判断依据是机构里排序最靠前的校区（机构默认校区即总部）
     */
    private boolean isHeadquarters(Long orgId, Long campusId) {
        Campus campus = campusMapper.selectById(campusId);
        if (campus == null) {
            return true;
        }
        if ("总部".equals(campus.getName())) {
            return true;
        }
        Campus first = campusMapper.selectOne(new LambdaQueryWrapper<Campus>()
                .eq(Campus::getOrgId, orgId)
                .orderByAsc(Campus::getSortNo)
                .orderByAsc(Campus::getId)
                .last("limit 1"));
        return first != null && Objects.equals(first.getId(), campusId);
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                                Object handler, Exception ex) {
        UserContext.clear();
        CampusContext.clear();
    }
}
