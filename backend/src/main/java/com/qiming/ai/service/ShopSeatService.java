package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.LoginUser;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.EduClass;
import com.qiming.ai.entity.EduContract;
import com.qiming.ai.entity.EduOrder;
import com.qiming.ai.entity.EduRefund;
import com.qiming.ai.entity.EduShopSeat;
import com.qiming.ai.entity.EduShopSession;
import com.qiming.ai.entity.Student;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.EduClassMapper;
import com.qiming.ai.mapper.EduContractMapper;
import com.qiming.ai.mapper.EduOrderMapper;
import com.qiming.ai.mapper.EduRefundMapper;
import com.qiming.ai.mapper.EduShopSeatMapper;
import com.qiming.ai.mapper.EduShopSessionMapper;
import com.qiming.ai.mapper.StudentMapper;
import com.qiming.ai.mapper.SysUserMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 商城选座（规格第四节）：班期、座位、锁座与释放。
 *
 * <p>并发控制只有两条：{@code uk_seat (session_id, seat_no)} 唯一键 + 一条带过期可抢条件的 UPDATE。
 * 影响行数 0 视为座位已被抢走，抛 409；不引入 Redis，也不维护 enrolled_count 冗余字段。</p>
 *
 * <p>支付闭环：订单收清后 {@link #onOrderPaid(EduOrder)} 把该订单的座位 LOCKED → SOLD，
 * 并按机构配置自动生成主合同（DRAFT → PENDING_SIGN）与「待家长签署」待办；
 * 整单退费释放座位，部分退费保留座位（由退费流程生成补充协议）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ShopSeatService {

    /** 与 ShopService 保持一致的订单班期标记：#s12# */
    private static final Pattern SESSION_MARKER = Pattern.compile("#s(\\d+)#");

    /** 机构配置项（org_setting key），默认值与规格 4.6 一致 */
    public static final String KEY_SEAT_ENABLED = "shop.seat.enabled";
    public static final String KEY_LOCK_MINUTES = "shop.seat.lockMinutes";
    public static final String KEY_MAX_PER_ORDER = "shop.seat.maxPerOrder";
    public static final String KEY_AUTO_CONTRACT = "shop.contract.autoGenerate";
    public static final String KEY_REQUIRE_SIGN = "shop.contract.requireSign";
    public static final String KEY_OVER_CAPACITY = "shop.session.overCapacity";
    public static final String KEY_RELEASE_SEAT = "shop.refund.releaseSeat";

    public static final int DEFAULT_LOCK_MINUTES = 15;
    public static final int MIN_LOCK_MINUTES = 5;
    public static final int MAX_LOCK_MINUTES = 30;
    public static final int DEFAULT_MAX_PER_ORDER = 1;
    public static final int MAX_MAX_PER_ORDER = 3;
    /** 座位图每行座位数，只影响排布与 row/col，不影响容量 */
    private static final int SEATS_PER_ROW = 6;

    private final EduShopSessionMapper sessionMapper;
    private final EduShopSeatMapper seatMapper;
    private final EduOrderMapper orderMapper;
    private final EduClassMapper classMapper;
    private final StudentMapper studentMapper;
    private final SysUserMapper userMapper;
    private final EduContractMapper contractMapper;
    private final EduRefundMapper refundMapper;
    private final SettingService settingService;
    private final TodoService todoService;
    private final ContractService contractService;
    private final EnrollmentService enrollmentService;

    public record SeatConfig(boolean seatEnabled, int lockMinutes, int maxPerOrder, boolean autoContract,
                             boolean requireSign, boolean overCapacity, boolean releaseSeatOnRefund) {
    }

    // ==================== 配置 ====================

    public SeatConfig config(Long orgId) {
        return new SeatConfig(
                boolOf(orgId, KEY_SEAT_ENABLED, true),
                clampInt(orgId, KEY_LOCK_MINUTES, DEFAULT_LOCK_MINUTES, MIN_LOCK_MINUTES, MAX_LOCK_MINUTES),
                clampInt(orgId, KEY_MAX_PER_ORDER, DEFAULT_MAX_PER_ORDER, 1, MAX_MAX_PER_ORDER),
                boolOf(orgId, KEY_AUTO_CONTRACT, true),
                boolOf(orgId, KEY_REQUIRE_SIGN, true),
                boolOf(orgId, KEY_OVER_CAPACITY, false),
                boolOf(orgId, KEY_RELEASE_SEAT, true));
    }

    public Map<String, Object> configView(Long orgId) {
        SeatConfig cfg = config(orgId);
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("seatEnabled", cfg.seatEnabled());
        view.put("lockMinutes", cfg.lockMinutes());
        view.put("maxPerOrder", cfg.maxPerOrder());
        view.put("autoContract", cfg.autoContract());
        view.put("requireSign", cfg.requireSign());
        view.put("overCapacity", cfg.overCapacity());
        view.put("releaseSeatOnRefund", cfg.releaseSeatOnRefund());
        view.put("ranges", Map.of(
                "lockMinutes", List.of(MIN_LOCK_MINUTES, MAX_LOCK_MINUTES),
                "maxPerOrder", List.of(1, MAX_MAX_PER_ORDER)));
        view.put("tip", "关闭选座后商城不展示座位图，按下单顺序自动占座；锁座时长 5–30 分钟");
        return view;
    }

    @Transactional
    public Map<String, Object> saveConfig(Long orgId, Map<String, Object> body) {
        if (body == null) {
            throw new BizException("请填写配置");
        }
        if (body.containsKey("seatEnabled")) {
            settingService.saveValue(orgId, KEY_SEAT_ENABLED, String.valueOf(bool(body.get("seatEnabled"))));
        }
        if (body.containsKey("lockMinutes")) {
            int minutes = intOf(body.get("lockMinutes"), DEFAULT_LOCK_MINUTES);
            if (minutes < MIN_LOCK_MINUTES || minutes > MAX_LOCK_MINUTES) {
                throw new BizException(4001, "锁座时长需在 " + MIN_LOCK_MINUTES + "–" + MAX_LOCK_MINUTES + " 分钟之间");
            }
            settingService.saveValue(orgId, KEY_LOCK_MINUTES, String.valueOf(minutes));
        }
        if (body.containsKey("maxPerOrder")) {
            int max = intOf(body.get("maxPerOrder"), DEFAULT_MAX_PER_ORDER);
            if (max < 1 || max > MAX_MAX_PER_ORDER) {
                throw new BizException(4001, "单笔最多座位数需在 1–" + MAX_MAX_PER_ORDER + " 之间");
            }
            settingService.saveValue(orgId, KEY_MAX_PER_ORDER, String.valueOf(max));
        }
        if (body.containsKey("autoContract")) {
            settingService.saveValue(orgId, KEY_AUTO_CONTRACT, String.valueOf(bool(body.get("autoContract"))));
        }
        if (body.containsKey("requireSign")) {
            settingService.saveValue(orgId, KEY_REQUIRE_SIGN, String.valueOf(bool(body.get("requireSign"))));
        }
        if (body.containsKey("overCapacity")) {
            settingService.saveValue(orgId, KEY_OVER_CAPACITY, String.valueOf(bool(body.get("overCapacity"))));
        }
        if (body.containsKey("releaseSeatOnRefund")) {
            settingService.saveValue(orgId, KEY_RELEASE_SEAT, String.valueOf(bool(body.get("releaseSeatOnRefund"))));
        }
        return configView(orgId);
    }

    // ==================== 班期管理（后台） ====================

    public List<Map<String, Object>> sessions(Long orgId, Long classId) {
        LambdaQueryWrapper<EduShopSession> query = new LambdaQueryWrapper<EduShopSession>()
                .eq(EduShopSession::getOrgId, orgId);
        if (classId != null) {
            query.eq(EduShopSession::getClassId, classId);
        }
        List<EduShopSession> sessions = sessionMapper.selectList(query
                .orderByDesc(EduShopSession::getStartDate).orderByDesc(EduShopSession::getId));
        List<Map<String, Object>> items = new ArrayList<>();
        for (EduShopSession session : sessions) {
            items.add(sessionView(orgId, session, true));
        }
        return items;
    }

    @Transactional
    public Map<String, Object> createSession(Long orgId, Map<String, Object> body) {
        Long classId = longOf(body.get("classId"));
        EduClass clazz = classId == null ? null : classMapper.selectById(classId);
        if (clazz == null || !Objects.equals(clazz.getOrgId(), orgId)) {
            throw new BizException(404, "班级不存在，请刷新后重试");
        }
        String name = clip(text(body.get("name")), 64);
        if (name.isBlank()) {
            throw new BizException(4001, "请填写班期名称，例如「2026 春季 · 周三 18:30」");
        }
        LocalDate startDate = dateOf(body.get("startDate"));
        LocalDate endDate = dateOf(body.get("endDate"));
        if (startDate == null || endDate == null) {
            throw new BizException(4001, "请填写班期开始与结束日期");
        }
        if (endDate.isBefore(startDate)) {
            throw new BizException(4001, "结束日期不能早于开始日期");
        }
        BigDecimal price = decimalOf(body.get("price"));
        if (price == null || price.compareTo(BigDecimal.ZERO) < 0) {
            throw new BizException(4001, "请填写正确的班期价格");
        }
        int capacity = intOf(body.get("capacity"), 0);
        if (capacity <= 0 || capacity > 300) {
            throw new BizException(4001, "座位总数需在 1–300 之间");
        }
        int classCapacity = clazz.getCapacity() == null || clazz.getCapacity() <= 0 ? capacity : clazz.getCapacity();
        if (capacity > classCapacity && !config(orgId).overCapacity()) {
            throw new BizException(4001, "座位总数不能超过班级满班人数 " + classCapacity
                    + "；如确需超容请在选座配置中打开「允许超容」");
        }
        String seatMode = "FREE".equalsIgnoreCase(text(body.get("seatMode"))) ? "FREE" : "SEAT";
        EduShopSession session = new EduShopSession();
        session.setOrgId(orgId);
        session.setCampusId(clazz.getCampusId());
        session.setClassId(clazz.getId());
        session.setCourseId(clazz.getCourseId());
        session.setName(name);
        session.setStartDate(startDate);
        session.setEndDate(endDate);
        session.setWeekday(intOrNull(body.get("weekday")));
        session.setStartTime(timeOf(body.get("startTime")));
        session.setEndTime(timeOf(body.get("endTime")));
        session.setCapacity(capacity);
        session.setPrice(price.setScale(2, RoundingMode.HALF_UP));
        session.setSeatMode(seatMode);
        session.setSaleStatus("OFF".equalsIgnoreCase(text(body.get("saleStatus"))) ? "OFF" : "ON");
        session.setCreatedAt(LocalDateTime.now());
        session.setUpdatedAt(LocalDateTime.now());
        sessionMapper.insert(session);
        generateSeats(session);
        log.info("shop session created org={} session={} class={} capacity={} mode={}",
                orgId, session.getId(), classId, capacity, seatMode);
        return sessionView(orgId, session, true);
    }

    @Transactional
    public Map<String, Object> updateSession(Long orgId, Long id, Map<String, Object> body) {
        EduShopSession session = requireSession(orgId, id);
        if (body.containsKey("name")) {
            String name = clip(text(body.get("name")), 64);
            if (name.isBlank()) {
                throw new BizException(4001, "班期名称不能为空");
            }
            session.setName(name);
        }
        if (body.containsKey("startDate")) {
            session.setStartDate(dateOf(body.get("startDate")));
        }
        if (body.containsKey("endDate")) {
            session.setEndDate(dateOf(body.get("endDate")));
        }
        if (session.getStartDate() == null || session.getEndDate() == null
                || session.getEndDate().isBefore(session.getStartDate())) {
            throw new BizException(4001, "班期日期不合法");
        }
        if (body.containsKey("weekday")) {
            session.setWeekday(intOrNull(body.get("weekday")));
        }
        if (body.containsKey("startTime")) {
            session.setStartTime(timeOf(body.get("startTime")));
        }
        if (body.containsKey("endTime")) {
            session.setEndTime(timeOf(body.get("endTime")));
        }
        if (body.containsKey("price")) {
            BigDecimal price = decimalOf(body.get("price"));
            if (price == null || price.compareTo(BigDecimal.ZERO) < 0) {
                throw new BizException(4001, "班期价格不合法");
            }
            session.setPrice(price.setScale(2, RoundingMode.HALF_UP));
        }
        if (body.containsKey("saleStatus")) {
            session.setSaleStatus("OFF".equalsIgnoreCase(text(body.get("saleStatus"))) ? "OFF" : "ON");
        }
        if (body.containsKey("seatMode")) {
            session.setSeatMode("FREE".equalsIgnoreCase(text(body.get("seatMode"))) ? "FREE" : "SEAT");
        }
        if (body.containsKey("capacity")) {
            int capacity = intOf(body.get("capacity"), session.getCapacity() == null ? 0 : session.getCapacity());
            if (capacity <= 0 || capacity > 300) {
                throw new BizException(4001, "座位总数需在 1–300 之间");
            }
            int current = session.getCapacity() == null ? 0 : session.getCapacity();
            if (capacity < current) {
                List<EduShopSeat> removable = seatsBeyond(session.getId(), capacity);
                boolean hasOccupied = removable.stream()
                        .anyMatch(seat -> !EduShopSeat.STATUS_FREE.equals(seat.getStatus()));
                if (hasOccupied) {
                    throw new BizException(4001, "缩容会删掉已售 / 锁定座位，请先处理这些座位的订单");
                }
                for (EduShopSeat seat : removable) {
                    seatMapper.deleteById(seat.getId());
                }
                log.info("shop session {} shrunk to {} seats, removed {} free seats",
                        session.getId(), capacity, removable.size());
            }
            session.setCapacity(capacity);
        }
        session.setUpdatedAt(LocalDateTime.now());
        sessionMapper.updateById(session);
        // 扩容：补齐新座位（已存在的座位号靠 uk_seat 天然幂等）
        if (session.getCapacity() != null) {
            generateSeats(session);
        }
        return sessionView(orgId, session, true);
    }

    /** 座位号超出 capacity 的座位，按 row/col 倒序，便于先删尾部空位 */
    private List<EduShopSeat> seatsBeyond(Long sessionId, int capacity) {
        List<EduShopSeat> seats = seatMapper.selectList(new LambdaQueryWrapper<EduShopSeat>()
                .eq(EduShopSeat::getSessionId, sessionId));
        seats.sort(Comparator.comparing((EduShopSeat s) -> s.getRowNo() == null ? 0 : s.getRowNo())
                .thenComparing(s -> s.getColNo() == null ? 0 : s.getColNo())
                .reversed());
        List<EduShopSeat> beyond = new ArrayList<>();
        for (EduShopSeat seat : seats) {
            int row = seat.getRowNo() == null ? 1 : seat.getRowNo();
            int col = seat.getColNo() == null ? 1 : seat.getColNo();
            int index = (row - 1) * SEATS_PER_ROW + col;
            if (index > capacity) {
                beyond.add(seat);
            }
        }
        return beyond;
    }

    /**
     * 按容量批量生成座位：行号从 1 开始，每行 6 个，座位号 A01 / A02 …
     * 唯一键保证重复调用不会生成重复座位（扩容与重启都安全）。
     */
    private void generateSeats(EduShopSession session) {
        int capacity = session.getCapacity() == null ? 0 : session.getCapacity();
        if (capacity <= 0) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        for (int index = 1; index <= capacity; index++) {
            int row = (index - 1) / SEATS_PER_ROW + 1;
            int col = (index - 1) % SEATS_PER_ROW + 1;
            String seatNo = seatNo(row, col);
            Long exists = seatMapper.selectCount(new LambdaQueryWrapper<EduShopSeat>()
                    .eq(EduShopSeat::getSessionId, session.getId())
                    .eq(EduShopSeat::getSeatNo, seatNo));
            if (exists != null && exists > 0) {
                continue;
            }
            EduShopSeat seat = new EduShopSeat();
            seat.setOrgId(session.getOrgId());
            seat.setSessionId(session.getId());
            seat.setSeatNo(seatNo);
            seat.setRowNo(row);
            seat.setColNo(col);
            seat.setStatus(EduShopSeat.STATUS_FREE);
            seat.setUpdatedAt(now);
            try {
                seatMapper.insert(seat);
            } catch (Exception e) {
                // 并发建座 / 唯一键冲突：已有同号座位，跳过即可
                log.debug("seat {} exists for session {}", seatNo, session.getId());
            }
        }
    }

    private String seatNo(int row, int col) {
        char letter = (char) ('A' + Math.floorMod(row - 1, 26));
        return letter + String.format("%02d", col);
    }

    /** 座位停用 / 恢复：已售或锁定的座位不允许停用，避免把已购家长挤掉 */
    @Transactional
    public Map<String, Object> setSeatsDisabled(Long orgId, Long sessionId, List<String> seatNos, boolean disabled) {
        EduShopSession session = requireSession(orgId, sessionId);
        if (seatNos == null || seatNos.isEmpty()) {
            throw new BizException(4001, "请选择要操作的座位");
        }
        int changed = 0;
        for (String raw : seatNos) {
            String seatNo = raw == null ? "" : raw.trim().toUpperCase();
            EduShopSeat seat = seatMapper.selectOne(new LambdaQueryWrapper<EduShopSeat>()
                    .eq(EduShopSeat::getSessionId, session.getId())
                    .eq(EduShopSeat::getSeatNo, seatNo)
                    .last("limit 1"));
            if (seat == null) {
                continue;
            }
            if (disabled && List.of(EduShopSeat.STATUS_SOLD, EduShopSeat.STATUS_LOCKED).contains(seat.getStatus())) {
                throw new BizException(4001, "座位 " + seatNo + " 已售或已锁定，不能停用");
            }
            if (!disabled && !EduShopSeat.STATUS_DISABLED.equals(seat.getStatus())) {
                continue;
            }
            seat.setStatus(disabled ? EduShopSeat.STATUS_DISABLED : EduShopSeat.STATUS_FREE);
            seat.setUpdatedAt(LocalDateTime.now());
            seatMapper.updateById(seat);
            changed++;
        }
        return Map.of("changed", changed, "session", sessionView(orgId, session, true));
    }

    // ==================== 座位图 / 余位 ====================

    /**
     * 班期视图：余位 = 实时 FREE 数（过期 LOCKED 视为可抢），sold 单列，
     * seats 仅在 includeSeats 时下发（后台管理接口用）。
     */
    public Map<String, Object> sessionView(Long orgId, EduShopSession session, boolean includeSeats) {
        List<EduShopSeat> seats = seatMapper.selectList(new LambdaQueryWrapper<EduShopSeat>()
                .eq(EduShopSeat::getSessionId, session.getId())
                .orderByAsc(EduShopSeat::getRowNo)
                .orderByAsc(EduShopSeat::getColNo));
        LocalDateTime now = LocalDateTime.now();
        long sold = seats.stream().filter(s -> EduShopSeat.STATUS_SOLD.equals(s.getStatus())).count();
        long locked = seats.stream().filter(s -> EduShopSeat.STATUS_LOCKED.equals(s.getStatus())
                && s.getLockExpireAt() != null && s.getLockExpireAt().isAfter(now)).count();
        long available = seats.stream().filter(s -> available(s, now)).count();
        long disabled = seats.stream().filter(s -> EduShopSeat.STATUS_DISABLED.equals(s.getStatus())).count();
        EduClass clazz = session.getClassId() == null ? null : classMapper.selectById(session.getClassId());
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", session.getId());
        view.put("classId", session.getClassId());
        view.put("className", clazz == null ? "" : clazz.getName());
        view.put("courseId", session.getCourseId());
        view.put("campusId", session.getCampusId());
        view.put("name", session.getName());
        view.put("startDate", session.getStartDate());
        view.put("endDate", session.getEndDate());
        view.put("weekday", session.getWeekday());
        view.put("startTime", session.getStartTime());
        view.put("endTime", session.getEndTime());
        view.put("capacity", session.getCapacity());
        view.put("price", session.getPrice());
        view.put("seatMode", session.getSeatMode());
        view.put("saleStatus", session.getSaleStatus());
        view.put("remaining", available);
        view.put("sold", sold);
        view.put("locked", locked);
        view.put("disabled", disabled);
        if (includeSeats) {
            List<Map<String, Object>> seatViews = new ArrayList<>();
            for (EduShopSeat seat : seats) {
                seatViews.add(seatView(seat, now));
            }
            view.put("seats", seatViews);
        }
        return view;
    }

    private boolean available(EduShopSeat seat, LocalDateTime now) {
        if (EduShopSeat.STATUS_FREE.equals(seat.getStatus())) {
            return true;
        }
        // 锁座已过期：下一笔条件更新可以直接抢，余位统计也要算进来
        return EduShopSeat.STATUS_LOCKED.equals(seat.getStatus())
                && (seat.getLockExpireAt() == null || !seat.getLockExpireAt().isAfter(now));
    }

    private Map<String, Object> seatView(EduShopSeat seat, LocalDateTime now) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("seatNo", seat.getSeatNo());
        view.put("rowNo", seat.getRowNo());
        view.put("colNo", seat.getColNo());
        if (available(seat, now)) {
            view.put("status", EduShopSeat.STATUS_FREE);
        } else if (EduShopSeat.STATUS_DISABLED.equals(seat.getStatus())) {
            view.put("status", EduShopSeat.STATUS_DISABLED);
        } else {
            view.put("status", seat.getStatus());
        }
        return view;
    }

    /** 公开座位图：只下发座位号与状态，不含订单 / 学员信息 */
    public Map<String, Object> seatMap(Long orgId, Long sessionId) {
        EduShopSession session = requireSession(orgId, sessionId);
        SeatConfig cfg = config(orgId);
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("sessionId", session.getId());
        view.put("seatEnabled", cfg.seatEnabled() && !"FREE".equals(session.getSeatMode()));
        view.put("lockMinutes", cfg.lockMinutes());
        view.put("maxPerOrder", cfg.maxPerOrder());
        view.putAll(sessionView(orgId, session, false));
        if (Boolean.TRUE.equals(view.get("seatEnabled"))) {
            List<Map<String, Object>> seats = new ArrayList<>();
            LocalDateTime now = LocalDateTime.now();
            for (EduShopSeat seat : seatMapper.selectList(new LambdaQueryWrapper<EduShopSeat>()
                    .eq(EduShopSeat::getSessionId, session.getId())
                    .orderByAsc(EduShopSeat::getRowNo)
                    .orderByAsc(EduShopSeat::getColNo))) {
                seats.add(seatView(seat, now));
            }
            view.put("seats", seats);
        }
        return view;
    }

    // ==================== 锁座 ====================

    /**
     * 锁座：按座位号升序逐个执行一条条件 UPDATE。
     * 任何一座失败都抛 409，由事务回滚已锁定的座位（调用方必须在事务内）。
     */
    @Transactional
    public List<EduShopSeat> lockSeats(Long orgId, Long orderId, Long studentId, Long sessionId,
                                       List<String> seatNos, int lockMinutes) {
        if (seatNos == null || seatNos.isEmpty()) {
            throw new BizException(4001, "请选择座位");
        }
        List<String> sorted = seatNos.stream().filter(Objects::nonNull)
                .map(no -> no.trim().toUpperCase()).distinct().sorted().toList();
        if (sorted.size() != seatNos.size()) {
            throw new BizException(4001, "座位号重复，请重新选择");
        }
        if (sorted.size() > config(orgId).maxPerOrder()) {
            throw new BizException(4001, "单笔最多选择 " + config(orgId).maxPerOrder() + " 个座位");
        }
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime expireAt = now.plusMinutes(lockMinutes);
        List<EduShopSeat> locked = new ArrayList<>();
        for (String seatNo : sorted) {
            int rows = seatMapper.update(null, new LambdaUpdateWrapper<EduShopSeat>()
                    .eq(EduShopSeat::getOrgId, orgId)
                    .eq(EduShopSeat::getSessionId, sessionId)
                    .eq(EduShopSeat::getSeatNo, seatNo)
                    .and(w -> w.eq(EduShopSeat::getStatus, EduShopSeat.STATUS_FREE)
                            .or(x -> x.eq(EduShopSeat::getStatus, EduShopSeat.STATUS_LOCKED)
                                    .lt(EduShopSeat::getLockExpireAt, now)))
                    .set(EduShopSeat::getStatus, EduShopSeat.STATUS_LOCKED)
                    .set(EduShopSeat::getOrderId, orderId)
                    .set(EduShopSeat::getStudentId, studentId)
                    .set(EduShopSeat::getLockExpireAt, expireAt)
                    .set(EduShopSeat::getUpdatedAt, now));
            if (rows == 0) {
                // 0 行：已被他人买走 / 锁定，或座位被停用；抛 409 让事务回滚前面已锁的座位
                throw new BizException(409, "该座位刚被选走（" + seatNo + "），请重新选择");
            }
            locked.add(seatMapper.selectOne(new LambdaQueryWrapper<EduShopSeat>()
                    .eq(EduShopSeat::getSessionId, sessionId)
                    .eq(EduShopSeat::getSeatNo, seatNo)
                    .last("limit 1")));
        }
        return locked;
    }

    /**
     * 不选座模式：按座位号顺序自动占一个可用座位。
     * 返回空表示该班期已无余位（由调用方按 400 提示「班期已满」）。
     */
    @Transactional
    public List<EduShopSeat> autoLockSeats(Long orgId, Long orderId, Long studentId, Long sessionId, int lockMinutes) {
        List<EduShopSeat> candidates = seatMapper.selectList(new LambdaQueryWrapper<EduShopSeat>()
                .eq(EduShopSeat::getSessionId, sessionId)
                .orderByAsc(EduShopSeat::getRowNo)
                .orderByAsc(EduShopSeat::getColNo));
        LocalDateTime now = LocalDateTime.now();
        for (EduShopSeat seat : candidates) {
            if (!available(seat, now)) {
                continue;
            }
            try {
                return lockSeats(orgId, orderId, studentId, sessionId, List.of(seat.getSeatNo()), lockMinutes);
            } catch (BizException e) {
                // 并发下这个座位刚被抢走：继续找下一个
                if (e.getCode() != 409) {
                    throw e;
                }
            }
        }
        throw new BizException(400, "该班期已满，请选择其他班期");
    }

    /** 订单的座位（订单详情 / 后台报名列表用） */
    public List<EduShopSeat> seatsOfOrder(Long orderId) {
        return seatMapper.selectList(new LambdaQueryWrapper<EduShopSeat>()
                .eq(EduShopSeat::getOrderId, orderId)
                .orderByAsc(EduShopSeat::getSeatNo));
    }

    // ==================== 支付 / 退费联动 ====================

    /**
     * 订单收清：LOCKED → SOLD，并按配置自动生成合同（DRAFT → PENDING_SIGN + 待办）。
     * 重复调用安全：只有仍处于 LOCKED 的座位会被更新；合同已存在则跳过。
     */
    @Transactional
    public void onOrderPaid(EduOrder order) {
        if (order == null || order.getId() == null) {
            return;
        }
        int sold = holdSoldSeats(order.getId());
        if (sold > 0) {
            log.info("shop seats sold order={} count={}", order.getOrderNo(), sold);
        }
        // 非商城班期订单（线下开单 / 续费）不参与自动合同
        if (sessionIdOf(order) == null) {
            return;
        }
        SeatConfig cfg = config(order.getOrgId());
        if (!cfg.autoContract()) {
            return;
        }
        Long existing = contractMapper.selectCount(new LambdaQueryWrapper<EduContract>()
                .eq(EduContract::getOrgId, order.getOrgId())
                .eq(EduContract::getOrderId, order.getId()));
        if (existing != null && existing > 0) {
            return;
        }
        try {
            Map<String, Object> generated = contractService.generate(order.getId());
            Object contractId = generated.get("id");
            if (contractId instanceof Number number) {
                Map<String, Object> submitted = contractService.submit(number.longValue());
                ensureSignTodo(order, number.longValue(), submitted);
            }
        } catch (Exception e) {
            // 收款已入账，合同自动生成失败不能回滚资金，留日志由运营在后台补生成
            log.warn("shop auto contract failed order={} reason={}", order.getOrderNo(), e.getMessage());
        }
    }

    /**
     * 把订单仍处于 LOCKED 的座位置 SOLD（条件更新，幂等）。
     * 锁定月收到支付时也用它先占住座位，避免释放任务把已付款订单改回 CANCELLED。
     */
    @Transactional
    public int holdSoldSeats(Long orderId) {
        if (orderId == null) {
            return 0;
        }
        return seatMapper.update(null, new LambdaUpdateWrapper<EduShopSeat>()
                .eq(EduShopSeat::getOrderId, orderId)
                .eq(EduShopSeat::getStatus, EduShopSeat.STATUS_LOCKED)
                .set(EduShopSeat::getStatus, EduShopSeat.STATUS_SOLD)
                .set(EduShopSeat::getLockExpireAt, null)
                .set(EduShopSeat::getUpdatedAt, LocalDateTime.now()));
    }

    private void ensureSignTodo(EduOrder order, Long contractId, Map<String, Object> contract) {
        Long assignee = order.getSalesId() != null ? order.getSalesId() : currentUserId();
        String title = contract != null && contract.get("title") != null
                ? String.valueOf(contract.get("title")) : "培训服务合同";
        todoService.createIfAbsent(order.getOrgId(), order.getCampusId(), "CONTRACT_SIGN_PENDING",
                "合同待家长签署：" + title,
                "订单 " + order.getOrderNo() + " 支付成功，已自动生成合同 " + contractId
                        + "，请通知家长在家长端签署。",
                "CONTRACT", contractId, assignee, LocalDateTime.now().plusDays(3));
    }

    /**
     * 释放订单座位：整单退费 / 取消订单 / 家长放弃时调用。
     * 只释放仍挂在该订单上的 LOCKED / SOLD 座位，已释放的座位不受影响（幂等）。
     */
    @Transactional
    public int releaseByOrder(Long orderId, String reason) {
        if (orderId == null) {
            return 0;
        }
        int rows = seatMapper.update(null, new LambdaUpdateWrapper<EduShopSeat>()
                .eq(EduShopSeat::getOrderId, orderId)
                .in(EduShopSeat::getStatus, List.of(EduShopSeat.STATUS_LOCKED, EduShopSeat.STATUS_SOLD))
                .set(EduShopSeat::getStatus, EduShopSeat.STATUS_FREE)
                .set(EduShopSeat::getOrderId, null)
                .set(EduShopSeat::getStudentId, null)
                .set(EduShopSeat::getLockExpireAt, null)
                .set(EduShopSeat::getUpdatedAt, LocalDateTime.now()));
        if (rows > 0) {
            log.info("shop seats released order={} count={} reason={}", orderId, rows, reason);
        }
        return rows;
    }

    /**
     * 超时释放：每分钟跑一次。锁座过期的订单若仍未支付，直接取消订单并释放座位；
     * 已收款的订单座位处于 SOLD，不会被这里扫到。
     */
    @Transactional
    public Map<String, Object> releaseExpired() {
        LocalDateTime now = LocalDateTime.now();
        List<EduShopSeat> expired = seatMapper.selectList(new LambdaQueryWrapper<EduShopSeat>()
                .eq(EduShopSeat::getStatus, EduShopSeat.STATUS_LOCKED)
                .isNotNull(EduShopSeat::getLockExpireAt)
                .lt(EduShopSeat::getLockExpireAt, now));
        int released = 0;
        int cancelled = 0;
        for (EduShopSeat seat : expired) {
            Long orderId = seat.getOrderId();
            int rows = seatMapper.update(null, new LambdaUpdateWrapper<EduShopSeat>()
                    .eq(EduShopSeat::getId, seat.getId())
                    .eq(EduShopSeat::getStatus, EduShopSeat.STATUS_LOCKED)
                    .lt(EduShopSeat::getLockExpireAt, now)
                    .set(EduShopSeat::getStatus, EduShopSeat.STATUS_FREE)
                    .set(EduShopSeat::getOrderId, null)
                    .set(EduShopSeat::getStudentId, null)
                    .set(EduShopSeat::getLockExpireAt, null)
                    .set(EduShopSeat::getUpdatedAt, now));
            if (rows == 0) {
                continue;
            }
            released += rows;
            if (orderId == null) {
                continue;
            }
            EduOrder order = orderMapper.selectById(orderId);
            if (order == null) {
                continue;
            }
            // 还有其它未过期锁定座位时，订单先保留，等最后一座到期再取消
            Long stillLocked = seatMapper.selectCount(new LambdaQueryWrapper<EduShopSeat>()
                    .eq(EduShopSeat::getOrderId, orderId)
                    .eq(EduShopSeat::getStatus, EduShopSeat.STATUS_LOCKED));
            if (stillLocked != null && stillLocked > 0) {
                continue;
            }
            if (EnrollmentService.nz(order.getPaid()).compareTo(BigDecimal.ZERO) > 0) {
                // 已收款订单不能取消（理论上座位已是 SOLD，这里只做防御）
                continue;
            }
            if (cancelUnpaid(order)) {
                cancelled++;
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("scanned", expired.size());
        result.put("released", released);
        result.put("cancelled", cancelled);
        return result;
    }

    /**
     * 取消未支付订单：走 EnrollmentService 的取消链路（回收冻结课包、释放班级名额、关待办），
     * 失败时兜底只改订单状态，保证座位已经释放后订单不会一直挂在待支付。
     */
    private boolean cancelUnpaid(EduOrder order) {
        if ("CANCELLED".equals(order.getStatus()) || "REFUNDED".equals(order.getStatus())) {
            return false;
        }
        LoginUser previous = currentOrNull();
        try {
            UserContext.set(new LoginUser(operatorOf(order.getOrgId()), order.getOrgId(), "座位释放任务", "SYSTEM"));
            enrollmentService.cancelUnpaidOrder(order, operatorOf(order.getOrgId()));
            return true;
        } catch (Exception e) {
            log.warn("cancel unpaid shop order {} failed: {}", order.getOrderNo(), e.getMessage());
            try {
                // 兜底取消也必须带状态 / 实收条件：已支付订单不能被改回 CANCELLED
                int rows = orderMapper.update(null, new LambdaUpdateWrapper<EduOrder>()
                        .eq(EduOrder::getId, order.getId())
                        .eq(EduOrder::getOrgId, order.getOrgId())
                        .eq(EduOrder::getPaid, 0)
                        .notIn(EduOrder::getStatus, List.of("PAID", "CANCELLED", "REFUNDED"))
                        .set(EduOrder::getStatus, "CANCELLED"));
                if (rows == 0) {
                    log.info("force cancel skipped, order already paid or closed: {}", order.getOrderNo());
                }
                return rows > 0;
            } catch (Exception inner) {
                log.warn("force cancel order {} failed: {}", order.getOrderNo(), inner.getMessage());
                return false;
            }
        } finally {
            if (previous == null) {
                UserContext.clear();
            } else {
                UserContext.set(previous);
            }
        }
    }

    // ==================== 改期 ====================

    /**
     * 改期：先锁新班期座位，再释放原座位（顺序不能反，否则可能两边都占不到）。
     * 任一环节失败整笔回滚，原座与合同保持不变；成功时主合同 RESIGN 生成新版本。
     * 差额：新价 > 原价生成补收单；新价 < 原价生成待审批的差额退费申请。
     */
    @Transactional
    public Map<String, Object> changeSession(Long orderId, Long newSessionId, List<String> seatNos, String reason) {
        Long orgId = UserContext.orgId();
        EduOrder order = orderId == null ? null : orderMapper.selectById(orderId);
        if (order == null || !Objects.equals(order.getOrgId(), orgId)) {
            throw new BizException(404, "订单不存在");
        }
        if (!"PAID".equals(order.getStatus())) {
            throw new BizException(4001, "只有已收款订单可以改期");
        }
        Long oldSessionId = sessionIdOf(order);
        if (oldSessionId == null) {
            throw new BizException(4001, "该订单不是商城班期订单，不能改期");
        }
        if (Objects.equals(oldSessionId, newSessionId)) {
            throw new BizException(4001, "目标班期与原班期相同");
        }
        EduShopSession oldSession = requireSession(orgId, oldSessionId);
        EduShopSession newSession = requireSession(orgId, newSessionId);
        if (!Objects.equals(newSession.getClassId(), oldSession.getClassId())) {
            throw new BizException(4001, "改期只能在同一个班级的不同班期之间进行；换班请走改班流程");
        }
        if (!"ON".equals(newSession.getSaleStatus())) {
            throw new BizException(4001, "目标班期已停售");
        }
        SeatConfig cfg = config(orgId);
        List<EduShopSeat> oldSeats = seatsOfOrder(order.getId());
        List<EduShopSeat> newSeats;
        if ("SEAT".equals(newSession.getSeatMode()) && cfg.seatEnabled()) {
            newSeats = lockSeats(orgId, order.getId(), order.getStudentId(), newSessionId, seatNos,
                    cfg.lockMinutes());
        } else {
            newSeats = autoLockSeats(orgId, order.getId(), order.getStudentId(), newSessionId,
                    cfg.lockMinutes());
        }
        // 新座锁定成功后才释放旧座；同订单换座时必须先把新座置 SOLD，避免被释放逻辑误清
        seatMapper.update(null, new LambdaUpdateWrapper<EduShopSeat>()
                .eq(EduShopSeat::getOrderId, order.getId())
                .eq(EduShopSeat::getSessionId, newSessionId)
                .set(EduShopSeat::getStatus, EduShopSeat.STATUS_SOLD)
                .set(EduShopSeat::getLockExpireAt, null)
                .set(EduShopSeat::getUpdatedAt, LocalDateTime.now()));
        for (EduShopSeat old : oldSeats) {
            seatMapper.update(null, new LambdaUpdateWrapper<EduShopSeat>()
                    .eq(EduShopSeat::getId, old.getId())
                    .set(EduShopSeat::getStatus, EduShopSeat.STATUS_FREE)
                    .set(EduShopSeat::getOrderId, null)
                    .set(EduShopSeat::getStudentId, null)
                    .set(EduShopSeat::getLockExpireAt, null)
                    .set(EduShopSeat::getUpdatedAt, LocalDateTime.now()));
        }
        // 订单备注同步新班期标记、班期名与座位号，避免改期后详情仍显示原班期 / 原座位
        String remark = replaceSessionMarker(order.getRemark(), newSessionId);
        remark = replaceSessionName(remark, oldSession.getName(), newSession.getName());
        remark = replaceSeatText(remark, newSeats.stream().map(EduShopSeat::getSeatNo).toList());
        BigDecimal oldPrice = EnrollmentService.nz(oldSession.getPrice());
        BigDecimal newPrice = EnrollmentService.nz(newSession.getPrice());
        BigDecimal diff = newPrice.subtract(oldPrice);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("orderId", order.getId());
        result.put("orderNo", order.getOrderNo());
        result.put("fromSessionId", oldSessionId);
        result.put("fromSessionName", oldSession.getName());
        result.put("toSessionId", newSessionId);
        result.put("toSessionName", newSession.getName());
        result.put("oldSeats", oldSeats.stream().map(EduShopSeat::getSeatNo).toList());
        result.put("newSeats", newSeats.stream().map(EduShopSeat::getSeatNo).toList());
        result.put("amountDiff", diff.setScale(2, RoundingMode.HALF_UP));
        result.put("reason", reason);
        if (diff.compareTo(BigDecimal.ZERO) > 0) {
            // 补收：新开一张差额订单，走正常收款链路
            EduOrder charge = enrollmentService.createOrder(new EnrollmentService.OrderDraft(
                    order.getStudentId(), order.getCourseId(), order.getCourseName(), "ENROLL",
                    0, diff, BigDecimal.ZERO, BigDecimal.ZERO, null,
                    "改期差额补收 · " + replaceSessionMarker("", newSessionId), order.getSalesId()), false);
            result.put("chargeOrderId", charge.getId());
            result.put("chargeOrderNo", charge.getOrderNo());
            result.put("chargeAmount", diff.setScale(2, RoundingMode.HALF_UP));
        } else if (diff.compareTo(BigDecimal.ZERO) < 0) {
            EduRefund refund = new EduRefund();
            refund.setOrgId(orgId);
            refund.setOrderId(order.getId());
            refund.setOrderNo(order.getOrderNo());
            refund.setStudentId(order.getStudentId());
            Student student = order.getStudentId() == null ? null : studentMapper.selectById(order.getStudentId());
            refund.setStudentName(student == null ? "" : student.getName());
            refund.setAmount(diff.abs().setScale(2, RoundingMode.HALF_UP));
            refund.setAppliedAmount(refund.getAmount());
            refund.setLessons(0);
            refund.setReason("改期差额退费：" + oldSession.getName() + " → " + newSession.getName());
            refund.setStatus("PENDING");
            refund.setApplicantId(currentUserId());
            refund.setCreatedAt(LocalDateTime.now());
            refundMapper.insert(refund);
            result.put("refundId", refund.getId());
            result.put("refundAmount", refund.getAmount());
        }
        // 合同：有生效主合同时生成重签版本（原因写进正文附注与事件）
        EduContract main = contractMapper.selectOne(new LambdaQueryWrapper<EduContract>()
                .eq(EduContract::getOrgId, orgId)
                .eq(EduContract::getOrderId, order.getId())
                .eq(EduContract::getContractType, ContractService.TYPE_MAIN)
                .in(EduContract::getStatus, List.of(ContractService.STATUS_SIGNED, ContractService.STATUS_PENDING_SIGN))
                .orderByDesc(EduContract::getVersion)
                .last("limit 1"));
        if (main != null) {
            String note = "班期变更：" + oldSession.getName() + " → " + newSession.getName()
                    + "（座位 " + String.join("、", oldSeats.stream().map(EduShopSeat::getSeatNo).toList())
                    + " → " + String.join("、", newSeats.stream().map(EduShopSeat::getSeatNo).toList()) + "）";
            Map<String, Object> resigned = contractService.resignWithNote(main.getId(),
                    defaultIfBlank(reason, "改期"), note);
            // 重签出新版本是 DRAFT：立即提交成 PENDING_SIGN，家长端马上能看到待签署
            if (resigned.get("id") instanceof Number newContractId
                    && ContractService.STATUS_DRAFT.equals(resigned.get("status"))) {
                resigned = contractService.submit(newContractId.longValue());
                ensureSignTodo(order, newContractId.longValue(), resigned);
            }
            result.put("contractId", resigned.get("id"));
            result.put("contractNo", resigned.get("contractNo"));
            result.put("contractStatus", resigned.get("status"));
        }
        if (remark != null) {
            order.setRemark(remark);
            orderMapper.updateById(order);
        }
        return result;
    }

    // ==================== 后台报名列表 ====================

    /**
     * 商城报名列表：按班期 / 状态筛选，携带座位与合同派生状态。
     * contractStatus 不落冗余列，实时读该订单最新有效合同状态。
     */
    public Map<String, Object> enrollments(Long orgId, Long sessionId, String status, int page, int size) {
        LambdaQueryWrapper<EduOrder> query = new LambdaQueryWrapper<EduOrder>()
                .eq(EduOrder::getOrgId, orgId)
                .like(EduOrder::getRemark, "#s");
        if (sessionId != null) {
            query.like(EduOrder::getRemark, "#s" + sessionId + "#");
        }
        if (status != null && !status.isBlank() && !"ALL".equalsIgnoreCase(status)) {
            query.eq(EduOrder::getStatus, status.trim().toUpperCase());
        }
        Long total = orderMapper.selectCount(query);
        int safeSize = Math.max(1, Math.min(size, 100));
        int safePage = Math.max(1, page);
        List<EduOrder> orders = orderMapper.selectList(query
                .orderByDesc(EduOrder::getId)
                .last("limit " + safeSize + " offset " + (safePage - 1) * safeSize));
        Map<Long, Student> students = new LinkedHashMap<>();
        List<Map<String, Object>> items = new ArrayList<>();
        for (EduOrder order : orders) {
            Student student = null;
            if (order.getStudentId() != null) {
                student = students.computeIfAbsent(order.getStudentId(), studentMapper::selectById);
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("orderId", order.getId());
            item.put("orderNo", order.getOrderNo());
            item.put("studentId", order.getStudentId());
            item.put("studentName", student == null ? "" : student.getName());
            item.put("phone", student == null ? "" : mask(student.getParentPhone()));
            item.put("amount", EnrollmentService.nz(order.getAmount()));
            item.put("paid", EnrollmentService.nz(order.getPaid()));
            item.put("refunded", EnrollmentService.nz(order.getRefunded()));
            item.put("status", order.getStatus());
            item.put("statusText", orderStatusText(order.getStatus()));
            item.put("createdAt", order.getCreatedAt());
            Long sessionIdOfOrder = sessionIdOf(order);
            item.put("sessionId", sessionIdOfOrder);
            if (sessionIdOfOrder != null) {
                EduShopSession session = sessionMapper.selectById(sessionIdOfOrder);
                item.put("sessionName", session == null ? "" : session.getName());
                item.put("sessionStartDate", session == null ? null : session.getStartDate());
            }
            item.put("seats", seatsOfOrder(order.getId()).stream().map(EduShopSeat::getSeatNo).toList());
            EduContract contract = latestContract(orgId, order.getId());
            item.put("contractId", contract == null ? null : contract.getId());
            item.put("contractNo", contract == null ? null : contract.getContractNo());
            item.put("contractStatus", contract == null ? "NONE" : contract.getStatus());
            item.put("contractStatusText", contract == null ? "未生成" : contractStatusText(contract.getStatus()));
            items.add(item);
        }
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("total", total == null ? 0 : total);
        view.put("page", safePage);
        view.put("size", safeSize);
        view.put("items", items);
        return view;
    }

    public EduContract latestContract(Long orgId, Long orderId) {
        return contractMapper.selectOne(new LambdaQueryWrapper<EduContract>()
                .eq(EduContract::getOrgId, orgId)
                .eq(EduContract::getOrderId, orderId)
                .orderByDesc(EduContract::getId)
                .last("limit 1"));
    }

    /** 订单派生合同状态：家长端 / 后台订单详情展示用 */
    public String contractStatusOf(Long orgId, Long orderId) {
        EduContract contract = latestContract(orgId, orderId);
        return contract == null ? "NONE" : contract.getStatus();
    }

    // ==================== 公共工具 ====================

    /** 订单备注里的班期标记 #s12#，不是商城班期订单时返回 null */
    public static Long sessionIdOf(EduOrder order) {
        if (order == null || order.getRemark() == null) {
            return null;
        }
        Matcher matcher = SESSION_MARKER.matcher(order.getRemark());
        return matcher.find() ? Long.valueOf(matcher.group(1)) : null;
    }

    /**
     * 改期后备注里的班期名同步为新班期：兼容「班期「X」」与裸名称两种历史写法。
     */
    public static String replaceSessionName(String remark, String oldName, String newName) {
        String text = remark == null ? "" : remark;
        if (newName == null || newName.isBlank()) {
            return text;
        }
        String replaced = text.replace("班期「" + (oldName == null ? "" : oldName) + "」", "班期「" + newName + "」");
        if (!replaced.equals(text)) {
            return replaced;
        }
        if (oldName != null && !oldName.isBlank() && text.contains(oldName)) {
            return text.replaceFirst(Pattern.quote(oldName), Matcher.quoteReplacement(newName));
        }
        return text.contains(newName) ? text : text + " 班期「" + newName + "」";
    }

    public static String replaceSessionMarker(String remark, Long sessionId) {
        String marker = "#s" + sessionId + "#";
        String text = remark == null ? "" : remark;
        Matcher matcher = SESSION_MARKER.matcher(text);
        if (matcher.find()) {
            return matcher.replaceFirst(marker);
        }
        return text.isEmpty() ? marker : text + " " + marker;
    }

    /** 备注里的座位文本「座位 A01、A02」：历史备注可能有多段（退款追加文案等），全部替换 */
    private static final Pattern SEAT_TEXT = Pattern.compile("座位\\s*[A-Za-z0-9、]+");

    /**
     * 改期后备注里的座位号同步为新座位：替换所有「座位 xxx」片段，
     * 历史备注没有座位文本时按报名格式补在末尾。
     */
    public static String replaceSeatText(String remark, List<String> seatNos) {
        String text = remark == null ? "" : remark;
        if (seatNos == null || seatNos.isEmpty()) {
            return text;
        }
        String seatText = "座位 " + String.join("、", seatNos.stream().sorted().toList());
        Matcher matcher = SEAT_TEXT.matcher(text);
        if (matcher.find()) {
            return matcher.replaceAll(Matcher.quoteReplacement(seatText));
        }
        return text.isEmpty() ? seatText : text + " " + seatText;
    }

    private EduShopSession requireSession(Long orgId, Long id) {
        EduShopSession session = id == null ? null : sessionMapper.selectById(id);
        if (session == null || !Objects.equals(session.getOrgId(), orgId)) {
            throw new BizException(404, "班期不存在或已下线");
        }
        return session;
    }

    private boolean boolOf(Long orgId, String key, boolean fallback) {
        String raw = settingService.get(orgId, key);
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        String text = raw.trim();
        return "1".equals(text) || "true".equalsIgnoreCase(text) || "on".equalsIgnoreCase(text);
    }

    private int clampInt(Long orgId, String key, int fallback, int min, int max) {
        String raw = settingService.get(orgId, key);
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Math.max(min, Math.min(max, Integer.parseInt(raw.trim())));
        } catch (Exception e) {
            return fallback;
        }
    }

    private Long operatorOf(Long orgId) {
        SysUser boss = userMapper.selectOne(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getOrgId, orgId)
                .eq(SysUser::getRole, "BOSS")
                .orderByAsc(SysUser::getId)
                .last("limit 1"));
        return boss == null ? null : boss.getId();
    }

    private Long currentUserId() {
        try {
            return UserContext.userId();
        } catch (Exception e) {
            return null;
        }
    }

    private LoginUser currentOrNull() {
        try {
            return UserContext.get();
        } catch (Exception e) {
            return null;
        }
    }

    private String mask(String phone) {
        if (phone == null || phone.length() < 7) {
            return "";
        }
        return phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4);
    }

    private String orderStatusText(String status) {
        return switch (status == null ? "" : status) {
            case "PAID" -> "已收款";
            case "PARTIAL" -> "部分收款";
            case "REFUNDED" -> "已退费";
            case "CANCELLED" -> "已取消";
            case "PENDING_PRICING" -> "待定价";
            case "PENDING_GIFT" -> "赠课待审批";
            default -> "待支付";
        };
    }

    private String contractStatusText(String status) {
        return switch (status == null ? "" : status) {
            case ContractService.STATUS_DRAFT -> "草稿";
            case ContractService.STATUS_PENDING_SIGN -> "待签署";
            case ContractService.STATUS_SIGNED -> "已签署";
            case ContractService.STATUS_VOID -> "已作废";
            case ContractService.STATUS_EXPIRED -> "已过期";
            default -> status;
        };
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private static boolean bool(Object value) {
        if (value instanceof Boolean flag) {
            return flag;
        }
        String text = text(value);
        return "1".equals(text) || "true".equalsIgnoreCase(text) || "on".equalsIgnoreCase(text);
    }

    private static int intOf(Object value, int fallback) {
        try {
            return Integer.parseInt(text(value));
        } catch (Exception e) {
            return fallback;
        }
    }

    private static Integer intOrNull(Object value) {
        String text = text(value);
        if (text.isEmpty()) {
            return null;
        }
        try {
            int number = Integer.parseInt(text);
            return number >= 1 && number <= 7 ? number : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static Long longOf(Object value) {
        String text = text(value);
        if (text.isEmpty()) {
            return null;
        }
        try {
            long number = Long.parseLong(text);
            return number > 0 ? number : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static BigDecimal decimalOf(Object value) {
        String text = text(value);
        if (text.isEmpty()) {
            return null;
        }
        try {
            return new BigDecimal(text);
        } catch (Exception e) {
            return null;
        }
    }

    private static LocalDate dateOf(Object value) {
        String text = text(value);
        if (text.isEmpty()) {
            return null;
        }
        try {
            return LocalDate.parse(text.length() > 10 ? text.substring(0, 10) : text);
        } catch (Exception e) {
            return null;
        }
    }

    private static LocalTime timeOf(Object value) {
        String text = text(value);
        if (text.isEmpty()) {
            return null;
        }
        try {
            return LocalTime.parse(text.length() == 5 ? text : text.substring(0, 5));
        } catch (Exception e) {
            return null;
        }
    }

    private static String clip(String value, int max) {
        if (value == null) {
            return "";
        }
        String text = value.trim();
        return text.length() <= max ? text : text.substring(0, max);
    }

    private static String defaultIfBlank(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim();
    }
}
