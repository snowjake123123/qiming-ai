package com.qiming.ai.job;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.entity.EduOrder;
import com.qiming.ai.entity.Student;
import com.qiming.ai.mapper.EduOrderMapper;
import com.qiming.ai.mapper.StudentMapper;
import com.qiming.ai.service.MessageService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 消息触达的定时触发：欠费提醒（每日）与续费到期提醒（每日，7 天不重复）。
 *
 * <p>上课提醒依赖排课时间窗，由教务提醒中心生成；这里只补齐规规格里「每单一次 / 每周一次」的两类扫描，
 * 发送仍走 {@link MessageService#sendByBiz}，未配置渠道自动 SKIPPED 降级站内信。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MsgReminderJob {

    private final JdbcTemplate jdbcTemplate;
    private final EduOrderMapper orderMapper;
    private final StudentMapper studentMapper;
    private final MessageService messageService;

    @Scheduled(cron = "0 10 9 * * ?")
    public void run() {
        arrears();
        renew();
    }

    /** 欠费超 24 小时：每张订单只提醒一次（有成功发送记录就跳过） */
    public void arrears() {
        List<EduOrder> orders = orderMapper.selectList(new LambdaQueryWrapper<EduOrder>()
                .eq(EduOrder::getStatus, "UNPAID")
                .lt(EduOrder::getCreatedAt, LocalDateTime.now().minusHours(24))
                .orderByAsc(EduOrder::getId).last("limit 50"));
        for (EduOrder order : orders) {
            try {
                Long sent = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM msg_send_log WHERE ref_type = 'ORDER'"
                        + " AND ref_id = ? AND template_code = 'ARREARS_REMIND' AND status IN ('SENT','DELIVERED')",
                        Long.class, order.getId());
                if (sent != null && sent > 0) {
                    continue;
                }
                BigDecimal due = nz(order.getAmount()).subtract(nz(order.getDiscount())).subtract(nz(order.getPaid()))
                        .max(BigDecimal.ZERO);
                if (due.compareTo(BigDecimal.ZERO) <= 0) {
                    continue;
                }
                Map<String, String> vars = new LinkedHashMap<>();
                vars.put("amount", due.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString());
                vars.put("orderNo", order.getOrderNo());
                vars.put("payUrl", "/m/child/orders");
                messageService.sendToStudent("ARREARS_REMIND", order.getStudentId(), "ORDER", order.getId(), vars);
            } catch (Exception e) {
                log.warn("arrears remind failed order={}: {}", order.getId(), e.getMessage());
            }
        }
    }

    /** 到期前 7 天：同一学员 7 天内只提醒一次 */
    public void renew() {
        LocalDate today = LocalDate.now();
        List<Student> students = studentMapper.selectList(new LambdaQueryWrapper<Student>()
                .isNotNull(Student::getEnrollEndDate)
                .between(Student::getEnrollEndDate, today, today.plusDays(7))
                .orderByAsc(Student::getId).last("limit 100"));
        for (Student student : students) {
            try {
                Long sent = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM msg_send_log WHERE ref_type = 'STUDENT'"
                        + " AND ref_id = ? AND template_code = 'RENEW_EXPIRE' AND status IN ('SENT','DELIVERED')"
                        + " AND created_at >= ?", Long.class, student.getId(), LocalDateTime.now().minusDays(7));
                if (sent != null && sent > 0) {
                    continue;
                }
                Map<String, String> vars = new LinkedHashMap<>();
                vars.put("remainLessons", "见学员课时");
                vars.put("expireDate", String.valueOf(student.getEnrollEndDate()));
                vars.put("advisorName", "");
                messageService.sendToStudent("RENEW_EXPIRE", student.getId(), "STUDENT", student.getId(), vars);
            } catch (Exception e) {
                log.warn("renew remind failed student={}: {}", student.getId(), e.getMessage());
            }
        }
    }

    private static BigDecimal nz(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }
}
