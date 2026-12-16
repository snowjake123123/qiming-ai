package com.qiming.ai.common;

import com.qiming.ai.entity.Renewal;
import com.qiming.ai.entity.Student;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/**
 * 续费风险的唯一口径：工作台指标卡、移动端首页与 AI 早报都必须走这里，避免同屏出现两个数字。
 *
 * <p>定义：剩余课时与有效期以学员当前档案为准（续费收款后快照不会回写），
 * 「续费高风险」= 有效期剩余 ≤7 天 或 剩余课时 ≤2；「重点关注」= ≤30 天 或 ≤5 课时。</p>
 */
public final class RenewalRisk {

    public static final String HIGH = "HIGH";
    public static final String FOCUS = "FOCUS";
    public static final String NORMAL = "NORMAL";

    private RenewalRisk() {
    }

    /** 实时剩余课时：优先学员档案，档案缺失回落到续费快照 */
    public static int remaining(Renewal renewal, Student student) {
        if (student == null || student.getTotalLessons() == null || student.getUsedLessons() == null) {
            return renewal == null || renewal.getRemainingLessons() == null ? 0 : renewal.getRemainingLessons();
        }
        return Math.max(0, student.getTotalLessons() - student.getUsedLessons());
    }

    /** 实时到期天数：以学员当前有效期为准 */
    public static long daysLeft(Renewal renewal, Student student) {
        if (student != null && student.getEnrollEndDate() != null) {
            return ChronoUnit.DAYS.between(LocalDate.now(), student.getEnrollEndDate());
        }
        return renewal == null || renewal.getDaysLeft() == null ? 0 : renewal.getDaysLeft();
    }

    public static String level(Renewal renewal, Student student) {
        return level(remaining(renewal, student), daysLeft(renewal, student));
    }

    public static String level(int remainingLessons, long daysLeft) {
        if (daysLeft <= 7 || remainingLessons <= 2) {
            return HIGH;
        }
        if (daysLeft <= 30 || remainingLessons <= 5) {
            return FOCUS;
        }
        return NORMAL;
    }

    public static boolean isHigh(Renewal renewal, Student student) {
        return HIGH.equals(level(renewal, student));
    }

    /** 前端 / AI 文案引用的定义，保持两端口径说明一致 */
    public static String definition() {
        return "有效期剩余 ≤7 天或剩余课时 ≤2";
    }
}
