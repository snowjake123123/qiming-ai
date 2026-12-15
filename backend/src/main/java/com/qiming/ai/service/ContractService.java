package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.EduContract;
import com.qiming.ai.entity.EduOrder;
import com.qiming.ai.entity.Org;
import com.qiming.ai.entity.Student;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.EduContractMapper;
import com.qiming.ai.mapper.EduOrderMapper;
import com.qiming.ai.mapper.OrgMapper;
import com.qiming.ai.mapper.StudentMapper;
import com.qiming.ai.mapper.SysUserMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * P0-4 电子合同：按订单生成 HTML 合同（模板可在 org_setting.contract_template 里改），
 * 家长在线签署后记录签署人、时间与 IP；已签署的合同不能重复签署。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ContractService {

    /** 合同模板：org_setting 的 key，值为 HTML，支持占位符 */
    public static final String KEY_CONTRACT_TEMPLATE = "contract_template";

    public static final String STATUS_UNSIGNED = "UNSIGNED";
    public static final String STATUS_SIGNED = "SIGNED";
    public static final String STATUS_VOID = "VOID";

    /** 机构没配模板时用这份默认合同，保证开箱可用 */
    private static final String DEFAULT_TEMPLATE = "<div class=\"contract\">"
            + "<h2 style=\"text-align:center\">=== 培训机构服务合同 ===</h2>"
            + "<p><b>甲方（机构）：</b>{{机构}}</p>"
            + "<p><b>乙方（家长）：</b>{{家长姓名}}</p>"
            + "<p><b>学员姓名：</b>{{学生姓名}}</p>"
            + "<p><b>课程名称：</b>{{课程}}</p>"
            + "<p><b>课时数量：</b>{{课时}} 课时</p>"
            + "<p><b>合同金额：</b>{{金额}} 元</p>"
            + "<h3>一、服务内容</h3>"
            + "<p>甲方按本合同约定为乙方指定的学员提供 {{课程}} 培训服务，共计 {{课时}} 课时，"
            + "课时有效期自首次上课起计算，具体上课时间以校区课表为准。</p>"
            + "<h3>二、费用与结算</h3>"
            + "<p>本合同课程费用合计 {{金额}} 元，乙方通过微信、支付宝或线下方式支付至甲方指定账户，"
            + "甲方在收到款项后发放课时。</p>"
            + "<h3>三、退费与转课</h3>"
            + "<p>乙方因故需要退费的，按已消课时与课时单价核算后办理，已消课时不予退还；"
            + "课时有效期内可申请转课一次，转课需经甲方书面同意。</p>"
            + "<h3>四、其他约定</h3>"
            + "<p>本合同自乙方在线签署之日起生效，双方各执一份，电子签署与纸质签署具有同等效力。</p>"
            + "<p style=\"margin-top:24px\">甲方签章：{{机构}}　　乙方签名：{{家长姓名}}</p>"
            + "<p>签署日期：{{签署日期}}</p>"
            + "</div>";

    private final EduContractMapper contractMapper;
    private final EduOrderMapper orderMapper;
    private final StudentMapper studentMapper;
    private final OrgMapper orgMapper;
    private final SysUserMapper userMapper;
    private final SettingService settingService;
    private final ScopeService scopeService;

    /**
     * 生成合同：同一订单已签的合同不能再生成，未签的直接按最新模板与订单信息刷新
     */
    @Transactional
    public Map<String, Object> generate(Long orderId) {
        EduOrder order = requireOrder(orderId);
        EduContract signed = contractMapper.selectOne(new LambdaQueryWrapper<EduContract>()
                .eq(EduContract::getOrgId, UserContext.orgId())
                .eq(EduContract::getOrderId, order.getId())
                .eq(EduContract::getStatus, STATUS_SIGNED)
                .last("limit 1"));
        if (signed != null) {
            throw new BizException("该订单的合同家长已签署，不能重新生成；如需变更请联系校区作废后重签");
        }
        Student student = order.getStudentId() == null ? null : studentMapper.selectById(order.getStudentId());
        Org org = orgMapper.selectById(UserContext.orgId());
        String studentName = student == null ? "学员" : defaultIfBlank(student.getName(), "学员");
        String parentName = student == null ? "家长" : defaultIfBlank(student.getParentName(), "家长");
        String courseName = defaultIfBlank(order.getCourseName(), "课程");
        // 合同金额取订单应收净额（原价 - 优惠），与收费单口径一致
        BigDecimal net = EnrollmentService.nz(order.getAmount()).subtract(EnrollmentService.nz(order.getDiscount()));
        String amount = net.setScale(2, RoundingMode.HALF_UP).toPlainString();
        String lessons = String.valueOf(EnrollmentService.nz(order.getLessons()));
        String orgName = org == null ? "启明教育" : defaultIfBlank(org.getName(), "启明教育");
        String html = render(template(UserContext.orgId()), Map.of(
                "学生姓名", escape(studentName),
                "家长姓名", escape(parentName),
                "课程", escape(courseName),
                "金额", escape(amount),
                "课时", escape(lessons),
                "机构", escape(orgName),
                "签署日期", LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd"))));
        String title = orgName + " · " + studentName + " 培训服务合同";

        EduContract contract = contractMapper.selectOne(new LambdaQueryWrapper<EduContract>()
                .eq(EduContract::getOrgId, UserContext.orgId())
                .eq(EduContract::getOrderId, order.getId())
                .orderByDesc(EduContract::getId)
                .last("limit 1"));
        if (contract == null) {
            contract = new EduContract();
            contract.setOrgId(UserContext.orgId());
            contract.setOrderId(order.getId());
            contract.setStudentId(order.getStudentId());
            contract.setTitle(title);
            contract.setContentHtml(html);
            contract.setStatus(STATUS_UNSIGNED);
            contract.setCreatedAt(LocalDateTime.now());
            contract.setUpdatedAt(LocalDateTime.now());
            contractMapper.insert(contract);
        } else {
            contract.setTitle(title);
            contract.setContentHtml(html);
            contract.setStatus(STATUS_UNSIGNED);
            contract.setUpdatedAt(LocalDateTime.now());
            contractMapper.updateById(contract);
        }
        return detail(contract.getId());
    }

    /**
     * 作废合同：待签署 / 已签署都允许作废并留状态，作废后可重新生成新合同
     */
    @Transactional
    public Map<String, Object> voidContract(Long id) {
        EduContract contract = requireContract(id);
        if (STATUS_VOID.equals(contract.getStatus())) {
            return view(contract, true);
        }
        int rows = contractMapper.update(null, new LambdaUpdateWrapper<EduContract>()
                .eq(EduContract::getId, contract.getId())
                .eq(EduContract::getOrgId, UserContext.orgId())
                .ne(EduContract::getStatus, STATUS_VOID)
                .set(EduContract::getStatus, STATUS_VOID)
                .set(EduContract::getUpdatedAt, LocalDateTime.now()));
        if (rows == 0) {
            throw new BizException("合同状态已变化，请刷新后重试");
        }
        return view(contractMapper.selectById(contract.getId()), true);
    }

    /**
     * 订单整单退费：该订单下未作废的合同统一作废
     */
    @Transactional
    public int voidByOrder(Long orgId, Long orderId) {
        if (orgId == null || orderId == null) {
            return 0;
        }
        return contractMapper.update(null, new LambdaUpdateWrapper<EduContract>()
                .eq(EduContract::getOrgId, orgId)
                .eq(EduContract::getOrderId, orderId)
                .ne(EduContract::getStatus, STATUS_VOID)
                .set(EduContract::getStatus, STATUS_VOID)
                .set(EduContract::getUpdatedAt, LocalDateTime.now()));
    }

    /**
     * 订单下的合同列表：PC 订单详情与家长端共用
     */
    public List<Map<String, Object>> listByOrder(Long orderId) {
        if (orderId == null) {
            return List.of();
        }
        EduOrder order = orderMapper.selectById(orderId);
        if (order == null || !Objects.equals(order.getOrgId(), UserContext.orgId())) {
            return List.of();
        }
        requireStudentAccess(order.getStudentId());
        List<EduContract> contracts = contractMapper.selectList(new LambdaQueryWrapper<EduContract>()
                .eq(EduContract::getOrgId, UserContext.orgId())
                .eq(EduContract::getOrderId, orderId)
                .orderByDesc(EduContract::getId));
        List<Map<String, Object>> items = new ArrayList<>();
        contracts.forEach(contract -> items.add(view(contract, false)));
        return items;
    }

    /**
     * 家长端：只看自己孩子的合同
     */
    public List<Map<String, Object>> parentContracts() {
        Long studentId = parentStudentId();
        List<EduContract> contracts = contractMapper.selectList(new LambdaQueryWrapper<EduContract>()
                .eq(EduContract::getOrgId, UserContext.orgId())
                .eq(EduContract::getStudentId, studentId)
                .orderByDesc(EduContract::getId)
                .last("limit 50"));
        List<Map<String, Object>> items = new ArrayList<>();
        contracts.forEach(contract -> items.add(view(contract, false)));
        return items;
    }

    /**
     * 合同详情：带 contentHtml，前端直接内嵌展示或另存 PDF
     */
    public Map<String, Object> detail(Long id) {
        EduContract contract = requireContract(id);
        return view(contract, true);
    }

    /**
     * 家长签署：只记录签署人、时间与 IP，状态 UNSIGNED → SIGNED；已签署不可重复签
     */
    @Transactional
    public Map<String, Object> sign(Long id, String signerName, String ip) {
        EduContract contract = requireContract(id);
        if (STATUS_SIGNED.equals(contract.getStatus())) {
            throw new BizException("该合同已签署，无需重复签署");
        }
        if (STATUS_VOID.equals(contract.getStatus())) {
            throw new BizException("该合同已作废，不能签署");
        }
        String signer = defaultIfBlank(signerName, signerOf());
        LocalDateTime now = LocalDateTime.now();
        int rows = contractMapper.update(null, new LambdaUpdateWrapper<EduContract>()
                .eq(EduContract::getId, contract.getId())
                .eq(EduContract::getStatus, STATUS_UNSIGNED)
                .set(EduContract::getStatus, STATUS_SIGNED)
                .set(EduContract::getSignedBy, signer)
                .set(EduContract::getSignedAt, now)
                .set(EduContract::getSignIp, ip)
                .set(EduContract::getUpdatedAt, now));
        if (rows == 0) {
            throw new BizException("该合同已签署，无需重复签署");
        }
        return detail(contract.getId());
    }

    /**
     * 合同模板：机构没配或配成空白时回落到内置模板
     */
    public String template(Long orgId) {
        String raw = settingService.get(orgId, KEY_CONTRACT_TEMPLATE);
        return raw == null || raw.isBlank() ? DEFAULT_TEMPLATE : raw;
    }

    private String render(String template, Map<String, String> values) {
        String html = template;
        for (Map.Entry<String, String> entry : values.entrySet()) {
            html = html.replace("{{" + entry.getKey() + "}}", entry.getValue());
        }
        // 模板里可能有没替换的占位符（比如自定义模板写了别的字段），统一替换成短横线避免露给家长
        return html.replaceAll("\\{\\{[^}]+}}", "—");
    }

    private Map<String, Object> view(EduContract contract, boolean withContent) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", contract.getId());
        view.put("orderId", contract.getOrderId());
        view.put("studentId", contract.getStudentId());
        view.put("title", contract.getTitle());
        view.put("status", contract.getStatus());
        view.put("statusLabel", STATUS_SIGNED.equals(contract.getStatus()) ? "已签署"
                : STATUS_VOID.equals(contract.getStatus()) ? "已作废" : "待签署");
        view.put("signedBy", contract.getSignedBy());
        view.put("signedAt", contract.getSignedAt());
        view.put("signIp", contract.getSignIp());
        view.put("pdfUrl", contract.getPdfUrl());
        view.put("createdAt", contract.getCreatedAt());
        if (withContent) {
            view.put("contentHtml", contract.getContentHtml());
        }
        Student student = contract.getStudentId() == null ? null : studentMapper.selectById(contract.getStudentId());
        view.put("studentName", student == null ? "" : student.getName());
        return view;
    }

    private EduContract requireContract(Long id) {
        EduContract contract = id == null ? null : contractMapper.selectById(id);
        if (contract == null || !Objects.equals(contract.getOrgId(), UserContext.orgId())) {
            throw new BizException("合同不存在");
        }
        requireStudentAccess(contract.getStudentId());
        return contract;
    }

    private EduOrder requireOrder(Long orderId) {
        EduOrder order = orderId == null ? null : orderMapper.selectById(orderId);
        if (order == null || !Objects.equals(order.getOrgId(), UserContext.orgId())) {
            throw new BizException("订单不存在");
        }
        requireStudentAccess(order.getStudentId());
        return order;
    }

    /**
     * 家长只能操作自己孩子的合同；其它角色按数据权限范围判断
     */
    private void requireStudentAccess(Long studentId) {
        if (studentId == null) {
            return;
        }
        Student student = studentMapper.selectById(studentId);
        if (student == null || !Objects.equals(student.getOrgId(), UserContext.orgId())) {
            throw new BizException("学员不存在");
        }
        if (!scopeService.canAccessBusinessStudent(student)) {
            throw new BizException(403, "无权操作该学员的合同");
        }
    }

    /**
     * 家长端取本人孩子：家长账号必须已绑定学员
     */
    private Long parentStudentId() {
        SysUser user = userMapper.selectById(UserContext.userId());
        if (user == null || user.getStudentId() == null) {
            throw new BizException(403, "家长账号未绑定学员，请联系校区");
        }
        return user.getStudentId();
    }

    private String signerOf() {
        SysUser user = userMapper.selectById(UserContext.userId());
        return user == null || user.getName() == null ? "家长" : user.getName();
    }

    private String defaultIfBlank(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim();
    }

    /**
     * 合同里的姓名、课程等来自业务数据，做一次 HTML 转义避免把标签写进合同
     */
    private String escape(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;");
    }
}
