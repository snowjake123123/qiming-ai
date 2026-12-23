package com.qiming.ai.job;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.qiming.ai.entity.AiQuota;
import com.qiming.ai.entity.EduClass;
import com.qiming.ai.entity.EduOrder;
import com.qiming.ai.entity.HourPackage;
import com.qiming.ai.entity.LessonHourLog;
import com.qiming.ai.entity.Renewal;
import com.qiming.ai.entity.Student;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.AiQuotaMapper;
import com.qiming.ai.mapper.EduClassMapper;
import com.qiming.ai.mapper.EduOrderMapper;
import com.qiming.ai.mapper.HourPackageMapper;
import com.qiming.ai.mapper.LessonHourLogMapper;
import com.qiming.ai.mapper.RenewalMapper;
import com.qiming.ai.mapper.StudentMapper;
import com.qiming.ai.mapper.SysUserMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 每日维护：AI 积分到期自动归零、按课时/到期日自动生成续费任务、课包到期作废与提醒
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DailyMaintenanceJob {

    private final AiQuotaMapper quotaMapper;
    private final StudentMapper studentMapper;
    private final RenewalMapper renewalMapper;
    private final HourPackageMapper packageMapper;
    private final LessonHourLogMapper hourLogMapper;
    private final EduOrderMapper orderMapper;
    private final EduClassMapper classMapper;
    private final SysUserMapper userMapper;
    private final com.qiming.ai.service.StudentPlacementService placementService;
    private final com.qiming.ai.service.NotificationService notificationService;
    private final com.qiming.ai.service.CreditService creditService;
    private final com.qiming.ai.service.AiQuotaService aiQuotaService;

    @EventListener(ApplicationReadyEvent.class)
    public void onStartup() {
        try {
            run();
        } catch (Exception e) {
            log.warn("daily maintenance on startup failed: {}", e.getMessage());
        }
    }

    @Scheduled(cron = "0 20 3 * * ?")
    public void scheduled() {
        run();
    }

    public Map<String, Object> run() {
        int quotas = resetQuotas();
        int expiredHolds = aiQuotaService.expireStaleHolds(30);
        int orphanFixed = repairOrphanClassStudents();
        int created = generateRenewals();
        int expiredPackages = expirePackages();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("quotaReset", quotas);
        result.put("expiredQuotaHolds", expiredHolds);
        result.put("orphanClassFixed", orphanFixed);
        result.put("renewalCreated", created);
        result.put("expiredPackages", expiredPackages);
        result.put("runAt", LocalDate.now().toString());
        if (quotas > 0 || expiredHolds > 0 || orphanFixed > 0 || created > 0 || expiredPackages > 0) {
            log.info("daily maintenance: quota reset {}, expired holds {}, orphan fixed {}, renewal created {}, package expired {}",
                    quotas, expiredHolds, orphanFixed, created, expiredPackages);
        }
        return result;
    }

    /**
     * 孤儿班级修复：学员的 class_id 指向已被删除 / 不存在的班级时，把 class_id 置空，
     * 并给校长生成一条「待分班」待办（同一学员只留一条），避免这些学员既不在任何班级里、也没人负责分班。
     */
    private int repairOrphanClassStudents() {
        Set<Long> classIds = classMapper.selectList(null).stream()
                .map(EduClass::getId).collect(Collectors.toSet());
        List<Student> students = studentMapper.selectList(new LambdaQueryWrapper<Student>()
                .isNotNull(Student::getClassId));
        Map<Long, Long> bossCache = new LinkedHashMap<>();
        int fixed = 0;
        for (Student student : students) {
            if (classIds.contains(student.getClassId())) {
                continue;
            }
            Long orphanClassId = student.getClassId();
            studentMapper.update(null, new LambdaUpdateWrapper<Student>()
                    .eq(Student::getId, student.getId())
                    .set(Student::getClassId, null));
            student.setClassId(null);
            Long bossId = bossCache.computeIfAbsent(student.getOrgId(), this::bossOf);
            placementService.ensurePendingClassTodo(student, bossId,
                    "学员原班级（编号 " + orphanClassId + "）已被删除，请重新分班");
            fixed++;
        }
        if (fixed > 0) {
            log.info("orphan class students fixed: {}", fixed);
        }
        return fixed;
    }

    /**
     * 机构校长：待分班待办默认派给能维护班级的人
     */
    private Long bossOf(Long orgId) {
        if (orgId == null) {
            return null;
        }
        SysUser boss = userMapper.selectOne(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getOrgId, orgId)
                .eq(SysUser::getRole, "BOSS")
                .orderByAsc(SysUser::getId)
                .last("limit 1"));
        return boss == null ? null : boss.getId();
    }

    private int resetQuotas() {
        LocalDate today = LocalDate.now();
        List<AiQuota> quotas = quotaMapper.selectList(new LambdaQueryWrapper<AiQuota>()
                .isNotNull(AiQuota::getResetDate)
                .le(AiQuota::getResetDate, today));
        int count = 0;
        for (AiQuota quota : quotas) {
            // 月度重置只清已用积分与预警状态，充值赠送余额保留
            creditService.reset(quota);
            count++;
        }
        return count;
    }

    private int generateRenewals() {
        LocalDate today = LocalDate.now();
        List<Student> students = studentMapper.selectList(new LambdaQueryWrapper<Student>()
                .notIn(Student::getStatus, List.of("LOST", "LEAVE_SCHOOL", "GRADUATED", "SUSPEND")));
        // 报名单还没收款的学员不生成续费任务：试听转化刚建档、课时与金额都待补录，
        // 按 0 课时算出来的是假风险（剩 0 课时、999 天），会把真实的低课时学员淹掉
        Set<Long> unpaidEnrollStudentIds = orderMapper.selectList(new LambdaQueryWrapper<EduOrder>()
                        .eq(EduOrder::getType, "ENROLL")
                        .eq(EduOrder::getStatus, "UNPAID")
                        .select(EduOrder::getStudentId))
                .stream().map(EduOrder::getStudentId).filter(Objects::nonNull).collect(Collectors.toSet());
        int created = 0;
        for (Student student : students) {
            int total = student.getTotalLessons() == null ? 0 : student.getTotalLessons();
            int used = student.getUsedLessons() == null ? 0 : student.getUsedLessons();
            if (total <= 0 || unpaidEnrollStudentIds.contains(student.getId())) {
                continue;
            }
            int remaining = Math.max(0, total - used);
            long daysLeft = student.getEnrollEndDate() == null
                    ? 999 : ChronoUnit.DAYS.between(today, student.getEnrollEndDate());
            String risk = null;
            if (remaining <= 2 || daysLeft <= 7) {
                risk = "HIGH";
            } else if (remaining <= 5 || daysLeft <= 30) {
                risk = "MID";
            }
            Renewal existing = renewalMapper.selectOne(new LambdaQueryWrapper<Renewal>()
                    .eq(Renewal::getOrgId, student.getOrgId())
                    .eq(Renewal::getStudentId, student.getId())
                    // 已完成 / 已手动关闭（IGNORED）的任务不再被每日任务改写
                    .notIn(Renewal::getStatus, List.of("DONE", "IGNORED"))
                    .last("limit 1"));
            if (risk == null) {
                // 剩余课时与有效期已恢复（多半是续报已收款发课时），自动关闭未处理的任务
                if (existing != null && existing.getOrderId() == null) {
                    existing.setStatus("DONE");
                    existing.setDoneLessons(0);
                    existing.setRemainingLessons(remaining);
                    existing.setDaysLeft((int) Math.max(0, Math.min(daysLeft, 999)));
                    existing.setSuggestion("剩余 " + remaining + " 节、到期 " + daysLeft + " 天，课时已充足，系统自动关闭");
                    renewalMapper.updateById(existing);
                }
                continue;
            }
            String reason = "剩余课时 " + remaining + " 节，报名到期 " + daysLeft + " 天";
            String suggestion = remaining <= 2
                    ? "课时即将用完，建议本周内联系家长确认续报方案"
                    : "提前沟通下学期规划，锁定续报意向";
            if (existing != null) {
                // 任务已存在：跟着学员最新课时与到期日刷新指标与话术，避免数字变了文案还是旧的
                existing.setRemainingLessons(remaining);
                existing.setDaysLeft((int) Math.max(0, Math.min(daysLeft, 999)));
                existing.setRiskLevel(risk);
                existing.setReason(reason);
                existing.setSuggestion(suggestion);
                if (!"CONTACTED".equals(existing.getStatus()) || existing.getOrderId() == null) {
                    existing.setDueDate(today.plusDays("HIGH".equals(risk) ? 1 : 3));
                }
                renewalMapper.updateById(existing);
                continue;
            }
            // 7 天内刚处理过的（含已完成）不再重复生成，避免每次启动刷出新任务
            Long recent = renewalMapper.selectCount(new LambdaQueryWrapper<Renewal>()
                    .eq(Renewal::getStudentId, student.getId())
                    .ge(Renewal::getCreatedAt, today.minusDays(7).atStartOfDay()));
            if (recent != null && recent > 0) {
                continue;
            }
            Renewal renewal = new Renewal();
            renewal.setOrgId(student.getOrgId());
            renewal.setStudentId(student.getId());
            renewal.setRiskLevel(risk);
            renewal.setRemainingLessons(remaining);
            renewal.setDaysLeft((int) Math.max(0, Math.min(daysLeft, 999)));
            renewal.setReason(reason);
            renewal.setSuggestion(suggestion);
            renewal.setStatus("TODO");
            renewal.setDueDate(today.plusDays("HIGH".equals(risk) ? 1 : 3));
            renewal.setDoneLessons(0);
            renewal.setCreatedAt(today.atStartOfDay());
            renewalMapper.insert(renewal);
            created++;
        }
        closeLostStudents(today);
        return created;
    }

    /**
     * 课包过期处理：过期的置 EXPIRED 并把未用完的课时从学员余额里作废；
     * 3 天内到期的先提醒家长一次（expire_notified 去重，避免天天推）。
     */
    private int expirePackages() {
        LocalDate today = LocalDate.now();
        List<HourPackage> packages = packageMapper.selectList(new LambdaQueryWrapper<HourPackage>()
                .eq(HourPackage::getStatus, "ACTIVE")
                .isNotNull(HourPackage::getExpireDate));
        int expired = 0;
        for (HourPackage pkg : packages) {
            LocalDate expireDate = pkg.getExpireDate();
            if (expireDate == null) {
                continue;
            }
            if (expireDate.isBefore(today)) {
                expirePackage(pkg);
                expired++;
            } else if (!expireDate.isAfter(today.plusDays(3))) {
                notifyExpiring(pkg, expireDate);
            }
        }
        if (expired > 0) {
            log.info("package expired: {}", expired);
        }
        return expired;
    }

    private void expirePackage(HourPackage pkg) {
        int total = pkg.getTotalHours() == null ? 0 : pkg.getTotalHours();
        int used = pkg.getUsedHours() == null ? 0 : pkg.getUsedHours();
        int remaining = Math.max(0, total - used);
        pkg.setStatus("EXPIRED");
        packageMapper.updateById(pkg);
        if (remaining <= 0) {
            return;
        }
        Student student = pkg.getStudentId() == null ? null : studentMapper.selectById(pkg.getStudentId());
        if (student == null) {
            return;
        }
        int studentTotal = student.getTotalLessons() == null ? 0 : student.getTotalLessons();
        int studentUsed = student.getUsedLessons() == null ? 0 : student.getUsedLessons();
        // 作废从汇总余额里扣，但不低于已用课时，账面剩余不会变成负数
        student.setTotalLessons(Math.max(studentUsed, studentTotal - remaining));
        studentMapper.updateById(student);

        LessonHourLog log = new LessonHourLog();
        log.setOrgId(pkg.getOrgId());
        log.setStudentId(student.getId());
        log.setPackageId(pkg.getId());
        log.setType("EXPIRE");
        log.setHours(-remaining);
        log.setBalanceAfter(Math.max(0, student.getTotalLessons() - studentUsed));
        log.setRemark("课包过期作废 " + remaining + " 节");
        log.setCreatedAt(LocalDateTime.now());
        hourLogMapper.insert(log);
    }

    private void notifyExpiring(HourPackage pkg, LocalDate expireDate) {
        if (pkg.getExpireNotified() != null && pkg.getExpireNotified() == 1) {
            return;
        }
        int total = pkg.getTotalHours() == null ? 0 : pkg.getTotalHours();
        int used = pkg.getUsedHours() == null ? 0 : pkg.getUsedHours();
        int remaining = Math.max(0, total - used);
        if (remaining <= 0) {
            return;
        }
        notificationService.notifyStudent(pkg.getOrgId(), pkg.getStudentId(), "PACKAGE_EXPIRE",
                "课包到期提醒",
                "孩子「" + (pkg.getName() == null || pkg.getName().isBlank() ? "课包" : pkg.getName())
                        + "」将于 " + expireDate + " 到期，剩余 " + remaining + " 节，请尽快安排上课，避免课时过期作废。",
                "HOUR_PACKAGE", pkg.getId());
        pkg.setExpireNotified(1);
        packageMapper.updateById(pkg);
    }

    /**
     * 已流失/结业学员不再占用续费名单
     */
    private void closeLostStudents(LocalDate today) {
        List<Student> lost = studentMapper.selectList(new LambdaQueryWrapper<Student>()
                .in(Student::getStatus, List.of("LOST", "LEAVE_SCHOOL", "GRADUATED")));
        if (lost.isEmpty()) {
            return;
        }
        List<Long> ids = lost.stream().map(Student::getId).toList();
        List<Renewal> renewals = renewalMapper.selectList(new LambdaQueryWrapper<Renewal>()
                .in(Renewal::getStudentId, ids)
                .notIn(Renewal::getStatus, List.of("DONE", "IGNORED")));
        for (Renewal renewal : renewals) {
            renewal.setStatus("DONE");
            renewal.setDoneLessons(0);
            renewal.setSuggestion("学员已流失/结业，续费任务自动关闭");
            renewalMapper.updateById(renewal);
        }
        if (!renewals.isEmpty()) {
            log.info("renewal cleanup: {} closed for lost students at {}", renewals.size(), today);
        }
    }
}
