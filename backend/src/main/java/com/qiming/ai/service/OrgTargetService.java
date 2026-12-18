package com.qiming.ai.service;

import com.qiming.ai.common.BizException;
import com.qiming.ai.common.LoginUser;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.Org;
import com.qiming.ai.mapper.OrgMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Objects;

/**
 * 积分与套餐的目标企业解析：平台管理员显式指定企业，校长只能读写本企业。
 * 企业是否真实存在统一在这里校验，避免各接口各自拼 orgId 造成跨企业读写。
 */
@Service
@RequiredArgsConstructor
public class OrgTargetService {

    private final OrgMapper orgMapper;

    /**
     * 读：平台管理员按请求指定的企业读取；校长只能读本企业，传入其他企业直接 403。
     * 未显式指定时回落到登录企业（侧栏等公共读取接口仍可正常使用）。
     */
    public Org resolveReadable(Long requestedOrgId) {
        LoginUser user = UserContext.get();
        if ("PLATFORM_ADMIN".equals(user.role())) {
            return requireOrg(requestedOrgId == null ? user.orgId() : requestedOrgId);
        }
        if (requestedOrgId != null && !Objects.equals(requestedOrgId, user.orgId())) {
            throw new BizException(403, "无权查看其他企业的积分与套餐");
        }
        return requireOrg(user.orgId());
    }

    /**
     * 写：仅平台管理员可调整，且必须显式指定目标企业；校长只读，调用调整接口一律 403。
     */
    public Org resolveWritable(Long requestedOrgId) {
        LoginUser user = UserContext.get();
        if (!"PLATFORM_ADMIN".equals(user.role())) {
            throw new BizException(403, "仅平台管理员可调整积分与套餐，校长仅可查看本机构数据");
        }
        if (requestedOrgId == null) {
            throw new BizException(4001, "请先选择企业，再调整该企业的积分与套餐");
        }
        return requireOrg(requestedOrgId);
    }

    public Org requireOrg(Long orgId) {
        Org org = orgId == null ? null : orgMapper.selectById(orgId);
        if (org == null) {
            throw new BizException(404, "企业不存在，请重新选择");
        }
        return org;
    }
}
