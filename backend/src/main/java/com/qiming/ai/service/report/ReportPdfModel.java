package com.qiming.ai.service.report;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.util.List;

/**
 * 报表 PDF 的统一数据结构：指标卡 + 表格 + 合计 + 口径说明。
 *
 * <p>金额统一走 {@link #money(BigDecimal)}：两位小数、千分位、右对齐，负数红色并带括号；
 * 空值显示 {@code —}，不出现 {@code null} / {@code 0.00}。</p>
 */
public final class ReportPdfModel {

    private static final DecimalFormat MONEY = new DecimalFormat("#,##0.00");
    private static final DecimalFormat NUMBER = new DecimalFormat("#,##0");
    private static final DecimalFormat RATE = new DecimalFormat("0.0");

    private ReportPdfModel() {
    }

    public enum Align {
        LEFT, RIGHT, CENTER
    }

    /** 表格列：weight 为相对宽度，金额/数字列右对齐 */
    public record Column(String title, float weight, Align align) {
        public static Column text(String title, float weight) {
            return new Column(title, weight, Align.LEFT);
        }

        public static Column number(String title, float weight) {
            return new Column(title, weight, Align.RIGHT);
        }
    }

    public record Cell(String text, Align align, boolean negative, boolean bold) {
    }

    public record Metric(String label, String value, String hint) {
        public Metric(String label, String value) {
            this(label, value, null);
        }
    }

    /**
     * 一张报表的完整渲染数据。
     *
     * @param landscape 宽表自动横向：列数 &gt; 8 时由数据服务置 true
     */
    public record Report(String code, String title, String orgName, String rangeText, String campusText,
                         List<Metric> metrics, List<Column> columns, List<List<Cell>> rows,
                         List<Cell> totals, List<String> footnotes, boolean landscape) {
    }

    // ==================== 单元格工厂 ====================

    public static Cell text(String value) {
        return new Cell(isBlank(value) ? "—" : value, Align.LEFT, false, false);
    }

    public static Cell text(String value, boolean bold) {
        return new Cell(isBlank(value) ? "—" : value, Align.LEFT, false, bold);
    }

    public static Cell number(long value) {
        return new Cell(NUMBER.format(value), Align.RIGHT, false, false);
    }

    public static Cell number(Long value) {
        return value == null ? new Cell("—", Align.RIGHT, false, false)
                : new Cell(NUMBER.format(value), Align.RIGHT, false, false);
    }

    public static Cell money(BigDecimal value) {
        if (value == null) {
            return new Cell("—", Align.RIGHT, false, false);
        }
        boolean negative = value.signum() < 0;
        String text = (negative ? "(" : "") + MONEY.format(value.abs().setScale(2, RoundingMode.HALF_UP))
                + (negative ? ")" : "");
        return new Cell(text, Align.RIGHT, negative, false);
    }

    public static Cell money(BigDecimal value, boolean bold) {
        Cell cell = money(value);
        return cell.bold() == bold ? cell : new Cell(cell.text(), cell.align(), cell.negative(), bold);
    }

    public static Cell rate(double percent) {
        return new Cell(RATE.format(percent) + "%", Align.RIGHT, false, false);
    }

    public static Cell rate(double percent, boolean bold) {
        return new Cell(RATE.format(percent) + "%", Align.RIGHT, false, bold);
    }

    public static Cell bold(Cell cell) {
        return cell.bold() ? cell : new Cell(cell.text(), cell.align(), cell.negative(), true);
    }

    public static String moneyText(BigDecimal value) {
        Cell cell = money(value);
        return cell.text();
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
