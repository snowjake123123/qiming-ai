package com.qiming.ai.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 合同编号取号与历史回填（规格 2.1 / 2.3）。
 *
 * <p>取号：{@code HT-{机构简码}-{yyyyMM}-{4 位序号}}，月份取合同首次生成时间所在月。
 * 事务内用 {@code SELECT ... FOR UPDATE} 锁 {@code edu_contract_seq} 行，失败回滚不消耗序号，
 * 允许跳号、不允许重号；{@code uk_contract_no} 是最后一道兜底。</p>
 *
 * <p>历史回填：{@code contract_no IS NULL} 的行按 {@code org_id, created_at, id} 升序处理，
 * 主合同族号取版本链根，子行继承；默认先 dry-run 看数量与冲突，再执行；可重复执行（幂等），
 * 冲突行跳过并写 {@code contract_backfill_conflict} 日志。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ContractNumberService {

    private static final DateTimeFormatter YM = DateTimeFormatter.ofPattern("yyyyMM");

    private final JdbcTemplate jdbcTemplate;

    /**
     * 取主合同新号：同一 (org, yyyyMM) 自增，4 位起，超过 9999 自动扩位不截断
     */
    @Transactional
    public String nextMainNo(Long orgId, LocalDateTime at) {
        String ym = YM.format(at == null ? LocalDateTime.now() : at);
        int seq = nextSeq(orgId, ym);
        return "HT-" + orgCode(orgId) + "-" + ym + "-" + padSeq(seq);
    }

    /** 重签版本号：同族同号 + -V{n} */
    public String versionNo(String familyNo, int version) {
        return familyNo + "-V" + Math.max(2, version);
    }

    /** 补充协议编号：主合同号 + -BC{2 位} */
    public String supplementNo(String familyNo, int index) {
        return familyNo + "-BC" + Math.max(1, index);
    }

    /** 族号：主合同号（不含 -V/-BC 后缀） */
    public String familyOf(String contractNo) {
        if (contractNo == null) {
            return null;
        }
        int cut = contractNo.indexOf("-V");
        int bc = contractNo.indexOf("-BC");
        int index = cut < 0 ? bc : (bc < 0 ? cut : Math.min(cut, bc));
        return index < 0 ? contractNo : contractNo.substring(0, index);
    }

    /**
     * 历史合同回填。
     *
     * @param dryRun true 只出报告不写库；false 真正写编号与序号表
     */
    @Transactional
    public Map<String, Object> backfill(boolean dryRun) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT id, org_id, created_at, contract_type, version, parent_contract_id, contract_no, family_no "
                        + "FROM edu_contract WHERE contract_no IS NULL ORDER BY org_id, created_at, id");
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("dryRun", dryRun);
        result.put("pending", rows.size());
        List<Map<String, Object>> planned = new ArrayList<>();
        List<Map<String, Object>> conflicts = new ArrayList<>();
        if (rows.isEmpty()) {
            result.put("executed", 0);
            result.put("conflictCount", 0);
            result.put("conflicts", conflicts);
            result.put("items", planned);
            return result;
        }
        // 全量合同索引：解析根节点族号、BC 序号与重号检测
        List<Long> orgIds = rows.stream().map(r -> asLong(r.get("org_id"))).filter(Objects::nonNull)
                .distinct().toList();
        Map<Long, Map<String, Object>> byId = new HashMap<>();
        Set<String> usedNos = new LinkedHashSet<>();
        Map<String, Integer> bcCount = new HashMap<>();
        for (Long orgId : orgIds) {
            for (Map<String, Object> c : jdbcTemplate.queryForList(
                    "SELECT id, org_id, created_at, contract_type, version, parent_contract_id, contract_no, family_no "
                            + "FROM edu_contract WHERE org_id = ?", orgId)) {
                byId.put(asLong(c.get("id")), c);
                String no = (String) c.get("contract_no");
                if (no != null) {
                    usedNos.add(key(orgId, no));
                    String family = (String) c.get("family_no");
                    if (family != null && no.startsWith(family + "-BC")) {
                        bcCount.merge(family, bcSuffix(no, family), Math::max);
                    }
                }
            }
        }
        Map<String, String> familyByRoot = new HashMap<>();
        Map<String, Integer> planCounter = new HashMap<>();
        int executed = 0;
        for (Map<String, Object> row : rows) {
            Long orgId = asLong(row.get("org_id"));
            Long id = asLong(row.get("id"));
            Long parentId = asLong(row.get("parent_contract_id"));
            Long rootId = parentId == null ? id : parentId;
            Map<String, Object> root = byId.get(rootId);
            String family = familyByRoot.get(orgKey(orgId, rootId));
            if (family == null) {
                family = firstNonBlank(root == null ? null : asString(root.get("family_no")),
                        root == null ? null : asString(root.get("contract_no")));
                if (family == null) {
                    // 根节点本身还没编号：用本行月份取一个新族号
                    LocalDateTime at = asTime(row.get("created_at"));
                    String ym = YM.format(at);
                    String counterKey = orgKey(orgId, null) + "|" + ym;
                    if (dryRun) {
                        // 预演不写序号表：按当前 next_no 在内存里递增，和正式执行保持同样的取号顺序
                        int plannedSeq = planCounter.compute(counterKey,
                                (k, v) -> (v == null ? peekSeq(orgId, ym) : v) + 1);
                        family = "HT-" + orgCode(orgId) + "-" + ym + "-" + padSeq(plannedSeq);
                    } else {
                        family = nextMainNo(orgId, at);
                    }
                    familyByRoot.put(orgKey(orgId, rootId), family);
                    usedNos.add(key(orgId, family));
                } else {
                    familyByRoot.put(orgKey(orgId, rootId), family);
                }
            }
            String no;
            if (Objects.equals(id, rootId)) {
                no = family;
            } else if ("SUPPLEMENT".equals(asString(row.get("contract_type")))) {
                int next = bcCount.merge(family, 1, Integer::sum);
                no = supplementNo(family, next);
            } else {
                int version = asInt(row.get("version"), 1);
                no = versionNo(family, version);
            }
            if (!usedNos.add(key(orgId, no))) {
                Map<String, Object> conflict = new LinkedHashMap<>();
                conflict.put("contractId", id);
                conflict.put("orgId", orgId);
                conflict.put("contractNo", no);
                conflicts.add(conflict);
                log.warn("contract_backfill_conflict org={} contractId={} contractNo={}，跳过待人工处理",
                        orgId, id, no);
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("contractId", id);
            item.put("orgId", orgId);
            item.put("contractNo", no);
            item.put("familyNo", family);
            planned.add(item);
            if (!dryRun) {
                int updated = jdbcTemplate.update(
                        "UPDATE edu_contract SET contract_no = ?, family_no = ? WHERE id = ? AND contract_no IS NULL",
                        no, family, id);
                executed += updated;
            }
        }
        result.put("executed", dryRun ? 0 : executed);
        result.put("conflictCount", conflicts.size());
        result.put("conflicts", conflicts);
        result.put("items", planned);
        log.info("contract backfill {}: pending={} planned={} conflicts={}", dryRun ? "dry-run" : "execute",
                rows.size(), planned.size(), conflicts.size());
        return result;
    }

    /** 机构简码：2–6 位大写字母数字，缺失时回落 O{4 位} */
    public String orgCode(Long orgId) {
        String code = null;
        try {
            List<String> codes = jdbcTemplate.queryForList("SELECT code FROM sys_org WHERE id = ?", String.class, orgId);
            code = codes.isEmpty() ? null : codes.get(0);
        } catch (Exception e) {
            log.warn("read org code failed: {}", e.getMessage());
        }
        if (code == null || code.isBlank()) {
            return String.format("O%04d", Math.floorMod(orgId == null ? 0L : orgId, 10000L));
        }
        String normalized = code.trim().toUpperCase().replaceAll("[^A-Z0-9]", "");
        if (normalized.isBlank()) {
            return String.format("O%04d", Math.floorMod(orgId == null ? 0L : orgId, 10000L));
        }
        return normalized.length() > 6 ? normalized.substring(0, 6) : normalized;
    }

    // ==================== 序号表 ====================

    /**
     * 行锁取号：没有行时插入 (org, ym, 2) 并返回 1；并发插入冲突时重查一次拿锁。
     */
    private int nextSeq(Long orgId, String ym) {
        Integer next = selectForUpdate(orgId, ym);
        if (next == null) {
            try {
                jdbcTemplate.update("INSERT INTO edu_contract_seq (org_id, ym, next_no) VALUES (?,?,?)", orgId, ym, 2);
                return 1;
            } catch (Exception e) {
                next = selectForUpdate(orgId, ym);
                if (next == null) {
                    throw e;
                }
            }
        }
        jdbcTemplate.update("UPDATE edu_contract_seq SET next_no = ? WHERE org_id = ? AND ym = ?", next + 1, orgId, ym);
        return next;
    }

    /** 只读探测：dry-run 不消耗序号 */
    private int peekSeq(Long orgId, String ym) {
        Integer next = selectForUpdate(orgId, ym);
        return next == null ? 0 : next - 1;
    }

    private Integer selectForUpdate(Long orgId, String ym) {
        List<Integer> values = jdbcTemplate.query(
                "SELECT next_no FROM edu_contract_seq WHERE org_id = ? AND ym = ? FOR UPDATE",
                (rs, i) -> rs.getInt(1), orgId, ym);
        return values.isEmpty() ? null : values.get(0);
    }

    private String padSeq(int seq) {
        String text = String.valueOf(seq);
        return text.length() >= 4 ? text : "0".repeat(4 - text.length()) + text;
    }

    private int bcSuffix(String no, String family) {
        try {
            return Integer.parseInt(no.substring((family + "-BC").length()));
        } catch (Exception e) {
            return 0;
        }
    }

    private String key(Long orgId, String no) {
        return (orgId == null ? "" : orgId) + "|" + (no == null ? "" : no);
    }

    private String orgKey(Long orgId, Long rootId) {
        return (orgId == null ? "" : orgId) + "|" + (rootId == null ? "" : rootId);
    }

    private String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }

    private Long asLong(Object value) {
        return value instanceof Number n ? n.longValue() : null;
    }

    private int asInt(Object value, int fallback) {
        return value instanceof Number n ? n.intValue() : fallback;
    }

    private String asString(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private LocalDateTime asTime(Object value) {
        if (value instanceof LocalDateTime time) {
            return time;
        }
        if (value instanceof java.sql.Timestamp ts) {
            return ts.toLocalDateTime();
        }
        if (value instanceof LocalDate date) {
            return date.atStartOfDay();
        }
        return LocalDateTime.now();
    }
}
