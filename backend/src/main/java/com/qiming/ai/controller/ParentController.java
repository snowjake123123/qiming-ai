package com.qiming.ai.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qiming.ai.ai.AiService;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.*;
import com.qiming.ai.mapper.*;
import com.qiming.ai.service.AsrService;
import com.qiming.ai.service.PointsService;
import com.qiming.ai.service.WrongbookService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

/**
 * 家长手机端：只看自己孩子，可提交打卡、查看老师点评与课后反馈
 */
@Slf4j
@RestController
@RequestMapping("/api/parent")
@RequiredArgsConstructor
public class ParentController {

    private final SysUserMapper userMapper;
    private final StudentMapper studentMapper;
    private final EduClassMapper classMapper;
    private final CheckinMapper checkinMapper;
    private final FeedbackMapper feedbackMapper;
    private final GrowthMetricMapper growthMapper;
    private final OrgMapper orgMapper;
    private final CourseMapper courseMapper;
    private final MaterialMapper materialMapper;
    private final ContentPackMapper contentPackMapper;
    private final QuizMapper quizMapper;
    private final EduOrderMapper orderMapper;
    private final LessonHourLogMapper hourLogMapper;
    private final EduAlbumItemMapper albumMapper;
    private final AiService aiService;
    private final AsrService asrService;
    private final PointsService pointsService;
    private final com.qiming.ai.service.ParentBindService parentBindService;
    private final com.qiming.ai.service.AssessmentService assessmentService;
    private final com.qiming.ai.service.EnrollmentService enrollmentService;
    private final com.qiming.ai.service.ShopSeatService shopSeatService;
    private final WrongbookService wrongbookService;
    private final com.qiming.ai.service.AiQuotaService quotaService;
    private final EduRefundMapper refundMapper;
    private final com.qiming.ai.service.RefundPolicyService refundPolicyService;
    private final com.qiming.ai.service.MonthCloseService monthCloseService;
    private final com.qiming.ai.service.TodoService todoService;
    private final ObjectMapper objectMapper;

    private static final Map<String, String> DIM_LABELS = new LinkedHashMap<>();

    static {
        DIM_LABELS.put("LISTENING", "听力");
        DIM_LABELS.put("SPEAKING", "口语");
        DIM_LABELS.put("READING", "阅读");
        DIM_LABELS.put("CONFIDENCE", "自信");
        DIM_LABELS.put("HABIT", "习惯");
        DIM_LABELS.put("PHONICS", "拼读");
    }

    /**
     * 家长账号下的全部孩子：同一手机号登记了多个学员时，家长端可以切换查看
     */
    @GetMapping("/children")
    public Result<List<Map<String, Object>>> children() {
        SysUser user = userMapper.selectById(UserContext.userId());
        if (user == null || !"PARENT".equals(user.getRole())) {
            throw new BizException(403, "仅家长账号可查看孩子列表");
        }
        String phone = parentPhoneOf(user);
        List<Student> students = new ArrayList<>();
        if (phone != null) {
            students = studentMapper.selectList(new LambdaQueryWrapper<Student>()
                    .eq(Student::getOrgId, UserContext.orgId())
                    .eq(Student::getParentPhone, phone)
                    .orderByAsc(Student::getId));
        }
        if (students.isEmpty() && user.getStudentId() != null) {
            Student bound = studentMapper.selectById(user.getStudentId());
            if (bound != null) {
                students = List.of(bound);
            }
        }
        List<Map<String, Object>> items = new ArrayList<>();
        for (Student student : students) {
            EduClass clazz = student.getClassId() == null ? null : classMapper.selectById(student.getClassId());
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", student.getId());
            item.put("name", student.getName());
            item.put("className", clazz == null ? "" : clazz.getName());
            item.put("avatarColor", student.getAvatarColor());
            item.put("remainingLessons", Math.max(0,
                    (student.getTotalLessons() == null ? 0 : student.getTotalLessons())
                            - (student.getUsedLessons() == null ? 0 : student.getUsedLessons())));
            item.put("active", Objects.equals(student.getId(), user.getStudentId()));
            items.add(item);
        }
        return Result.ok(items);
    }

    public record ActiveChildRequest(Long studentId) {
    }

    /**
     * 切换当前孩子：更新家长账号绑定的 student_id，后续课表、订单、打卡都按新孩子返回
     */
    @PutMapping("/active-child")
    public Result<Map<String, Object>> activeChild(@RequestBody ActiveChildRequest request) {
        if (request == null || request.studentId() == null) {
            throw new BizException("请选择孩子");
        }
        SysUser user = userMapper.selectById(UserContext.userId());
        Student student = studentMapper.selectById(request.studentId());
        if (user == null || student == null || !Objects.equals(student.getOrgId(), UserContext.orgId())) {
            throw new BizException("孩子不存在");
        }
        String phone = parentPhoneOf(user);
        if (phone == null || student.getParentPhone() == null
                || !phone.equals(student.getParentPhone().trim())) {
            throw new BizException(403, "该孩子不在当前家长账号下");
        }
        user.setStudentId(student.getId());
        userMapper.updateById(user);
        return Result.ok(Map.of("studentId", student.getId(), "name",
                student.getName() == null ? "" : student.getName()));
    }

    private String parentPhoneOf(SysUser user) {
        if (user == null) {
            return null;
        }
        String phone = user.getPhone();
        if (phone == null || phone.isBlank()) {
            phone = user.getUsername();
        }
        return phone == null || phone.isBlank() ? null : phone.trim();
    }

    @GetMapping("/child")
    public Result<Map<String, Object>> child() {
        Student student = boundStudent();
        EduClass clazz = student.getClassId() == null ? null : classMapper.selectById(student.getClassId());
        SysUser teacher = clazz == null || clazz.getTeacherId() == null ? null : userMapper.selectById(clazz.getTeacherId());

        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", student.getId());
        view.put("name", student.getName());
        view.put("gender", student.getGender());
        view.put("birthday", student.getBirthday());
        view.put("avatarColor", student.getAvatarColor());
        view.put("className", clazz == null ? "" : clazz.getName());
        view.put("courseName", clazz == null ? "" : clazz.getCourseName());
        view.put("teacherName", teacher == null ? "" : teacher.getName());
        view.put("parentName", student.getParentName());
        view.put("parentPhone", student.getParentPhone());
        view.put("status", student.getStatus());
        view.put("enrollEndDate", student.getEnrollEndDate());
        view.put("totalLessons", student.getTotalLessons());
        view.put("usedLessons", student.getUsedLessons());
        view.put("remainingLessons", Math.max(0,
                (student.getTotalLessons() == null ? 0 : student.getTotalLessons())
                        - (student.getUsedLessons() == null ? 0 : student.getUsedLessons())));
        view.put("continueSignDays", student.getContinueSignDays());
        view.put("lastStudyDate", student.getLastStudyDate());
        view.put("checkins", checkinViews(student.getId(), 5));
        view.put("feedbacks", feedbackViews(student.getId(), 3));
        Org org = orgMapper.selectById(UserContext.orgId());
        view.put("orgName", org == null ? "" : org.getName());
        return Result.ok(view);
    }

    // ---------------- 微信消息通知（企微绑定） ----------------

    /**
     * 家长微信绑定状态：已绑定返回绑定时间，未绑定返回客服二维码链接是否可用
     */
    @GetMapping("/bind-status")
    public Result<Map<String, Object>> bindStatus() {
        Student student = boundStudent();
        return Result.ok(parentBindService.status(UserContext.orgId(), student));
    }

    /**
     * 家长添加客服后刷新：后端按已有企微会话匹配，命中则写绑定
     */
    @PostMapping("/bind-refresh")
    public Result<Map<String, Object>> bindRefresh() {
        Student student = boundStudent();
        return Result.ok(parentBindService.refresh(UserContext.orgId(), student));
    }

    @GetMapping("/checkins")
    public Result<List<Map<String, Object>>> checkins() {
        return Result.ok(checkinViews(boundStudent().getId(), 50));
    }

    public record RecordRequest(Integer durationSec, String audioUrl, String type, String errorWords) {
    }

    @PostMapping("/checkins")
    public Result<Map<String, Object>> record(@RequestBody RecordRequest request) {
        Student student = boundStudent();
        int duration = request.durationSec() == null ? 0 : Math.max(0, request.durationSec());
        if (duration <= 0) {
            throw new BizException("录音时长无效，请重新录制");
        }
        if (request.audioUrl() == null || request.audioUrl().isBlank()) {
            throw new BizException("请先录制跟读录音");
        }

        // 成本管控：录音识别前先校验功能授权与四级额度并按录音秒数冻结，超额立即拦截（不建打卡、不调 ASR）
        com.qiming.ai.service.AiQuotaService.Hold asrHold = quotaService.begin(UserContext.orgId(),
                UserContext.userId(), "asr_transcribe", duration, "CHECKIN", null);

        Checkin checkin = new Checkin();
        checkin.setOrgId(student.getOrgId());
        checkin.setStudentId(student.getId());
        checkin.setCheckinDate(LocalDate.now());
        checkin.setType(request.type() == null ? "AUDIO" : request.type());
        checkin.setMode("AUDIO");
        checkin.setDurationSec(duration);
        checkin.setSpeakCount(Math.max(1, duration / 25));
        checkin.setAudioKey(request.audioUrl());
        checkin.setErrorWords(request.errorWords());
        checkin.setScoreEstimated(1);
        checkin.setCommentStatus("PENDING");
        checkin.setCreatedAt(LocalDateTime.now());
        try {
            checkinMapper.insert(checkin);
        } catch (RuntimeException e) {
            quotaService.release(asrHold.id(), "保存打卡记录失败自动退回");
            throw e;
        }
        quotaService.bindBiz(asrHold.id(), checkin.getId());

        String asrMessage = null;
        checkin.setExpectedText(aiService.expectedFor(student));
        try {
            String transcript = asrService.transcribeUpload(checkin.getAudioKey());
            if (transcript == null || transcript.isBlank()) {
                checkin.setAsrStatus("FAILED");
                quotaService.release(asrHold.id(), "未识别到语音内容自动退回");
                asrMessage = "没有识别到语音内容，请靠近麦克风重新录一遍";
            } else {
                checkin.setTranscript(transcript);
                checkin.setAsrStatus("DONE");
                quotaService.settle(asrHold.id(), Math.max(1, duration), "asr", 0, 0, "打卡录音识别成功");
            }
        } catch (BizException e) {
            checkin.setAsrStatus("FAILED");
            quotaService.release(asrHold.id(), "录音识别失败自动退回");
            asrMessage = e.getMessage();
            log.warn("parent checkin asr failed: {}", e.getMessage());
        }

        // 转写结果必须先落库：AI 点评会按 id 重新读取打卡记录
        checkinMapper.updateById(checkin);

        Map<String, Object> ai = aiService.checkinComment(checkin.getId());
        checkin.setAiComment(Objects.toString(ai.get("draft"), ""));
        if (checkin.getScore() == null && ai.get("score") instanceof Number number) {
            checkin.setScore(Math.max(0, Math.min(100, number.intValue())));
        }
        if ((checkin.getErrorWords() == null || checkin.getErrorWords().isBlank())
                && ai.get("missing") instanceof List<?> list && !list.isEmpty()) {
            checkin.setErrorWords(list.stream().map(String::valueOf).limit(5).collect(Collectors.joining("、")));
        }
        checkinMapper.updateById(checkin);

        touchHabit(student);

        // 打卡完成加积分：按打卡记录 id 幂等
        try {
            pointsService.earnForCheckin(checkin.getOrgId(), checkin.getStudentId(), checkin.getId());
        } catch (Exception e) {
            log.warn("parent checkin points failed: {}", e.getMessage());
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("checkinId", checkin.getId());
        // AI 草稿与建议分只给老师确认用，未确认前不对家长下发
        result.put("commentStatus", checkin.getCommentStatus());
        result.put("asrMessage", asrMessage);
        result.put("transcript", checkin.getTranscript());
        return Result.ok(result);
    }

    @GetMapping("/feedbacks")
    public Result<List<Map<String, Object>>> feedbacks() {
        return Result.ok(feedbackViews(boundStudent().getId(), 50));
    }

    @GetMapping("/growth")
    public Result<Map<String, Object>> growth() {
        Long studentId = boundStudent().getId();
        List<GrowthMetric> metrics = growthMapper.selectList(new LambdaQueryWrapper<GrowthMetric>()
                .eq(GrowthMetric::getStudentId, studentId).orderByAsc(GrowthMetric::getRecordedAt));
        Map<String, Integer> latest = new LinkedHashMap<>();
        for (GrowthMetric metric : metrics) {
            latest.put(metric.getDimension(), metric.getScore());
        }
        List<Map<String, Object>> radar = DIM_LABELS.entrySet().stream().map(e -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("dimension", e.getKey());
            item.put("label", e.getValue());
            item.put("score", latest.getOrDefault(e.getKey(), 0));
            return item;
        }).toList();
        Map<LocalDate, List<GrowthMetric>> byDate = metrics.stream()
                .collect(Collectors.groupingBy(GrowthMetric::getRecordedAt, TreeMap::new, Collectors.toList()));
        List<Map<String, Object>> trend = new ArrayList<>();
        byDate.forEach((date, list) -> {
            Map<String, Object> point = new LinkedHashMap<>();
            point.put("date", date.toString());
            point.put("score", (int) Math.round(list.stream()
                    .mapToInt(GrowthMetric::getScore).average().orElse(0)));
            trend.add(point);
        });
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("radar", radar);
        result.put("trend", trend);
        result.put("term", metrics.isEmpty() ? "本学期" : metrics.get(0).getTerm());
        return Result.ok(result);
    }

    // ---------------- 我的相册 ----------------
    @GetMapping("/albums")
    public Result<List<Map<String, Object>>> albums() {
        Student student = boundStudent();
        // 只返回本人孩子的相册：孩子自己的内容 + 班级相册（未指定学员的），不再带出同班其他孩子的个人相册
        LambdaQueryWrapper<EduAlbumItem> query = new LambdaQueryWrapper<EduAlbumItem>()
                .eq(EduAlbumItem::getOrgId, UserContext.orgId())
                .and(w -> {
                    w.eq(EduAlbumItem::getStudentId, student.getId());
                    if (student.getClassId() != null) {
                        w.or(x -> x.isNull(EduAlbumItem::getStudentId)
                                .eq(EduAlbumItem::getClassId, student.getClassId()));
                    }
                })
                .orderByDesc(EduAlbumItem::getId)
                .last("limit 60");
        List<EduAlbumItem> items = albumMapper.selectList(query);
        EduClass clazz = student.getClassId() == null ? null : classMapper.selectById(student.getClassId());
        Map<Long, String> users = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getOrgId, UserContext.orgId())).stream()
                .collect(Collectors.toMap(SysUser::getId, SysUser::getName));
        // 同班其他孩子的姓名：历史相册标题里可能带着别的孩子名字，家长端统一换成本人孩子姓名
        List<String> classmateNames = student.getClassId() == null ? List.of()
                : studentMapper.selectList(new LambdaQueryWrapper<Student>()
                        .eq(Student::getOrgId, UserContext.orgId())
                        .eq(Student::getClassId, student.getClassId())
                        .ne(Student::getId, student.getId())).stream()
                .map(Student::getName).filter(Objects::nonNull).toList();
        return Result.ok(items.stream().map(item -> {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("id", item.getId());
            view.put("type", item.getType());
            view.put("url", item.getUrl());
            view.put("title", parentAlbumTitle(item, student, classmateNames));
            view.put("className", clazz == null ? "" : clazz.getName());
            view.put("studentName", student.getName());
            // 上传人（老师上传时记录的创建人），字段名保持不变
            view.put("teacherName", item.getCreatedBy() == null ? "" : users.getOrDefault(item.getCreatedBy(), ""));
            view.put("createdAt", item.getCreatedAt());
            return view;
        }).toList());
    }

    /**
     * 家长端相册标题统一按本人孩子生成，避免历史数据里带着同班其他孩子的姓名
     */
    private String parentAlbumTitle(EduAlbumItem item, Student student, List<String> classmateNames) {
        String name = student.getName() == null ? "孩子" : student.getName();
        String title = item.getTitle() == null ? "" : item.getTitle().trim();
        for (String classmate : classmateNames) {
            if (!classmate.isBlank() && title.contains(classmate)) {
                title = title.replace(classmate, name);
            }
        }
        if (title.isEmpty()) {
            return name + " 的课堂记录";
        }
        // 标题必须能对应到本人孩子，历史通用标题统一补上孩子姓名
        if (title.contains(name)) {
            return title;
        }
        return name + " 的" + title;
    }

    // ---------------- 缴费记录与课时 ----------------
    @GetMapping("/orders")
    public Result<Map<String, Object>> orders() {
        Student student = boundStudent();
        List<EduOrder> orders = orderMapper.selectList(new LambdaQueryWrapper<EduOrder>()
                .eq(EduOrder::getOrgId, UserContext.orgId())
                .eq(EduOrder::getStudentId, student.getId())
                .orderByDesc(EduOrder::getCreatedAt)
                .orderByDesc(EduOrder::getId)
                .last("limit 50"));
        BigDecimal paidTotal = BigDecimal.ZERO;
        BigDecimal unpaidTotal = BigDecimal.ZERO;
        List<EduRefund> studentRefunds = refundMapper.selectList(new LambdaQueryWrapper<EduRefund>()
                .eq(EduRefund::getOrgId, UserContext.orgId())
                .eq(EduRefund::getStudentId, student.getId())
                .orderByDesc(EduRefund::getId));
        Map<Long, EduRefund> latestRefundByOrder = new HashMap<>();
        for (EduRefund r : studentRefunds) {
            latestRefundByOrder.putIfAbsent(r.getOrderId(), r);
        }
        List<Map<String, Object>> items = new ArrayList<>();
        for (EduOrder order : orders) {
            BigDecimal net = nzMoney(order.getAmount()).subtract(nzMoney(order.getDiscount()));
            BigDecimal paid = nzMoney(order.getPaid());
            BigDecimal refunded = nzMoney(order.getRefunded());
            boolean active = !"CANCELLED".equals(order.getStatus()) && !"REFUNDED".equals(order.getStatus());
            if (active) {
                paidTotal = paidTotal.add(paid);
                unpaidTotal = unpaidTotal.add(net.subtract(paid).max(BigDecimal.ZERO));
            }
            EduRefund latestRefund = latestRefundByOrder.get(order.getId());
            boolean refundActive = latestRefund != null && List.of("PENDING", "APPROVED", "PROCESSING", "FAILED", "ABNORMAL")
                    .contains(latestRefund.getStatus());
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", order.getId());
            item.put("orderNo", order.getOrderNo());
            item.put("courseName", order.getCourseName());
            item.put("type", order.getType());
            item.put("lessons", order.getLessons() == null ? 0 : order.getLessons());
            item.put("amount", net.setScale(2, RoundingMode.HALF_UP));
            item.put("paid", paid.setScale(2, RoundingMode.HALF_UP));
            item.put("refunded", refunded.setScale(2, RoundingMode.HALF_UP));
            item.put("unpaid", net.subtract(paid).max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP));
            item.put("payMethod", order.getPayMethod());
            item.put("status", order.getStatus());
            item.put("pricingMode", order.getPricingMode());
            // 家长自助取消：0 实收、未终结、课时未消耗的订单可取消（后端还会校验名额与课时）
            item.put("cancellable", paid.compareTo(BigDecimal.ZERO) <= 0
                    && !"CANCELLED".equals(order.getStatus()) && !"REFUNDED".equals(order.getStatus()));
            // 家长申请退费：有剩余实收、订单未终结、没有进行中的退费申请
            boolean refundable = paid.subtract(refunded).compareTo(BigDecimal.ZERO) > 0
                    && !"CANCELLED".equals(order.getStatus()) && !"REFUNDED".equals(order.getStatus())
                    && !refundActive;
            item.put("refundable", refundable);
            item.put("refundActive", refundActive);
            item.put("refundStatus", latestRefund == null ? null : latestRefund.getStatus());
            item.put("refundReason", latestRefund == null ? null : latestRefund.getReason());
            item.put("paidAt", order.getPaidAt());
            item.put("createdAt", order.getCreatedAt());
            items.add(item);
        }
        List<LessonHourLog> logs = hourLogMapper.selectList(new LambdaQueryWrapper<LessonHourLog>()
                .eq(LessonHourLog::getOrgId, UserContext.orgId())
                .eq(LessonHourLog::getStudentId, student.getId())
                .orderByDesc(LessonHourLog::getId)
                .last("limit 20"));

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("orderCount", items.size());
        summary.put("paidTotal", paidTotal.setScale(2, RoundingMode.HALF_UP));
        summary.put("unpaidTotal", unpaidTotal.setScale(2, RoundingMode.HALF_UP));

        Map<String, Object> hours = new LinkedHashMap<>();
        hours.put("total", nz(student.getTotalLessons()));
        hours.put("used", nz(student.getUsedLessons()));
        hours.put("remaining", Math.max(0, nz(student.getTotalLessons()) - nz(student.getUsedLessons())));
        hours.put("expireDate", student.getEnrollEndDate());

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("summary", summary);
        result.put("hours", hours);
        result.put("items", items);
        result.put("refundPolicy", refundPolicyService.get(UserContext.orgId()));
        result.put("logs", logs.stream().map(log -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", log.getId());
            row.put("type", log.getType());
            row.put("hours", log.getHours());
            row.put("balanceAfter", log.getBalanceAfter());
            row.put("remark", log.getRemark());
            row.put("createdAt", log.getCreatedAt());
            return row;
        }).toList());
        return Result.ok(result);
    }

    /**
     * 家长自助取消未开课、未消耗课时的报名单（0 元网报单）：
     * 取消后回收课时、释放班级名额、关闭待办；已有实收必须联系校区走退费。
     */
    @PostMapping("/orders/{id}/cancel")
    public Result<Map<String, Object>> cancelOrder(@PathVariable Long id) {
        Student student = boundStudent();
        EduOrder order = orderMapper.selectById(id);
        if (order == null || !Objects.equals(order.getOrgId(), UserContext.orgId())) {
            throw new BizException(404, "订单不存在");
        }
        if (!Objects.equals(order.getStudentId(), student.getId())) {
            throw new BizException(403, "只能取消自己孩子的报名");
        }
        Map<String, Object> result = enrollmentService.cancelUnpaidOrder(order, UserContext.userId());
        // 商城班期订单：家长取消后立刻释放锁定的座位
        result.put("releasedSeats", shopSeatService.releaseByOrder(order.getId(), "家长取消未支付订单"));
        return Result.ok(result);
    }

    /**
     * 家长在线申请退费（退订）：按剩余课时试算金额生成 PENDING 退费单，等待校区审批；
     * 受机构退费政策（是否开放、支付后可申请天数、原因最少字数）约束，同一订单不能重复申请。
     */
    @PostMapping("/orders/{id}/refund")
    public Result<Map<String, Object>> applyRefund(@PathVariable Long id,
                                                   @RequestBody(required = false) Map<String, Object> body) {
        Student student = boundStudent();
        EduOrder order = orderMapper.selectById(id);
        if (order == null || !Objects.equals(order.getOrgId(), UserContext.orgId())) {
            throw new BizException(404, "订单不存在");
        }
        if (!Objects.equals(order.getStudentId(), student.getId())) {
            throw new BizException(403, "只能为自己孩子的订单申请退费");
        }
        if ("CANCELLED".equals(order.getStatus()) || "REFUNDED".equals(order.getStatus())) {
            throw new BizException(400, "该订单已取消或已退费，不能重复申请");
        }
        BigDecimal paid = nzMoney(order.getPaid());
        BigDecimal refunded = nzMoney(order.getRefunded());
        if (paid.subtract(refunded).compareTo(BigDecimal.ZERO) <= 0) {
            throw new BizException(400, "该订单没有可退金额，请联系校区老师");
        }
        long activeCount = refundMapper.selectCount(new LambdaQueryWrapper<EduRefund>()
                .eq(EduRefund::getOrgId, UserContext.orgId())
                .eq(EduRefund::getOrderId, order.getId())
                .in(EduRefund::getStatus, List.of("PENDING", "APPROVED", "PROCESSING", "FAILED", "ABNORMAL")));
        if (activeCount > 0) {
            throw new BizException(400, "该订单已有进行中的退费申请，请联系校区老师处理");
        }
        Map<String, Object> policy = refundPolicyService.get(UserContext.orgId());
        if (Boolean.FALSE.equals(policy.get("parentApplyEnabled"))) {
            throw new BizException(403, "当前校区未开放家长在线申请退费，请联系校区老师");
        }
        int maxDays = policy.get("maxDays") instanceof Number n ? n.intValue() : 0;
        if (maxDays > 0) {
            LocalDateTime base = order.getPaidAt() != null ? order.getPaidAt() : order.getCreatedAt();
            if (base != null && base.plusDays(maxDays).isBefore(LocalDateTime.now())) {
                throw new BizException(400, "已超过可申请退费期限（支付后 " + maxDays + " 天内可申请），请联系校区老师");
            }
        }
        String reason = body == null || body.get("reason") == null ? "" : String.valueOf(body.get("reason")).trim();
        int minLen = policy.get("minReasonLength") instanceof Number n ? Math.max(1, n.intValue()) : 2;
        if (reason.length() < minLen) {
            throw new BizException(400, "请填写退费原因（不少于 " + minLen + " 个字）");
        }
        if (reason.length() > 200) {
            reason = reason.substring(0, 200);
        }
        Map<String, Object> quote = enrollmentService.refundQuote(order);
        BigDecimal amount = quote.get("suggestedAmount") instanceof BigDecimal b ? b
                : new BigDecimal(String.valueOf(quote.get("suggestedAmount") == null ? "0" : quote.get("suggestedAmount")));
        int lessons = quote.get("remainingLessons") instanceof Number n ? n.intValue() : 0;
        if (amount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new BizException(400, "当前订单没有可退金额，请联系校区老师");
        }
        BigDecimal maxRefundable = paid.subtract(refunded);
        if (amount.compareTo(maxRefundable) > 0) {
            amount = maxRefundable;
        }
        EduRefund refund = new EduRefund();
        refund.setOrgId(UserContext.orgId());
        refund.setOrderId(order.getId());
        refund.setOrderNo(order.getOrderNo());
        refund.setStudentId(order.getStudentId());
        refund.setStudentName(student.getName());
        refund.setAmount(amount);
        refund.setAppliedAmount(amount);
        refund.setLessons(lessons);
        refund.setReason(reason);
        refund.setStatus("PENDING");
        refund.setApplicantId(UserContext.userId());
        refund.setCreatedAt(LocalDateTime.now());
        com.qiming.ai.service.MonthCloseService.RefundAttribution attribution =
                monthCloseService.resolveRefundAttribution(order);
        refund.setSourceMonth(attribution.sourceMonth());
        refund.setEntryMonth(attribution.entryMonth());
        refund.setIsAdjustment(attribution.adjustment() ? 1 : 0);
        refundMapper.insert(refund);
        todoService.createIfAbsent(refund.getOrgId(), order.getCampusId(), "REFUND_APPLY",
                "家长申请退费：" + (order.getOrderNo() == null ? order.getId() : order.getOrderNo()),
                "学员 " + student.getName() + " 申请退费 ￥" + amount.setScale(2, RoundingMode.HALF_UP).toPlainString()
                        + " / " + lessons + " 课时，原因：" + reason + "。请到收费与课时 → 退费台账审批。",
                "REFUND", refund.getId(), null, LocalDateTime.now().plusDays(2));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", refund.getId());
        result.put("status", refund.getStatus());
        result.put("amount", amount.setScale(2, RoundingMode.HALF_UP));
        result.put("lessons", lessons);
        result.put("message", "退费申请已提交，等待校区审核");
        return Result.ok(result);
    }

    // ---------------- 图文课程 ----------------
    @GetMapping("/contents")
    public Result<List<Map<String, Object>>> contents() {
        Student student = boundStudent();
        Course course = courseOf(student);
        if (course == null) {
            return Result.ok(List.of());
        }
        List<ContentPack> packs = contentPackMapper.selectList(new LambdaQueryWrapper<ContentPack>()
                .eq(ContentPack::getOrgId, UserContext.orgId())
                .eq(ContentPack::getCourseId, course.getId())
                .eq(ContentPack::getStatus, "PUBLISHED")
                .orderByDesc(ContentPack::getPublishedAt).orderByDesc(ContentPack::getId)
                .last("limit 30"));
        return Result.ok(packs.stream().map(this::packView).toList());
    }

    @GetMapping("/contents/{id}")
    public Result<Map<String, Object>> content(@PathVariable Long id) {
        Student student = boundStudent();
        Course course = courseOf(student);
        ContentPack pack = contentPackMapper.selectById(id);
        if (pack == null || !Objects.equals(pack.getOrgId(), UserContext.orgId())
                || !"PUBLISHED".equals(pack.getStatus())
                || course == null || !Objects.equals(pack.getCourseId(), course.getId())) {
            throw new BizException("课程内容不存在或还未发布");
        }
        return Result.ok(packView(pack));
    }

    // ---------------- AI 交互测验 ----------------
    @GetMapping("/quizzes")
    public Result<List<Map<String, Object>>> quizzes() {
        Student student = boundStudent();
        Course course = courseOf(student);
        if (course == null) {
            return Result.ok(List.of());
        }
        List<Quiz> quizzes = quizMapper.selectList(new LambdaQueryWrapper<Quiz>()
                .eq(Quiz::getOrgId, UserContext.orgId())
                .eq(Quiz::getCourseId, course.getId())
                .eq(Quiz::getStatus, "PUBLISHED")
                .orderByDesc(Quiz::getPublishedAt).orderByDesc(Quiz::getId)
                .last("limit 30"));
        Map<Long, Integer> lastScores = new LinkedHashMap<>();
        List<Checkin> quizCheckins = checkinMapper.selectList(new LambdaQueryWrapper<Checkin>()
                .eq(Checkin::getStudentId, student.getId())
                .eq(Checkin::getMode, "QUIZ")
                .isNotNull(Checkin::getQuizId)
                .orderByDesc(Checkin::getId).last("limit 100"));
        for (Checkin checkin : quizCheckins) {
            lastScores.putIfAbsent(checkin.getQuizId(), checkin.getScore());
        }
        return Result.ok(quizzes.stream().map(quiz -> {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("id", quiz.getId());
            view.put("type", quiz.getType());
            view.put("typeLabel", typeLabel(quiz.getType()));
            view.put("title", quiz.getTitle());
            view.put("unitName", quiz.getUnitName());
            view.put("publishedAt", quiz.getPublishedAt());
            view.put("questionCount", readQuestions(quiz.getQuestionsJson()).size());
            view.put("lastScore", lastScores.get(quiz.getId()));
            return view;
        }).toList());
    }

    @GetMapping("/quizzes/{id}")
    public Result<Map<String, Object>> quizDetail(@PathVariable Long id) {
        Student student = boundStudent();
        Course course = courseOf(student);
        Quiz quiz = quizMapper.selectById(id);
        if (quiz == null || !Objects.equals(quiz.getOrgId(), UserContext.orgId())
                || !"PUBLISHED".equals(quiz.getStatus())
                || course == null || !Objects.equals(course.getId(), quiz.getCourseId())) {
            throw new BizException("测验不存在或还未发布");
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", quiz.getId());
        result.put("type", quiz.getType());
        result.put("title", quiz.getTitle());
        result.put("unitName", quiz.getUnitName());
        List<Map<String, Object>> questions = withFallbackOptions(
                readQuestions(quiz.getQuestionsJson()), quiz.getType());
        result.put("questions", publicQuestions(questions, quiz.getType()));
        return Result.ok(result);
    }

    private static final List<String> FALLBACK_OPTIONS = List.of(
            "apple", "school", "happy", "friend", "book", "water", "music", "family");
    private static final List<String> GENERIC_OPTIONS = List.of(
            "按老师示范的步骤完成", "先观察再动手", "完成后自己检查一遍", "遇到问题先跳过");

    /**
     * 早期的测验没有选项，这里按同组答案补全选项，保证家长端可以直接选择作答
     */
    private List<Map<String, Object>> withFallbackOptions(List<Map<String, Object>> questions, String type) {
        boolean choice = "CHOICE".equals(type);
        if (!"DICTATION".equals(type) && !"SENTENCE".equals(type) && !choice) {
            return questions;
        }
        List<String> fallbacks = choice ? GENERIC_OPTIONS : FALLBACK_OPTIONS;
        List<String> pool = new ArrayList<>();
        for (Map<String, Object> question : questions) {
            String value = textOf(question.get("word") != null ? question.get("word") : question.get("answer"));
            if (!value.isBlank() && !pool.contains(value)) {
                pool.add(value);
            }
        }
        for (Map<String, Object> question : questions) {
            if (stringList(question.get("options")).size() >= 2) {
                continue;
            }
            String correct = textOf(question.get("word") != null
                    ? question.get("word") : question.get("answer"));
            if (correct.isBlank()) {
                continue;
            }
            List<String> options = new ArrayList<>();
            options.add(correct);
            for (String value : pool) {
                if (options.size() >= 4) {
                    break;
                }
                if (!value.equalsIgnoreCase(correct)) {
                    options.add(value);
                }
            }
            for (String value : fallbacks) {
                if (options.size() >= 4) {
                    break;
                }
                if (!value.equalsIgnoreCase(correct) && options.stream().noneMatch(value::equalsIgnoreCase)) {
                    options.add(value);
                }
            }
            question.put("options", options);
        }
        return questions;
    }

    public record QuizGenerateRequest(String type) {
    }

    @PostMapping("/quizzes/generate")
    public Result<Map<String, Object>> generateQuiz(@RequestBody(required = false) QuizGenerateRequest request) {
        Student student = boundStudent();
        Course course = courseOf(student);
        if (course == null) {
            throw new BizException("孩子所在班级还没有绑定课程，请联系校区老师");
        }
        Material material = latestMaterial(course.getId());
        if (material == null) {
            throw new BizException("老师还没有上传该课程的教材，暂时无法生成测验");
        }
        String type = request == null ? "DICTATION" : request.type();
        Map<String, Object> generated = aiService.generateQuiz(course, material, type);
        Quiz quiz = new Quiz();
        quiz.setOrgId(UserContext.orgId());
        quiz.setCourseId(course.getId());
        quiz.setMaterialId(material.getId());
        quiz.setType(String.valueOf(generated.get("type")));
        quiz.setTitle(String.valueOf(generated.get("title")));
        quiz.setQuestionsJson(writeJson(generated.get("questions")));
        quiz.setStatus("ADHOC");
        quiz.setCreatedAt(LocalDateTime.now());
        quizMapper.insert(quiz);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", quiz.getId());
        result.put("type", quiz.getType());
        result.put("title", quiz.getTitle());
        result.put("courseName", course.getName());
        result.put("questions", publicQuestions(generated.get("questions"), quiz.getType()));
        return Result.ok(result);
    }

    public record QuizSubmitRequest(List<String> answers, List<Integer> scores) {
    }

    public record VoiceScoreRequest(Integer index, String transcript) {
    }

    /**
     * 语音问答逐题评分：AI 直接判断说得对不对并给分，不向前端返回转写文本
     */
    @PostMapping("/quizzes/{id}/voice-score")
    public Result<Map<String, Object>> voiceScore(@PathVariable Long id,
                                                  @RequestBody(required = false) VoiceScoreRequest request) {
        Student student = boundStudent();
        Quiz quiz = requirePublishedQuiz(id, student);
        if (!"QA".equals(quiz.getType())) {
            throw new BizException("只有语音问答题支持语音评分");
        }
        List<Map<String, Object>> questions = readQuestions(quiz.getQuestionsJson());
        int index = request == null || request.index() == null ? 0 : request.index();
        if (index < 0 || index >= questions.size()) {
            throw new BizException("题目不存在，请刷新后重试");
        }
        Map<String, Object> question = questions.get(index);
        Map<String, Object> scored = aiService.voiceQaScore(
                textOf(question.get("question")),
                textOf(question.get("sample")),
                stringList(question.get("keywords")),
                request == null ? "" : request.transcript());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("index", index);
        result.put("total", questions.size());
        result.put("correct", scored.get("correct"));
        result.put("score", scored.get("score"));
        result.put("comment", scored.get("comment"));
        return Result.ok(result);
    }

    /**
     * 语音问答：上传录音后由豆包语音识别转写，再由 AI 判断答得对不对
     */
    @PostMapping("/quizzes/{id}/voice-score-audio")
    public Result<Map<String, Object>> voiceScoreAudio(@PathVariable Long id,
                                                       @RequestParam("file") MultipartFile file,
                                                       @RequestParam(value = "index", defaultValue = "0") Integer index) {
        Student student = boundStudent();
        Quiz quiz = requirePublishedQuiz(id, student);
        if (!"QA".equals(quiz.getType())) {
            throw new BizException("只有语音问答题支持语音评分");
        }
        List<Map<String, Object>> questions = readQuestions(quiz.getQuestionsJson());
        if (index == null || index < 0 || index >= questions.size()) {
            throw new BizException("题目不存在，请刷新后重试");
        }
        if (file == null || file.isEmpty()) {
            throw new BizException("没有录到声音，请重新录一遍");
        }
        String name = file.getOriginalFilename() == null ? "" : file.getOriginalFilename().toLowerCase();
        String format = name.endsWith(".wav") ? "wav" : name.endsWith(".mp3") ? "mp3"
                : name.endsWith(".ogg") ? "ogg" : name.endsWith(".m4a") ? "m4a" : "webm";
        // 语音问答录音：按文件大小估算秒数做冻结，超额直接拦截；识别失败自动退回
        double estimatedSeconds = Math.max(5.0, Math.min(300.0, file.getSize() / 6000.0));
        com.qiming.ai.service.AiQuotaService.Hold asrHold = quotaService.begin(UserContext.orgId(),
                UserContext.userId(), "asr_transcribe", estimatedSeconds, "QUIZ", null);
        String transcript;
        try {
            transcript = asrService.transcribe(file.getBytes(), format);
        } catch (Exception e) {
            quotaService.release(asrHold.id(), "语音识别失败自动退回");
            if (e instanceof BizException biz) {
                throw biz;
            }
            throw new BizException(502, "语音识别失败，请重新录一遍");
        }
        if (transcript == null || transcript.isBlank()) {
            quotaService.release(asrHold.id(), "未识别到语音内容自动退回");
            throw new BizException("没有听清，请靠近麦克风再说一次");
        }
        quotaService.settle(asrHold.id(), estimatedSeconds, "asr", 0, 0, "语音问答录音识别成功");
        Map<String, Object> question = questions.get(index);
        Map<String, Object> scored = aiService.voiceQaScore(
                textOf(question.get("question")),
                textOf(question.get("sample")),
                stringList(question.get("keywords")),
                transcript);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("index", index);
        result.put("total", questions.size());
        result.put("correct", scored.get("correct"));
        result.put("score", scored.get("score"));
        result.put("comment", scored.get("comment"));
        result.put("heard", transcript);
        return Result.ok(result);
    }

    @PostMapping("/quizzes/{id}/submit")
    public Result<Map<String, Object>> submitQuiz(@PathVariable Long id,
                                                  @RequestBody(required = false) QuizSubmitRequest request) {
        Student student = boundStudent();
        Quiz quiz = requirePublishedQuiz(id, student);
        List<Map<String, Object>> questions = readQuestions(quiz.getQuestionsJson());
        if (questions.isEmpty()) {
            throw new BizException("测验题目为空，请重新生成");
        }
        List<String> answers = request == null || request.answers() == null
                ? List.of() : request.answers();
        List<Integer> scores = request == null || request.scores() == null
                ? List.of() : request.scores();

        boolean qa = "QA".equals(quiz.getType());
        int correct = 0;
        int voiceTotal = 0;
        int voiceCount = 0;
        List<Map<String, Object>> details = new ArrayList<>();
        List<String> wrong = new ArrayList<>();
        for (int i = 0; i < questions.size(); i++) {
            Map<String, Object> question = questions.get(i);
            String answer = i < answers.size() ? answers.get(i) : "";
            Integer voiceScore = i < scores.size() ? scores.get(i) : null;
            Map<String, Object> detail = new LinkedHashMap<>();
            boolean ok;
            String expected;
            if (qa) {
                List<String> keywords = stringList(question.get("keywords"));
                expected = textOf(question.get("sample"));
                detail.put("question", textOf(question.get("question")));
                if (voiceScore != null && voiceScore >= 0) {
                    ok = voiceScore >= 60;
                    voiceTotal += voiceScore;
                    voiceCount++;
                    detail.put("voiceScore", voiceScore);
                    detail.put("answer", "语音作答");
                } else {
                    ok = !normalize(answer).isEmpty() && (keywords.isEmpty()
                            || hitRatio(answer, keywords) >= 0.5);
                    detail.put("answer", answer.isBlank() ? "未作答" : "语音作答");
                }
            } else if ("JUDGE".equals(quiz.getType())) {
                boolean expectedValue = Boolean.parseBoolean(
                        String.valueOf(question.get("answer") == null ? "true" : question.get("answer")).trim());
                String value = normalize(answer);
                boolean answeredTrue = "true".equalsIgnoreCase(value) || "1".equals(value)
                        || "对".equals(value) || "正确".equals(value);
                boolean answeredFalse = "false".equalsIgnoreCase(value) || "0".equals(value)
                        || "错".equals(value) || "错误".equals(value);
                expected = expectedValue ? "对" : "错";
                ok = expectedValue ? answeredTrue : answeredFalse;
                detail.put("question", textOf(question.get("question")));
                detail.put("answer", answer.isBlank() ? "未作答" : answeredTrue ? "对" : answeredFalse ? "错" : answer);
            } else if ("PRACTICE".equals(quiz.getType())) {
                expected = "已完成";
                String value = normalize(answer);
                ok = !value.isEmpty() && !"skip".equalsIgnoreCase(value) && !"未完成".equals(value);
                detail.put("question", textOf(question.get("task")));
                detail.put("answer", ok ? "已完成" : "未完成");
            } else {
                // 选择题按正确选项判分，兼容早期没有 options 的旧题目
                List<String> options = stringList(question.get("options"));
                Integer answerIndex = intOf(question.get("answerIndex"));
                String optionAnswer = answerIndex != null && answerIndex >= 0 && answerIndex < options.size()
                        ? options.get(answerIndex) : null;
                if ("SENTENCE".equals(quiz.getType())) {
                    expected = optionAnswer != null ? optionAnswer : textOf(question.get("answer"));
                    detail.put("question", textOf(question.get("sentence")));
                } else if ("CHOICE".equals(quiz.getType())) {
                    expected = optionAnswer != null ? optionAnswer : textOf(question.get("answer"));
                    detail.put("question", textOf(question.get("question")));
                } else {
                    expected = optionAnswer != null ? optionAnswer : textOf(question.get("word"));
                    detail.put("question", "听发音选单词：" + textOf(question.get("hint")));
                }
                ok = !normalize(answer).isEmpty() && normalize(answer).equals(normalize(expected));
                detail.put("answer", answer.isBlank() ? "未作答" : answer);
            }
            if (ok) {
                correct++;
            } else if (!expected.isEmpty()) {
                wrong.add(expected);
            }
            detail.put("expected", expected);
            detail.put("correct", ok);
            details.add(detail);
        }

        int score = qa && voiceCount > 0 && voiceCount == questions.size()
                ? (int) Math.round(voiceTotal * 1.0 / voiceCount)
                : (int) Math.round(correct * 100.0 / questions.size());
        String aiComment = aiService.quizComment(student, quiz.getTitle(), score, wrong);

        Checkin checkin = new Checkin();
        checkin.setOrgId(student.getOrgId());
        checkin.setStudentId(student.getId());
        checkin.setCheckinDate(LocalDate.now());
        checkin.setType("QUIZ");
        checkin.setMode("QUIZ");
        checkin.setQuizId(quiz.getId());
        checkin.setQuizTitle(quiz.getTitle());
        checkin.setQuizJson(writeJson(publicQuestions(questions, quiz.getType())));
        checkin.setAnswersJson(writeJson(answers));
        checkin.setDurationSec(0);
        checkin.setSpeakCount(answers.size());
        checkin.setScore(score);
        checkin.setErrorWords(wrong.isEmpty() ? null : clip(String.join(",", wrong), 255));
        checkin.setScoreEstimated(1);
        checkin.setAiComment(aiComment);
        checkin.setCommentStatus("PENDING");
        checkin.setCreatedAt(LocalDateTime.now());
        checkinMapper.insert(checkin);
        touchHabit(student);
        // 家长完成课后测评后回写任务状态与成绩，老师端和续费支撑能看到结果
        assessmentService.markDone(student.getOrgId(), student.getId(), quiz.getId(), score, checkin.getId());
        // 错题自动沉淀到学员错题本：同一份测评只沉淀一次，重复提交不会累加错误次数
        try {
            wrongbookService.recordQuiz(student.getOrgId(), student.getId(), quiz.getId(),
                    quiz.getType(), quiz.getUnitName(), details);
        } catch (Exception e) {
            log.warn("quiz wrongbook record failed: {}", e.getMessage());
        }
        // 测评打卡同样算打卡积分，按打卡记录 id 幂等
        try {
            pointsService.earnForCheckin(checkin.getOrgId(), checkin.getStudentId(), checkin.getId());
        } catch (Exception e) {
            log.warn("quiz checkin points failed: {}", e.getMessage());
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("checkinId", checkin.getId());
        result.put("title", quiz.getTitle());
        result.put("score", score);
        result.put("correctCount", correct);
        result.put("total", questions.size());
        result.put("details", details);
        // 测评点评同样要老师确认后才对家长可见，这里只回客观得分与逐题结果
        result.put("commentStatus", checkin.getCommentStatus());
        return Result.ok(result);
    }

    private Quiz requirePublishedQuiz(Long id, Student student) {
        Quiz quiz = quizMapper.selectById(id);
        if (quiz == null || !Objects.equals(quiz.getOrgId(), UserContext.orgId())) {
            throw new BizException("测验不存在，请重新生成");
        }
        Course course = courseOf(student);
        if (course == null || !Objects.equals(course.getId(), quiz.getCourseId())) {
            throw new BizException("该测验不属于孩子所在课程");
        }
        if ("DRAFT".equals(quiz.getStatus()) || "OFFLINE".equals(quiz.getStatus())) {
            throw new BizException("该测验还未发布或已下线，请刷新页面");
        }
        return quiz;
    }

    private static int nz(Integer value) {
        return value == null ? 0 : value;
    }

    private static BigDecimal nzMoney(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    private Integer intOf(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(value).trim());
        } catch (Exception e) {
            return null;
        }
    }

    private String typeLabel(String type) {
        return com.qiming.ai.common.SubjectProfile.quizTypeLabel(type);
    }

    private Course courseOf(Student student) {
        if (student.getClassId() == null) {
            return null;
        }
        EduClass clazz = classMapper.selectById(student.getClassId());
        if (clazz == null || clazz.getCourseId() == null) {
            return null;
        }
        Course course = courseMapper.selectById(clazz.getCourseId());
        return course == null || !Objects.equals(course.getOrgId(), UserContext.orgId()) ? null : course;
    }

    private Material latestMaterial(Long courseId) {
        return materialMapper.selectOne(new LambdaQueryWrapper<Material>()
                .eq(Material::getOrgId, UserContext.orgId())
                .eq(Material::getCourseId, courseId)
                .eq(Material::getStatus, "READY")
                .orderByDesc(Material::getId).last("limit 1"));
    }

    private Map<String, Object> packView(ContentPack pack) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", pack.getId());
        view.put("title", pack.getTitle());
        view.put("intro", pack.getIntro());
        view.put("unitName", pack.getUnitName());
        view.put("publishedAt", pack.getPublishedAt());
        Course course = pack.getCourseId() == null ? null : courseMapper.selectById(pack.getCourseId());
        view.put("courseName", course == null ? "" : course.getName());
        view.put("blocks", readBlocks(pack.getBlocksJson()));
        return view;
    }

    private List<Map<String, Object>> publicQuestions(Object questions, String type) {
        List<Map<String, Object>> result = new ArrayList<>();
        if (!(questions instanceof List<?> list)) {
            return result;
        }
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> map)) {
                continue;
            }
            Map<String, Object> question = new LinkedHashMap<>();
            if ("SENTENCE".equals(type)) {
                question.put("sentence", map.get("sentence"));
                question.put("hint", map.get("hint"));
                question.put("options", mcqOptions(map));
            } else if ("QA".equals(type)) {
                question.put("question", map.get("question"));
            } else if ("CHOICE".equals(type)) {
                question.put("question", map.get("question"));
                question.put("hint", map.get("hint"));
                question.put("options", mcqOptions(map));
            } else if ("JUDGE".equals(type)) {
                question.put("question", map.get("question"));
                question.put("hint", map.get("hint"));
            } else if ("PRACTICE".equals(type)) {
                question.put("task", map.get("task"));
                question.put("tip", map.get("tip"));
            } else {
                question.put("word", map.get("word"));
                question.put("hint", map.get("hint"));
                question.put("options", mcqOptions(map));
            }
            result.add(question);
        }
        return result;
    }

    /**
     * 选择题只下发选项，不下发正确答案下标
     */
    private List<String> mcqOptions(Map<?, ?> question) {
        List<String> options = stringList(question.get("options"));
        return options.size() >= 2 ? options : List.of();
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> readQuestions(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            Object value = objectMapper.readValue(json, Object.class);
            if (value instanceof List<?> list) {
                return list.stream().filter(item -> item instanceof Map)
                        .map(item -> (Map<String, Object>) item).toList();
            }
        } catch (Exception e) {
            log.warn("quiz questions parse failed: {}", e.getMessage());
        }
        return List.of();
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> readBlocks(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            Object value = objectMapper.readValue(json, Object.class);
            if (value instanceof List<?> list) {
                return list.stream().filter(item -> item instanceof Map)
                        .map(item -> (Map<String, Object>) item).toList();
            }
        } catch (Exception e) {
            log.warn("content pack blocks parse failed: {}", e.getMessage());
        }
        return List.of();
    }

    private List<String> stringList(Object value) {
        if (value instanceof List<?> list) {
            return list.stream().filter(Objects::nonNull).map(String::valueOf)
                    .map(String::trim).filter(s -> !s.isBlank()).toList();
        }
        return List.of();
    }

    private String textOf(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private String normalize(String value) {
        if (value == null) {
            return "";
        }
        return value.toLowerCase().replaceAll("[^a-z0-9]", "");
    }

    private double hitRatio(String answer, List<String> keywords) {
        String normalized = normalize(answer);
        if (normalized.isEmpty()) {
            return 0;
        }
        long hit = keywords.stream().map(this::normalize).filter(k -> !k.isEmpty() && normalized.contains(k)).count();
        return keywords.isEmpty() ? 0 : hit * 1.0 / keywords.size();
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new BizException(500, "测验保存失败");
        }
    }

    private String clip(String text, int max) {
        return text == null || text.length() <= max ? text : text.substring(0, max);
    }

    private Student boundStudent() {
        SysUser user = userMapper.selectById(UserContext.userId());
        if (user == null || !"PARENT".equals(user.getRole()) || user.getStudentId() == null) {
            throw new BizException(403, "家长账号未绑定学员，请联系校区");
        }
        Student student = studentMapper.selectById(user.getStudentId());
        if (student == null || !Objects.equals(student.getOrgId(), UserContext.orgId())) {
            throw new BizException("学员不存在，请联系校区");
        }
        return student;
    }

    private List<Map<String, Object>> checkinViews(Long studentId, int limit) {
        // 家长要看自己的全部打卡：待老师点评的记录也要显示（点评状态置为待点评），
        // 只返回已确认会让历史记录看起来丢失，与课后反馈里的测验成绩对不上
        List<Checkin> checkins = checkinMapper.selectList(new LambdaQueryWrapper<Checkin>()
                .eq(Checkin::getStudentId, studentId)
                .orderByDesc(Checkin::getCheckinDate).orderByDesc(Checkin::getId)
                .last("limit " + Math.max(1, limit)));
        return checkins.stream().map(c -> {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("id", c.getId());
            view.put("checkinDate", c.getCheckinDate());
            view.put("type", c.getType());
            view.put("mode", c.getMode());
            view.put("quizId", c.getQuizId());
            view.put("quizTitle", c.getQuizTitle());
            view.put("durationSec", c.getDurationSec());
            view.put("speakCount", c.getSpeakCount());
            // AI 评分与点评在老师确认前只是草稿：待确认阶段不向家长下发分数与正文，避免家长误把草稿分当真
            boolean confirmed = "CONFIRMED".equals(c.getCommentStatus());
            view.put("score", confirmed ? c.getScore() : null);
            view.put("errorWords", c.getErrorWords());
            view.put("audioKey", c.getAudioKey());
            view.put("aiComment", confirmed ? c.getAiComment() : null);
            view.put("teacherComment", confirmed ? c.getTeacherComment() : null);
            view.put("commentStatus", c.getCommentStatus());
            view.put("transcript", c.getTranscript());
            view.put("asrStatus", c.getAsrStatus());
            view.put("createdAt", c.getCreatedAt());
            return view;
        }).toList();
    }

    private List<Map<String, Object>> feedbackViews(Long studentId, int limit) {
        List<Feedback> feedbacks = feedbackMapper.selectList(new LambdaQueryWrapper<Feedback>()
                .eq(Feedback::getStudentId, studentId)
                .eq(Feedback::getStatus, "SENT")
                .orderByDesc(Feedback::getFeedbackDate).orderByDesc(Feedback::getId)
                .last("limit " + Math.max(1, limit)));
        return feedbacks.stream().map(f -> {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("id", f.getId());
            view.put("feedbackDate", f.getFeedbackDate());
            view.put("draftShort", f.getDraftShort());
            view.put("draftLong", f.getDraftLong());
            view.put("sentAt", f.getSentAt());
            return view;
        }).toList();
    }

    /**
     * 家长打卡计入连续打卡天数与最近学习日期
     */
    private void touchHabit(Student student) {
        LocalDate today = LocalDate.now();
        LocalDate last = student.getLastStudyDate();
        if (last != null && last.equals(today)) {
            return;
        }
        int days = last != null && last.equals(today.minusDays(1))
                ? (student.getContinueSignDays() == null ? 0 : student.getContinueSignDays()) + 1
                : 1;
        student.setContinueSignDays(days);
        student.setLastStudyDate(today);
        studentMapper.updateById(student);
    }
}
