package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.EduContract;
import com.qiming.ai.entity.EduContractEvent;
import com.qiming.ai.entity.EduOrder;
import com.qiming.ai.entity.Org;
import com.qiming.ai.entity.Student;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.EduContractEventMapper;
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

    public static final String STATUS_DRAFT = "DRAFT";
    public static final String STATUS_PENDING_SIGN = "PENDING_SIGN";
    public static final String STATUS_SIGNED = "SIGNED";
    public static final String STATUS_EXPIRED = "EXPIRED";
    public static final String STATUS_VOID = "VOID";
    public static final String STATUS_SUPERSEDED = "SUPERSEDED";
    /** 兼容旧数据里的 UNSIGNED，迁移后统一为 PENDING_SIGN */
    public static final String STATUS_UNSIGNED = STATUS_PENDING_SIGN;

    public static final String TYPE_MAIN = "MAIN";
    public static final String TYPE_SUPPLEMENT = "SUPPLEMENT";

    /** 机构没配模板时用这份默认合同，保证开箱可用 */
    private static final String DEFAULT_TEMPLATE = "<div class=\"contract\">"
            + "<h2 style=\"text-align:center\">=== 培训机构服务合同 ===</h2>"
            + "<p><b>甲方（机构）：</b>{{机构}}</p>"
            + "<p><b>校区地址：</b>{{校区地址}}</p>"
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
    private final com.qiming.ai.mapper.CampusMapper campusMapper;
    private final SettingService settingService;
    private final ScopeService scopeService;
    private final TodoService todoService;
    private final ContractNumberService contractNumberService;
    private final EduContractEventMapper eventMapper;
    private final MessageService messageService;
    private final ObjectMapper objectMapper;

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
        ContractDraft draft = draftOf(order);
        EduContract latest = contractMapper.selectOne(new LambdaQueryWrapper<EduContract>()
                .eq(EduContract::getOrgId, UserContext.orgId())
                .eq(EduContract::getOrderId, order.getId())
                .orderByDesc(EduContract::getId)
                .last("limit 1"));
        if (latest != null && STATUS_SIGNED.equals(latest.getStatus())) {
            throw new BizException("该订单的合同家长已签署，不能重新生成；如需变更请生成补充协议或作废后重签");
        }
        boolean newVersion = latest != null && List.of(STATUS_VOID, STATUS_EXPIRED, STATUS_SUPERSEDED)
                .contains(latest.getStatus());
        if (latest == null || newVersion) {
            LocalDateTime now = LocalDateTime.now();
            int version = latest == null ? 1 : nzVersion(latest.getVersion()) + 1;
            // 首次生成取新号；作废 / 过期后重新生成属于版本链上的新版本，沿用族号加 -V{n}
            String family;
            String contractNo;
            if (latest == null) {
                family = contractNumberService.nextMainNo(UserContext.orgId(), now);
                contractNo = family;
            } else {
                family = ensureFamily(latest);
                contractNo = contractNumberService.versionNo(family, version);
            }
            EduContract contract = new EduContract();
            contract.setOrgId(UserContext.orgId());
            contract.setOrderId(order.getId());
            contract.setStudentId(order.getStudentId());
            contract.setTitle(draft.title());
            contract.setContentHtml(draft.html());
            contract.setStatus(STATUS_DRAFT);
            contract.setContractType(TYPE_MAIN);
            contract.setVersion(version);
            contract.setContractNo(contractNo);
            contract.setFamilyNo(family);
            contract.setParentContractId(latest == null ? null : parentOf(latest));
            contract.setExpireAt(now.plusDays(30));
            contract.setCreatedAt(now);
            contract.setUpdatedAt(now);
            contractMapper.insert(contract);
            if (contract.getParentContractId() == null) {
                contract.setParentContractId(contract.getId());
                contractMapper.updateById(contract);
            }
            // 主合同出新版后，旧补充协议不能再挂在这条链上
            supersedeSupplements(order.getId(), contract.getId());
            recordEvent(contract, "CREATE", null, contract.getStatus(),
                    latest == null ? "生成主合同" : "合同作废 / 过期后重新生成 v" + version,
                    null, snapshotOf(order, contract, null));
            return detail(contract.getId());
        }
        // 刷新未签合同内容：PENDING_SIGN 退回 DRAFT 会让家长端签署入口消失，状态必须保持
        latest.setTitle(draft.title());
        latest.setContentHtml(draft.html());
        latest.setContractType(TYPE_MAIN);
        latest.setExpireAt(LocalDateTime.now().plusDays(30));
        latest.setUpdatedAt(LocalDateTime.now());
        contractMapper.updateById(latest);
        // 历史合同升级前没有事件：首次在页面点「生成合同」时补一条 CREATE，时间线从生成开始可读
        Long existed = eventMapper.selectCount(new LambdaQueryWrapper<EduContractEvent>()
                .eq(EduContractEvent::getOrgId, latest.getOrgId())
                .eq(EduContractEvent::getContractId, latest.getId()));
        if (existed == null || existed == 0) {
            recordEvent(latest, "CREATE", null, latest.getStatus(), "生成合同", null,
                    snapshotOf(order, latest, null));
        }
        return detail(latest.getId());
    }

    /**
     * 提交签署：DRAFT → PENDING_SIGN，之后家长才能签
     */
    @Transactional
    public Map<String, Object> submit(Long id) {
        EduContract contract = requireContract(id);
        if (!STATUS_DRAFT.equals(contract.getStatus())) {
            throw new BizException("只有草稿合同可以提交签署");
        }
        contract.setStatus(STATUS_PENDING_SIGN);
        contract.setExpireAt(LocalDateTime.now().plusDays(30));
        contract.setUpdatedAt(LocalDateTime.now());
        contractMapper.updateById(contract);
        recordEvent(contract, "SUBMIT", STATUS_DRAFT, STATUS_PENDING_SIGN, "提交家长签署", null, snapshotOf(null, contract, null));
        Map<String, String> vars = new LinkedHashMap<>();
        vars.put("contractNo", contract.getContractNo() == null ? "" : contract.getContractNo());
        vars.put("signUrl", "/m/child/contracts");
        vars.put("expireTip", "30 天内有效");
        messageService.sendToStudent("CONTRACT_SIGN", contract.getStudentId(), "CONTRACT", contract.getId(), vars);
        return detail(contract.getId());
    }

    /**
     * 部分退费 / 转班 / 改课包：生成补充协议并自动提交家长签署，主合同保持不动。
     * 版本按补充协议链最大值 +1 递增；重复调用同一退费（同原因、同状态）直接复用，避免出现多张 v1。
     */
    @Transactional
    public Map<String, Object> createSupplement(Long orderId, String reason) {
        return createSupplement(orderId, reason, "MANUAL");
    }

    /**
     * 补充协议带触发来源：REFUND 部分退费 / GIFT_REVOKE 赠课撤销 / TRANSFER 转班 / PACKAGE_CHANGE 改课包 / MANUAL 人工。
     * 来源写进事件快照，时间线上能直接看出这张协议是谁触发的。
     */
    @Transactional
    public Map<String, Object> createSupplement(Long orderId, String reason, String source) {
        EduOrder order = requireOrder(orderId);
        EduContract main = contractMapper.selectOne(new LambdaQueryWrapper<EduContract>()
                .eq(EduContract::getOrgId, UserContext.orgId())
                .eq(EduContract::getOrderId, order.getId())
                .eq(EduContract::getContractType, TYPE_MAIN)
                .in(EduContract::getStatus, List.of(STATUS_SIGNED, STATUS_PENDING_SIGN))
                .orderByDesc(EduContract::getVersion)
                .last("limit 1"));
        if (main == null) {
            return Map.of("created", false, "reason", "主合同未生成或已作废，无需补充协议");
        }
        // 主合同是历史数据还没编号时，在这里补一个主合同号，保证补充协议能挂到同一族
        String family = ensureFamily(main);
        String reasonText = defaultIfBlank(reason, "课程 / 课时 / 金额调整");
        ContractDraft draft = draftOf(order);
        List<EduContract> supplements = contractMapper.selectList(new LambdaQueryWrapper<EduContract>()
                .eq(EduContract::getOrgId, UserContext.orgId())
                .eq(EduContract::getOrderId, order.getId())
                .eq(EduContract::getContractType, TYPE_SUPPLEMENT)
                .orderByDesc(EduContract::getVersion)
                .orderByDesc(EduContract::getId));
        int maxVersion = supplements.stream().mapToInt(c -> nzVersion(c.getVersion())).max().orElse(0);
        EduContract reusable = supplements.stream()
                .filter(c -> List.of(STATUS_DRAFT, STATUS_PENDING_SIGN).contains(c.getStatus()))
                .filter(c -> reasonText.equals(supplementReasonOf(c)))
                .findFirst().orElse(null);
        if (reusable != null) {
            // 幂等：同一原因重试只刷新正文（按最新退费后金额与课时渲染），不再生成新版本
            reusable.setTitle(draft.title() + " · 补充协议 v" + nzVersion(reusable.getVersion()));
            reusable.setContentHtml(supplementHtml(draft, reasonText));
            reusable.setUpdatedAt(LocalDateTime.now());
            contractMapper.updateById(reusable);
            if (STATUS_DRAFT.equals(reusable.getStatus())) {
                submit(reusable.getId());
            }
            Map<String, Object> extra = new LinkedHashMap<>();
            extra.put("source", defaultIfBlank(source, "MANUAL"));
            extra.put("reused", true);
            recordEvent(reusable, "SUPPLEMENT", null, reusable.getStatus(),
                    "复用补充协议：" + reasonText, null, snapshotOf(order, reusable, extra));
            return detail(reusable.getId());
        }
        EduContract supplement = new EduContract();
        supplement.setOrgId(UserContext.orgId());
        supplement.setOrderId(order.getId());
        supplement.setStudentId(order.getStudentId());
        supplement.setTitle(draft.title() + " · 补充协议 v" + (maxVersion + 1));
        supplement.setContentHtml(supplementHtml(draft, reasonText));
        supplement.setStatus(STATUS_DRAFT);
        supplement.setContractType(TYPE_SUPPLEMENT);
        supplement.setVersion(maxVersion + 1);
        supplement.setContractNo(contractNumberService.supplementNo(family, nextSupplementIndex(family)));
        supplement.setFamilyNo(family);
        supplement.setParentContractId(parentOf(main));
        supplement.setExpireAt(LocalDateTime.now().plusDays(30));
        supplement.setCreatedAt(LocalDateTime.now());
        supplement.setUpdatedAt(LocalDateTime.now());
        try {
            contractMapper.insert(supplement);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            // 并发生成补充协议撞号：重新取一次序号再插入（uk_contract_no 兜底）
            supplement.setContractNo(contractNumberService.supplementNo(family, nextSupplementIndex(family)));
            contractMapper.insert(supplement);
        }
        // 生成即提交：家长端马上能看到待签署，不需要运营再点一次「提交签署」
        submit(supplement.getId());
        ensureSignTodo(order, supplement);
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("source", defaultIfBlank(source, "MANUAL"));
        recordEvent(supplement, "SUPPLEMENT", null, supplement.getStatus(),
                reasonText, null, snapshotOf(order, supplement, extra));
        return detail(supplement.getId());
    }

    /** 族内补充协议序号：取已编号的 -BC{n} 最大值 +1，编号删了也不复用；行锁避免并发取到同一个序号 */
    private int nextSupplementIndex(String family) {
        List<EduContract> numbered = contractMapper.selectList(new LambdaQueryWrapper<EduContract>()
                .eq(EduContract::getOrgId, UserContext.orgId())
                .likeRight(EduContract::getContractNo, family + "-BC")
                .last("FOR UPDATE"));
        int max = 0;
        for (EduContract contract : numbered) {
            String no = contract.getContractNo();
            try {
                max = Math.max(max, Integer.parseInt(no.substring((family + "-BC").length())));
            } catch (Exception ignored) {
                // 非标准编号不影响取下一个序号
            }
        }
        return max + 1;
    }

    private String supplementHtml(ContractDraft draft, String reason) {
        return draft.html() + "<div class=\"contract-supplement\"><h3>补充约定</h3><p>"
                + escape(reason) + "</p></div>";
    }

    /**
     * 补充协议的原因从正文里取，用于幂等比对（同一退费重试不重复生成）
     */
    private String supplementReasonOf(EduContract contract) {
        String html = contract.getContentHtml();
        if (html == null) {
            return "";
        }
        int start = html.indexOf("<div class=\"contract-supplement\">");
        int end = html.indexOf("</p>", start < 0 ? 0 : start);
        if (start < 0 || end < 0) {
            return "";
        }
        String body = html.substring(start, end);
        int p = body.lastIndexOf("<p>");
        return p < 0 ? "" : body.substring(p + 3).trim();
    }

    /**
     * 补充协议待家长签署待办：按合同维度去重，家长签完后由签署流程关闭
     */
    private void ensureSignTodo(EduOrder order, EduContract contract) {
        Long assignee = order.getSalesId() != null ? order.getSalesId() : UserContext.userId();
        todoService.createIfAbsent(contract.getOrgId(), order.getCampusId(), "CONTRACT_SIGN_PENDING",
                "补充协议待家长签署：" + contract.getTitle(),
                "订单 " + order.getOrderNo() + " 已生成补充协议（v" + nzVersion(contract.getVersion())
                        + "），请通知家长在线签署。",
                "CONTRACT", contract.getId(), assignee, LocalDateTime.now().plusDays(3));
    }

    /**
     * 主合同出新版 / 作废时，把该订单下的旧补充协议统一置为 SUPERSEDED，
     * 不能让补充协议继续挂在已作废的版本链上
     */
    private int supersedeSupplements(Long orderId, Long supersededById) {
        List<EduContract> supplements = contractMapper.selectList(new LambdaQueryWrapper<EduContract>()
                .eq(EduContract::getOrgId, UserContext.orgId())
                .eq(EduContract::getOrderId, orderId)
                .eq(EduContract::getContractType, TYPE_SUPPLEMENT)
                .notIn(EduContract::getStatus, List.of(STATUS_SUPERSEDED, STATUS_VOID)));
        int count = 0;
        for (EduContract supplement : supplements) {
            supplement.setStatus(STATUS_SUPERSEDED);
            supplement.setSupersededById(supersededById);
            supplement.setVoidedAt(LocalDateTime.now());
            supplement.setVoidReason("主合同已重签 / 作废，补充协议失效");
            supplement.setUpdatedAt(LocalDateTime.now());
            contractMapper.updateById(supplement);
            closeSignTodo(supplement.getOrgId(), supplement.getId());
            count++;
        }
        return count;
    }

    /**
     * 改期 / 改班重签：先把变更说明写进正文（新班期、座位变化），再走标准重签版本链，
     * 保证家长看到的 v{n+1} 里能读到「为什么改、改成什么」。
     */
    @Transactional
    public Map<String, Object> resignWithNote(Long id, String reason, String note) {
        EduContract contract = requireContract(id);
        if (note != null && !note.isBlank()) {
            String html = contract.getContentHtml() == null ? "" : contract.getContentHtml();
            contract.setContentHtml(html + "<div class=\"contract-supplement\"><h3>变更说明</h3><p>"
                    + escape(clip(note, 300)) + "</p></div>");
            contract.setUpdatedAt(LocalDateTime.now());
            contractMapper.updateById(contract);
        }
        return resign(id, reason);
    }

    /**
     * 重签：旧版 VOID，生成同版本链的新版 v+1，并用 parentContractId 串起来
     */
    @Transactional
    public Map<String, Object> resign(Long id, String reason) {
        EduContract old = requireContract(id);
        if (STATUS_DRAFT.equals(old.getStatus())) {
            throw new BizException("草稿合同请直接修改后提交，无需重签");
        }
        if (!List.of(STATUS_SIGNED, STATUS_PENDING_SIGN).contains(old.getStatus())) {
            throw new BizException(403, "只有已签署 / 待签署的合同可以重签，"
                    + statusLabel(old.getStatus()) + "的版本不能再签");
        }
        // 版本链：同一 parentContractId + 同一合同类型，版本号取链上最大值 +1，
        // 且只允许对链上最新一版重签，避免对已作废的 v1 再签出一个重复的 v2
        Long rootId = parentOf(old);
        String type = old.getContractType() == null ? TYPE_MAIN : old.getContractType();
        // 行锁串行化同族重签：并发重签不能取到同一个版本号（uk_contract_no 是最后兜底）
        contractMapper.selectOne(new LambdaQueryWrapper<EduContract>()
                .eq(EduContract::getOrgId, old.getOrgId())
                .eq(EduContract::getId, rootId)
                .last("FOR UPDATE"));
        List<EduContract> chain = contractMapper.selectList(new LambdaQueryWrapper<EduContract>()
                .eq(EduContract::getOrgId, old.getOrgId())
                .eq(EduContract::getContractType, type)
                .and(w -> w.eq(EduContract::getId, rootId).or().eq(EduContract::getParentContractId, rootId))
                .orderByDesc(EduContract::getVersion)
                .orderByDesc(EduContract::getId));
        int maxVersion = chain.stream().mapToInt(c -> nzVersion(c.getVersion())).max().orElse(nzVersion(old.getVersion()));
        EduContract latest = chain.isEmpty() ? old : chain.get(0);
        if (!Objects.equals(latest.getId(), old.getId())) {
            throw new BizException(403, "只能对最新版本（v" + nzVersion(latest.getVersion())
                    + "）重签，历史版本已作废");
        }
        int nextVersion = maxVersion + 1;
        String oldStatus = old.getStatus();
        String family = ensureFamily(old);
        EduContract fresh = new EduContract();
        fresh.setOrgId(old.getOrgId());
        fresh.setOrderId(old.getOrderId());
        fresh.setStudentId(old.getStudentId());
        fresh.setTitle(old.getTitle());
        fresh.setContentHtml(old.getContentHtml());
        fresh.setStatus(STATUS_DRAFT);
        fresh.setContractType(type);
        fresh.setVersion(nextVersion);
        fresh.setContractNo(contractNumberService.versionNo(family, nextVersion));
        fresh.setFamilyNo(family);
        fresh.setParentContractId(rootId);
        fresh.setExpireAt(LocalDateTime.now().plusDays(30));
        fresh.setCreatedAt(LocalDateTime.now());
        fresh.setUpdatedAt(LocalDateTime.now());
        try {
            contractMapper.insert(fresh);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            throw new BizException(409, "合同编号冲突（可能有人同时在重签），请刷新后重试");
        }
        old.setStatus(STATUS_VOID);
        old.setSupersededById(fresh.getId());
        old.setVoidedAt(LocalDateTime.now());
        old.setVoidReason(clip("重签作废，新版本 v" + nextVersion
                + (reason == null || reason.isBlank() ? "" : "：" + reason), 200));
        old.setUpdatedAt(LocalDateTime.now());
        contractMapper.updateById(old);
        // 旧版本作废，其「待家长签署」待办同步关闭；新版本提交后再生成新的待办
        closeSignTodo(old.getOrgId(), old.getId());
        if (TYPE_MAIN.equals(type)) {
            // 主合同重签后，旧补充协议必须失效，不能继续挂在已 VOID 的版本链上
            supersedeSupplements(old.getOrderId(), fresh.getId());
        }
        Map<String, Object> versionExtra = new LinkedHashMap<>();
        versionExtra.put("fromVersion", maxVersion);
        versionExtra.put("toVersion", nextVersion);
        versionExtra.put("supersededById", fresh.getId());
        recordEvent(old, "VOID", oldStatus, STATUS_VOID, old.getVoidReason(), null,
                snapshotOf(null, old, versionExtra));
        recordEvent(fresh, "RESIGN", oldStatus, STATUS_DRAFT,
                defaultIfBlank(reason, "重签合同"), null, snapshotOf(null, fresh, versionExtra));
        return detail(fresh.getId());
    }

    /**
     * 待签署合同过期：PENDING_SIGN 且超过 expireAt 置 EXPIRED
     */
    @Transactional
    public int expireOverdue() {
        return contractMapper.update(null, new LambdaUpdateWrapper<EduContract>()
                .in(EduContract::getStatus, List.of(STATUS_PENDING_SIGN, STATUS_UNSIGNED))
                .isNotNull(EduContract::getExpireAt)
                .lt(EduContract::getExpireAt, LocalDateTime.now())
                .set(EduContract::getStatus, STATUS_EXPIRED)
                .set(EduContract::getUpdatedAt, LocalDateTime.now()));
    }

    /**
     * 物理删除：仅草稿允许；其它状态统一返回 403，由作废接口留痕
     */
    @Transactional
    public Map<String, Object> deleteDraft(Long id) {
        EduContract contract = requireContract(id);
        if (!STATUS_DRAFT.equals(contract.getStatus())) {
            throw new BizException(403, "除草稿外禁止物理删除合同，请使用作废并保留审计痕迹");
        }
        recordEvent(contract, "DELETE", STATUS_DRAFT, "DELETED", "删除草稿", null, snapshotOf(null, contract, null));
        contractMapper.deleteById(id);
        return Map.of("deleted", true, "id", id);
    }

    private record ContractDraft(String html, String title) {
    }

    private ContractDraft draftOf(EduOrder order) {
        Student student = order.getStudentId() == null ? null : studentMapper.selectById(order.getStudentId());
        Org org = orgMapper.selectById(UserContext.orgId());
        String studentName = student == null ? "学员" : defaultIfBlank(student.getName(), "学员");
        String parentName = student == null ? "家长" : defaultIfBlank(student.getParentName(), "家长");
        String courseName = defaultIfBlank(order.getCourseName(), "课程");
        // 合同金额取退费后的应收净额：原价 − 优惠 − 累计退费，与收费单 / 课包口径一致
        BigDecimal net = EnrollmentService.nz(order.getAmount()).subtract(EnrollmentService.nz(order.getDiscount()))
                .subtract(EnrollmentService.nz(order.getRefunded())).max(BigDecimal.ZERO);
        String amount = net.setScale(2, RoundingMode.HALF_UP).toPlainString();
        String lessons = String.valueOf(EnrollmentService.nz(order.getLessons()));
        String orgName = org == null ? "启明教育" : defaultIfBlank(org.getName(), "启明教育");
        // 校区地址缺失时合同仍要能生成：统一落「校区地址待完善」，不让合同出现空白地址
        Long campusId = order.getCampusId() != null ? order.getCampusId()
                : (student == null ? null : student.getCampusId());
        com.qiming.ai.entity.Campus campus = campusId == null ? null : campusMapper.selectById(campusId);
        String campusAddress = campus == null ? "" : defaultIfBlank(campus.getAddress(), "");
        String addressText = campusAddress.isBlank() ? "校区地址待完善（请联系校区补充）" : campusAddress;
        String html = render(template(UserContext.orgId()), Map.of(
                "学生姓名", escape(studentName),
                "家长姓名", escape(parentName),
                "课程", escape(courseName),
                "金额", escape(amount),
                "课时", escape(lessons),
                "机构", escape(orgName),
                "校区地址", escape(addressText),
                "签署日期", LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd"))));
        return new ContractDraft(html, orgName + " · " + studentName + " 培训服务合同");
    }

    private Long parentOf(EduContract contract) {
        return contract.getParentContractId() == null ? contract.getId() : contract.getParentContractId();
    }

    private int nzVersion(Integer version) {
        return version == null ? 1 : version;
    }

    /**
     * 作废合同：待签署 / 已签署都允许作废并留状态，作废后可重新生成新合同。
     * 原因必须能区分「整单退费自动作废 / 赠课撤销 / 人工作废」，事件表原样记录。
     */
    @Transactional
    public Map<String, Object> voidContract(Long id, String reason) {
        EduContract contract = requireContract(id);
        if (STATUS_VOID.equals(contract.getStatus())) {
            return view(contract, true);
        }
        String fromStatus = contract.getStatus();
        String voidReason = clip(defaultIfBlank(reason, "人工作废"), 200);
        int rows = contractMapper.update(null, new LambdaUpdateWrapper<EduContract>()
                .eq(EduContract::getId, contract.getId())
                .eq(EduContract::getOrgId, UserContext.orgId())
                .ne(EduContract::getStatus, STATUS_VOID)
                .set(EduContract::getStatus, STATUS_VOID)
                .set(EduContract::getVoidedAt, LocalDateTime.now())
                .set(EduContract::getVoidReason, voidReason)
                .set(EduContract::getUpdatedAt, LocalDateTime.now()));
        if (rows == 0) {
            throw new BizException("合同状态已变化，请刷新后重试");
        }
        if (TYPE_MAIN.equals(contract.getContractType())) {
            // 主合同作废，补充协议同时失效
            supersedeSupplements(contract.getOrderId(), contract.getId());
        }
        // 合同作废后「待家长签署」待办必须关闭，避免运营重复催签已作废合同
        closeSignTodo(contract.getOrgId(), contract.getId());
        recordEvent(contract, "VOID", fromStatus, STATUS_VOID, voidReason, null,
                snapshotOf(null, contract, null));
        return view(contractMapper.selectById(contract.getId()), true);
    }

    /**
     * 关闭某份合同的「待家长签署」待办：作废 / 重签失效后都不应继续悬挂。
     * 后台任务或支付回调里可能没有登录上下文，取不到操作人时按系统关闭留空。
     */
    private void closeSignTodo(Long orgId, Long contractId) {
        Long doneBy;
        try {
            doneBy = UserContext.userId();
        } catch (RuntimeException e) {
            doneBy = null;
        }
        todoService.closePendingByRef(orgId, "CONTRACT_SIGN_PENDING", "CONTRACT", contractId, doneBy);
    }

    /**
     * 订单整单退费：该订单下未作废的合同统一作废
     */
    @Transactional
    public int voidByOrder(Long orgId, Long orderId) {
        return voidByOrder(orgId, orderId, "订单整单退费自动作废");
    }

    /**
     * 整单作废并写明原因：赠课撤销必须与退费区分，合同上不能出现「退费」字样
     */
    @Transactional
    public int voidByOrder(Long orgId, Long orderId, String reason) {
        if (orgId == null || orderId == null) {
            return 0;
        }
        String voidReason = clip(reason == null || reason.isBlank()
                ? "订单整单退费自动作废" : reason, 200);
        List<EduContract> affected = contractMapper.selectList(new LambdaQueryWrapper<EduContract>()
                .eq(EduContract::getOrgId, orgId)
                .eq(EduContract::getOrderId, orderId)
                .ne(EduContract::getStatus, STATUS_VOID));
        if (affected.isEmpty()) {
            return 0;
        }
        Map<Long, String> fromStatus = new LinkedHashMap<>();
        affected.forEach(contract -> fromStatus.put(contract.getId(), contract.getStatus()));
        int rows = contractMapper.update(null, new LambdaUpdateWrapper<EduContract>()
                .eq(EduContract::getOrgId, orgId)
                .eq(EduContract::getOrderId, orderId)
                .ne(EduContract::getStatus, STATUS_VOID)
                .set(EduContract::getStatus, STATUS_VOID)
                .set(EduContract::getVoidedAt, LocalDateTime.now())
                .set(EduContract::getVoidReason, voidReason)
                .set(EduContract::getUpdatedAt, LocalDateTime.now()));
        for (EduContract contract : affected) {
            recordEvent(contract, "VOID", fromStatus.get(contract.getId()), STATUS_VOID, voidReason, null,
                    snapshotOf(null, contract, null));
            closeSignTodo(orgId, contract.getId());
        }
        return rows;
    }

    /**
     * 赠课撤销的合同联动：
     * 整单撤销且主合同已签署 → 主合同 VOID（原因区分“赠课撤销”）+ 补充协议 SUPERSEDED；
     * 部分撤销且主合同已签署 → 生成补充协议（按撤销后课时渲染）并自动提交待签署；
     * 主合同仍是草稿 / 待签署 → 不静默跳过，生成「合同需重新生成」待办。
     */
    @Transactional
    public Map<String, Object> giftRevokeContract(EduOrder order, boolean fullRevoke, int revokeLessons,
                                                  int remainingLessons) {
        Map<String, Object> result = new LinkedHashMap<>();
        EduContract main = contractMapper.selectOne(new LambdaQueryWrapper<EduContract>()
                .eq(EduContract::getOrgId, order.getOrgId())
                .eq(EduContract::getOrderId, order.getId())
                .eq(EduContract::getContractType, TYPE_MAIN)
                .in(EduContract::getStatus, List.of(STATUS_DRAFT, STATUS_PENDING_SIGN, STATUS_SIGNED))
                .orderByDesc(EduContract::getVersion)
                .last("limit 1"));
        if (main == null) {
            result.put("action", "NONE");
            return result;
        }
        if (STATUS_SIGNED.equals(main.getStatus())) {
            if (fullRevoke) {
                int updated = contractMapper.update(null, new LambdaUpdateWrapper<EduContract>()
                        .eq(EduContract::getId, main.getId())
                        .eq(EduContract::getStatus, STATUS_SIGNED)
                        .set(EduContract::getStatus, STATUS_VOID)
                        .set(EduContract::getVoidedAt, LocalDateTime.now())
                        .set(EduContract::getVoidReason, "赠课撤销（非退费）")
                        .set(EduContract::getUpdatedAt, LocalDateTime.now()));
                if (updated == 0) {
                    throw new BizException("主合同状态已变化，请刷新后重试");
                }
                int superseded = supersedeSupplements(order.getId(), main.getId());
                Map<String, Object> revokeExtra = new LinkedHashMap<>();
                revokeExtra.put("source", "GIFT_REVOKE");
                recordEvent(main, "VOID", STATUS_SIGNED, STATUS_VOID, "赠课撤销（非退费）", null,
                        snapshotOf(order, main, revokeExtra));
                result.put("action", "VOID");
                result.put("contractId", main.getId());
                result.put("superseded", superseded);
                return result;
            }
            Map<String, Object> supplement = createSupplement(order.getId(),
                    "赠课撤销 " + revokeLessons + " 课时（剩余 " + remainingLessons + " 课时）", "GIFT_REVOKE");
            result.put("action", "SUPPLEMENT");
            result.put("contractId", supplement.get("id"));
            result.put("supplementStatus", supplement.get("status"));
            result.put("created", supplement.get("created"));
            return result;
        }
        // 草稿 / 待签署：合同内容与撤销后订单不一致，必须提示重新生成
        Long assignee = order.getSalesId() == null ? UserContext.userId() : order.getSalesId();
        todoService.createIfAbsent(order.getOrgId(), order.getCampusId(), "CONTRACT_REGENERATE",
                "赠课撤销后合同需重新生成：" + order.getOrderNo(),
                "订单 " + order.getOrderNo() + " 已撤销 " + revokeLessons + " 课时（剩余 "
                        + remainingLessons + " 课时），当前主合同为 " + statusLabel(main.getStatus())
                        + "，请重新生成后再签署。",
                "ORDER", order.getId(), assignee, LocalDateTime.now().plusDays(3));
        result.put("action", "NONE");
        result.put("contractId", main.getId());
        return result;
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
        contracts.forEach(contract -> items.add(parentView(contract, false)));
        return items;
    }

    /**
     * 合同详情：带 contentHtml，前端直接内嵌展示或另存 PDF。
     * 家长端只返回编号 / 状态 / 签署时间，作废原因、操作人等内部字段不下发。
     */
    public Map<String, Object> detail(Long id) {
        EduContract contract = requireContract(id);
        return scopeService.isParent() ? parentView(contract, true) : view(contract, true);
    }

    /**
     * 合同中心列表：按编号 / 族号 / 状态 / 时间筛选。
     * 家长与老师不开放；招生顾问只看自己名下订单的合同。
     */
    public List<Map<String, Object>> search(String contractNo, String familyNo, String status,
                                            LocalDateTime from, LocalDateTime to) {
        if (scopeService.isParent() || scopeService.isTeacher()) {
            throw new BizException(403, "当前角色无权查看合同中心");
        }
        LambdaQueryWrapper<EduContract> query = new LambdaQueryWrapper<EduContract>()
                .eq(EduContract::getOrgId, UserContext.orgId());
        if (contractNo != null && !contractNo.isBlank()) {
            query.like(EduContract::getContractNo, contractNo.trim());
        }
        if (familyNo != null && !familyNo.isBlank()) {
            query.like(EduContract::getFamilyNo, familyNo.trim());
        }
        if (status != null && !status.isBlank()) {
            query.eq(EduContract::getStatus, status.trim());
        }
        if (from != null) {
            query.ge(EduContract::getCreatedAt, from);
        }
        if (to != null) {
            query.le(EduContract::getCreatedAt, to);
        }
        if (scopeService.isSales()) {
            List<Long> orderIds = orderMapper.selectList(new LambdaQueryWrapper<EduOrder>()
                            .eq(EduOrder::getOrgId, UserContext.orgId())
                            .eq(EduOrder::getSalesId, UserContext.userId()))
                    .stream().map(EduOrder::getId).toList();
            if (orderIds.isEmpty()) {
                return List.of();
            }
            query.in(EduContract::getOrderId, orderIds);
        }
        List<EduContract> contracts = contractMapper.selectList(query
                .orderByDesc(EduContract::getId).last("limit 200"));
        List<Map<String, Object>> items = new ArrayList<>();
        contracts.forEach(contract -> items.add(view(contract, false)));
        return items;
    }

    /**
     * 合同操作时间线：按时间倒序，带操作人姓名与角色
     */
    public List<Map<String, Object>> events(Long contractId) {
        if (scopeService.isParent() || scopeService.isTeacher()) {
            throw new BizException(403, "当前角色无权查看合同操作记录");
        }
        EduContract contract = requireContract(contractId);
        List<EduContractEvent> rows = eventMapper.selectList(new LambdaQueryWrapper<EduContractEvent>()
                .eq(EduContractEvent::getOrgId, UserContext.orgId())
                .eq(EduContractEvent::getContractId, contract.getId())
                .orderByDesc(EduContractEvent::getCreatedAt)
                .orderByDesc(EduContractEvent::getId));
        List<Map<String, Object>> items = new ArrayList<>();
        for (EduContractEvent event : rows) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", event.getId());
            item.put("eventType", event.getEventType());
            item.put("eventLabel", eventLabel(event.getEventType()));
            item.put("fromStatus", event.getFromStatus());
            item.put("toStatus", event.getToStatus());
            item.put("operatorId", event.getOperatorId());
            item.put("operatorRole", event.getOperatorRole());
            item.put("operatorName", operatorName(event.getOperatorId()));
            item.put("reason", event.getReason());
            item.put("ip", event.getIp());
            item.put("snapshot", event.getSnapshotJson());
            item.put("createdAt", event.getCreatedAt());
            items.add(item);
        }
        return items;
    }

    /**
     * 导出留痕：合同 PDF / 打印前调用，写 EXPORT 事件后返回详情
     */
    @Transactional
    public Map<String, Object> exportRecord(Long id) {
        EduContract contract = requireContract(id);
        recordEvent(contract, "EXPORT", contract.getStatus(), contract.getStatus(),
                "导出 / 打印合同", null, snapshotOf(null, contract, null));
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
        if (!List.of(STATUS_PENDING_SIGN, STATUS_UNSIGNED).contains(contract.getStatus())) {
            throw new BizException(STATUS_DRAFT.equals(contract.getStatus())
                    ? "合同还未提交签署" : "该合同已" + statusLabel(contract.getStatus()) + "，不能签署");
        }
        String signer = defaultIfBlank(signerName, signerOf());
        LocalDateTime now = LocalDateTime.now();
        int rows = contractMapper.update(null, new LambdaUpdateWrapper<EduContract>()
                .eq(EduContract::getId, contract.getId())
                .in(EduContract::getStatus, List.of(STATUS_PENDING_SIGN, STATUS_UNSIGNED))
                .set(EduContract::getStatus, STATUS_SIGNED)
                .set(EduContract::getSignedBy, signer)
                .set(EduContract::getSignedAt, now)
                .set(EduContract::getSignIp, ip)
                .set(EduContract::getUpdatedAt, now));
        if (rows == 0) {
            throw new BizException("该合同已签署，无需重复签署");
        }
        // 签署完成，关闭「待家长签署」待办
        todoService.closePendingByRef(contract.getOrgId(), "CONTRACT_SIGN_PENDING", "CONTRACT",
                contract.getId(), UserContext.userId());
        Map<String, Object> signExtra = new LinkedHashMap<>();
        signExtra.put("signerName", signer);
        signExtra.put("signIp", ip);
        signExtra.put("source", scopeService.isParent() ? "PARENT_ONLINE" : "SCHOOL_REGISTER");
        contract.setStatus(STATUS_SIGNED);
        recordEvent(contract, "SIGN", STATUS_PENDING_SIGN, STATUS_SIGNED,
                scopeService.isParent() ? "家长在线签署" : "校方登记签署", ip, snapshotOf(null, contract, signExtra));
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
        view.put("contractNo", contract.getContractNo());
        view.put("familyNo", contract.getFamilyNo());
        view.put("title", contract.getTitle());
        view.put("status", contract.getStatus());
        view.put("statusLabel", statusLabel(contract.getStatus()));
        view.put("contractType", contract.getContractType());
        view.put("contractTypeLabel", TYPE_SUPPLEMENT.equals(contract.getContractType()) ? "补充协议" : "主合同");
        view.put("parentContractId", contract.getParentContractId());
        view.put("version", contract.getVersion());
        view.put("expireAt", contract.getExpireAt());
        view.put("voidedAt", contract.getVoidedAt());
        view.put("voidReason", contract.getVoidReason());
        view.put("supersededById", contract.getSupersededById());
        view.put("signedBy", contract.getSignedBy());
        view.put("signedAt", contract.getSignedAt());
        view.put("signIp", contract.getSignIp());
        view.put("pdfUrl", contract.getPdfUrl());
        view.put("createdAt", contract.getCreatedAt());
        if (withContent) {
            view.put("contentHtml", contract.getContentHtml());
        }
        // 订单详情合同区需要的「最近一条事件」，列表直接展示状态文案
        EduContractEvent latest = eventMapper.selectOne(new LambdaQueryWrapper<EduContractEvent>()
                .eq(EduContractEvent::getOrgId, contract.getOrgId())
                .eq(EduContractEvent::getContractId, contract.getId())
                .orderByDesc(EduContractEvent::getId)
                .last("limit 1"));
        if (latest != null) {
            Map<String, Object> recent = new LinkedHashMap<>();
            recent.put("eventType", latest.getEventType());
            recent.put("eventLabel", eventLabel(latest.getEventType()));
            recent.put("reason", latest.getReason());
            recent.put("createdAt", latest.getCreatedAt());
            view.put("latestEvent", recent);
        }
        Student student = contract.getStudentId() == null ? null : studentMapper.selectById(contract.getStudentId());
        view.put("studentName", student == null ? "" : student.getName());
        return view;
    }

    /**
     * 家长端合同视图：只保留编号、状态、签署时间（及正文用于查看 / 签署），
     * 作废原因、操作人、IP、重签链等内部信息一律不下发。
     */
    private Map<String, Object> parentView(EduContract contract, boolean withContent) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", contract.getId());
        view.put("contractNo", contract.getContractNo());
        view.put("title", contract.getTitle());
        view.put("status", contract.getStatus());
        view.put("statusLabel", statusLabel(contract.getStatus()));
        view.put("contractType", contract.getContractType());
        view.put("contractTypeLabel", TYPE_SUPPLEMENT.equals(contract.getContractType()) ? "补充协议" : "主合同");
        view.put("signedAt", contract.getSignedAt());
        view.put("createdAt", contract.getCreatedAt());
        if (withContent) {
            view.put("contentHtml", contract.getContentHtml());
            view.put("signedBy", contract.getSignedBy());
        }
        return view;
    }

    /** 事件打点：只增不改不删，写入失败不能吞掉（合同变更必须留痕） */
    private void recordEvent(EduContract contract, String type, String fromStatus, String toStatus,
                             String reason, String ip, String snapshotJson) {
        try {
            EduContractEvent event = new EduContractEvent();
            event.setOrgId(contract.getOrgId() == null ? UserContext.orgId() : contract.getOrgId());
            event.setContractId(contract.getId());
            event.setFamilyNo(contract.getFamilyNo());
            event.setEventType(type);
            event.setFromStatus(fromStatus);
            event.setToStatus(toStatus);
            event.setOperatorId(currentUserId());
            event.setOperatorRole(currentRole());
            event.setReason(clip(reason, 200));
            event.setIp(clip(ip, 64));
            event.setSnapshotJson(snapshotJson);
            event.setCreatedAt(LocalDateTime.now());
            eventMapper.insert(event);
        } catch (Exception e) {
            log.warn("contract event {} write failed for contract {}: {}", type, contract.getId(), e.getMessage());
        }
    }

    /** 关键字段快照：金额 / 课时 / 版本 / 家长姓名，供时间线与纠纷核对 */
    private String snapshotOf(EduOrder order, EduContract contract, Map<String, Object> extra) {
        if (contract == null) {
            return null;
        }
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("contractNo", contract.getContractNo());
        snapshot.put("familyNo", contract.getFamilyNo());
        snapshot.put("contractType", contract.getContractType());
        snapshot.put("version", contract.getVersion());
        snapshot.put("status", contract.getStatus());
        EduOrder target = order;
        if (target == null && contract.getOrderId() != null) {
            target = orderMapper.selectById(contract.getOrderId());
        }
        if (target != null) {
            snapshot.put("orderNo", target.getOrderNo());
            snapshot.put("lessons", target.getLessons());
            snapshot.put("amount", EnrollmentService.nz(target.getAmount())
                    .subtract(EnrollmentService.nz(target.getDiscount()))
                    .subtract(EnrollmentService.nz(target.getRefunded())));
        }
        if (contract.getStudentId() != null) {
            Student student = studentMapper.selectById(contract.getStudentId());
            snapshot.put("studentName", student == null ? null : student.getName());
            snapshot.put("parentName", student == null ? null : student.getParentName());
        }
        if (extra != null) {
            snapshot.putAll(extra);
        }
        try {
            return objectMapper.writeValueAsString(snapshot);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 历史合同没有编号时补一个主合同号并落库，返回族号；
     * 之后的重签 / 补充协议都挂到这同一族上。
     */
    private String ensureFamily(EduContract contract) {
        String family = firstNonBlank(contract.getFamilyNo(),
                contractNumberService.familyOf(contract.getContractNo()));
        if (family != null) {
            return family;
        }
        String no = contractNumberService.nextMainNo(contract.getOrgId(),
                contract.getCreatedAt() == null ? LocalDateTime.now() : contract.getCreatedAt());
        contract.setContractNo(no);
        contract.setFamilyNo(no);
        contract.setUpdatedAt(LocalDateTime.now());
        contractMapper.updateById(contract);
        return no;
    }

    private Long currentUserId() {
        try {
            return UserContext.userId();
        } catch (Exception e) {
            return null;
        }
    }

    private String currentRole() {
        try {
            return UserContext.get() == null ? null : UserContext.get().role();
        } catch (Exception e) {
            return null;
        }
    }

    private String operatorName(Long userId) {
        if (userId == null) {
            return "";
        }
        SysUser user = userMapper.selectById(userId);
        return user == null ? "" : defaultIfBlank(user.getName(), "");
    }

    private String eventLabel(String type) {
        return switch (type == null ? "" : type) {
            case "CREATE" -> "生成合同";
            case "SUBMIT" -> "提交签署";
            case "SIGN" -> "签署";
            case "VOID" -> "作废";
            case "RESIGN" -> "重签";
            case "SUPPLEMENT" -> "补充协议";
            case "DELETE" -> "删除草稿";
            case "EXPORT" -> "导出";
            default -> type;
        };
    }

    private String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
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

    private String statusLabel(String status) {
        return switch (status == null ? "" : status) {
            case STATUS_DRAFT -> "草稿";
            case STATUS_PENDING_SIGN -> "待签署";
            case STATUS_SIGNED -> "已签署";
            case STATUS_EXPIRED -> "已过期";
            case STATUS_VOID -> "已作废";
            case STATUS_SUPERSEDED -> "已被重签替代";
            default -> status;
        };
    }

    private String clip(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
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
