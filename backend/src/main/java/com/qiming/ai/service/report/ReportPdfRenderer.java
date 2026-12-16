package com.qiming.ai.service.report;

import lombok.extern.slf4j.Slf4j;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState;
import org.apache.pdfbox.util.Matrix;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

import com.qiming.ai.service.report.ReportPdfModel.Cell;
import com.qiming.ai.service.report.ReportPdfModel.Column;
import com.qiming.ai.service.report.ReportPdfModel.Metric;
import com.qiming.ai.service.report.ReportPdfModel.Report;

import static com.qiming.ai.service.report.ReportPdfModel.Align.CENTER;
import static com.qiming.ai.service.report.ReportPdfModel.Align.RIGHT;

/**
 * 报表 PDF 渲染器：统一版式（页眉机构/报表名/区间、指标卡、深色表头 + 斑马纹、
 * 分页表头重复、合计置末页、页脚页码与口径说明、45° 浅灰水印）。
 *
 * <p>字体强制内嵌思源黑体（Noto Sans SC）Regular/Bold 子集，不读取任何系统字体；
 * 金额右对齐千分位，负数红色带括号；空值显示 —。</p>
 */
@Slf4j
@Service
public class ReportPdfRenderer {

    /** 页面元信息：导出人、导出时间与水印开关 */
    public record PdfMeta(String exporter, LocalDateTime exportedAt, boolean watermarkEnabled) {
    }

    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private static final float MARGIN = 32f;
    private static final float HEADER_HEIGHT = 56f;
    private static final float FOOTER_HEIGHT = 26f;

    private static final float[] INK = {0.13f, 0.18f, 0.16f};
    private static final float[] MUTED = {0.42f, 0.47f, 0.45f};
    private static final float[] PINE = {0.12f, 0.29f, 0.24f};
    private static final float[] JADE_SOFT = {0.94f, 0.96f, 0.93f};
    private static final float[] LINE = {0.85f, 0.87f, 0.85f};
    private static final float[] ZEBRA = {0.968f, 0.976f, 0.964f};
    private static final float[] TOTAL_BG = {0.925f, 0.945f, 0.925f};
    private static final float[] RED = {0.75f, 0.22f, 0.17f};
    private static final float[] WHITE = {1f, 1f, 1f};

    private static volatile byte[] regularBytes;
    private static volatile byte[] boldBytes;

    public byte[] render(Report report, PdfMeta meta) throws IOException {
        try (PDDocument document = new PDDocument()) {
            document.getDocumentInformation().setTitle(report.title());
            document.getDocumentInformation().setCreator("启明AI");
            document.getDocumentInformation().setProducer("启明AI 报表引擎");
            Canvas canvas = new Canvas(document, report, meta);
            canvas.draw();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            document.save(out);
            return out.toByteArray();
        }
    }

    private static byte[] fontBytes(boolean bold) {
        if (bold) {
            if (boldBytes == null) {
                boldBytes = readFont("/fonts/NotoSansSC-Bold.ttf");
            }
            return boldBytes;
        }
        if (regularBytes == null) {
            regularBytes = readFont("/fonts/NotoSansSC-Regular.ttf");
        }
        return regularBytes;
    }

    private static byte[] readFont(String path) {
        try (InputStream input = ReportPdfRenderer.class.getResourceAsStream(path)) {
            if (input == null) {
                throw new IllegalStateException("报表字体缺失：" + path);
            }
            return input.readAllBytes();
        } catch (IOException e) {
            throw new IllegalStateException("报表字体读取失败：" + path, e);
        }
    }

    private static final class Canvas {

        private final PDDocument document;
        private final Report report;
        private final PdfMeta meta;
        private final PDType0Font regular;
        private final PDType0Font bold;
        private final PDRectangle size;

        private PDPage page;
        private PDPageContentStream stream;
        private float width;
        private float height;
        private float y;
        private int pageCount;
        private boolean tableStarted;
        private float rowHeight = 14f;
        private float bodySize = 8.5f;
        private float headSize = 9f;
        private final List<String> truncated = new ArrayList<>();

        Canvas(PDDocument document, Report report, PdfMeta meta) throws IOException {
            this.document = document;
            this.report = report;
            this.meta = meta;
            this.regular = PDType0Font.load(document, new ByteArrayInputStream(fontBytes(false)), true);
            this.bold = PDType0Font.load(document, new ByteArrayInputStream(fontBytes(true)), true);
            this.size = report.landscape()
                    ? new PDRectangle(PDRectangle.A4.getHeight(), PDRectangle.A4.getWidth())
                    : PDRectangle.A4;
            // 宽表（列数 > 10）整体缩放到 90%，仍按 A4 横向排版
            if (report.columns().size() > 10) {
                rowHeight = 12.6f;
                bodySize = 7.65f;
                headSize = 8.1f;
            }
        }

        void draw() throws IOException {
            startPage();
            if (!report.metrics().isEmpty()) {
                drawMetrics();
            }
            if (!report.columns().isEmpty()) {
                y -= 8;
                drawTableHeader();
                tableStarted = true;
                int index = 0;
                for (List<Cell> row : report.rows()) {
                    ensureSpace(rowHeight);
                    drawRow(row, false, index);
                    index++;
                }
                drawTotals();
            }
            drawFootnotes();
            drawTruncatedPage();
            drawWatermarkAndFooter();
        }

        // ==================== 页面骨架 ====================

        private void startPage() throws IOException {
            closeStream();
            page = new PDPage(size);
            document.addPage(page);
            stream = new PDPageContentStream(document, page,
                    PDPageContentStream.AppendMode.OVERWRITE, true, true);
            width = page.getMediaBox().getWidth();
            height = page.getMediaBox().getHeight();
            pageCount++;
            drawPageHeader();
        }

        private void drawPageHeader() throws IOException {
            float top = height - 30;
            float left = MARGIN;
            // Logo 占位：实心圆角块 + “启”，不依赖外部图片资源
            fillRect(left, top - 27, 27, 27, PINE);
            drawText("启", bold, 15, left + 6.2f, top - 20.5f, WHITE);
            drawText("启明AI · " + safe(report.orgName() == null ? "启明AI" : report.orgName()),
                    bold, 9.5f, left + 35, top - 9, INK);
            drawText(report.title(), bold, 16, left + 35, top - 27, INK);
            String line = "统计区间：" + report.rangeText() + "    校区：" + report.campusText();
            drawText(line, regular, 8.5f, left + 35, top - 41, MUTED);
            drawLine(left, top - 48, width - MARGIN, top - 48, LINE, 0.6f);
            y = top - HEADER_HEIGHT - 4;
        }

        /** 指标卡：页眉下方一行 4–6 个，深色数值 */
        private void drawMetrics() throws IOException {
            List<Metric> metrics = report.metrics();
            float gap = 8f;
            float usable = width - MARGIN * 2;
            float cardWidth = (usable - gap * (metrics.size() - 1)) / metrics.size();
            float cardHeight = 40f;
            float left = MARGIN;
            float bottom = y - cardHeight;
            for (Metric metric : metrics) {
                fillRect(left, bottom, cardWidth, cardHeight, JADE_SOFT);
                strokeRect(left, bottom, cardWidth, cardHeight, LINE, 0.6f);
                drawText(trim(metric.label(), regular, 7.2f, cardWidth - 10, null), regular, 7.2f,
                        left + 5, bottom + cardHeight - 11, MUTED);
                drawText(trim(metric.value(), bold, 12f, cardWidth - 10, null), bold, 12f,
                        left + 5, bottom + 14, PINE);
                if (metric.hint() != null && !metric.hint().isBlank()) {
                    drawText(trim(metric.hint(), regular, 6.4f, cardWidth - 10, null), regular, 6.4f,
                            left + 5, bottom + 5, MUTED);
                }
                left += cardWidth + gap;
            }
            y = bottom - 10;
        }

        // ==================== 表格 ====================

        private float[] columnWidths() {
            List<Column> columns = report.columns();
            float usable = width - MARGIN * 2;
            float totalWeight = 0;
            for (Column column : columns) {
                totalWeight += Math.max(0.1f, column.weight());
            }
            float[] widths = new float[columns.size()];
            for (int i = 0; i < columns.size(); i++) {
                widths[i] = usable * Math.max(0.1f, columns.get(i).weight()) / totalWeight;
            }
            return widths;
        }

        private void drawTableHeader() throws IOException {
            float headerHeight = 18f;
            float[] widths = columnWidths();
            fillRect(MARGIN, y - headerHeight, width - MARGIN * 2, headerHeight, PINE);
            float x = MARGIN;
            for (int i = 0; i < report.columns().size(); i++) {
                Column column = report.columns().get(i);
                float padding = 4f;
                String title = trim(column.title(), bold, headSize, widths[i] - padding * 2, null);
                float textY = y - headerHeight + 6;
                if (column.align() == RIGHT) {
                    drawText(title, bold, headSize, x + widths[i] - padding - textWidth(title, bold, headSize),
                            textY, WHITE);
                } else if (column.align() == CENTER) {
                    drawText(title, bold, headSize,
                            x + (widths[i] - textWidth(title, bold, headSize)) / 2, textY, WHITE);
                } else {
                    drawText(title, bold, headSize, x + padding, textY, WHITE);
                }
                x += widths[i];
            }
            y -= headerHeight;
        }

        private void drawRow(List<Cell> cells, boolean total, int rowIndex) throws IOException {
            float[] widths = columnWidths();
            float rowH = total ? rowHeight + 2 : rowHeight;
            if (!total && rowIndex % 2 == 1) {
                fillRect(MARGIN, y - rowH, width - MARGIN * 2, rowH, ZEBRA);
            }
            if (total) {
                fillRect(MARGIN, y - rowH, width - MARGIN * 2, rowH, TOTAL_BG);
            }
            float x = MARGIN;
            float textY = y - rowH + 4;
            for (int i = 0; i < report.columns().size(); i++) {
                Column column = report.columns().get(i);
                Cell cell = i < cells.size() && cells.get(i) != null ? cells.get(i) : ReportPdfModel.text(null);
                PDFont font = cell.bold() || total ? bold : regular;
                float padding = 4f;
                float maxWidth = widths[i] - padding * 2;
                String text = cell.text() == null ? "—" : cell.text();
                String context = "数据行 " + (rowIndex + 1) + " · " + column.title();
                if (cell.align() != RIGHT) {
                    text = trim(text, font, bodySize, maxWidth, context);
                    if (cell.align() == CENTER) {
                        drawText(text, font, bodySize, x + (widths[i] - textWidth(text, font, bodySize)) / 2,
                                textY, cell.negative() ? RED : INK);
                    } else {
                        drawText(text, font, bodySize, x + padding, textY, cell.negative() ? RED : INK);
                    }
                } else {
                    text = cell.negative() ? paren(text) : text;
                    float tw = textWidth(text, font, bodySize);
                    if (tw > maxWidth) {
                        text = trim(text, font, bodySize, maxWidth, context);
                        tw = textWidth(text, font, bodySize);
                    }
                    drawText(text, font, bodySize, x + widths[i] - padding - tw, textY,
                            cell.negative() ? RED : INK);
                }
                x += widths[i];
            }
            drawLine(MARGIN, y - rowH, width - MARGIN, y - rowH, LINE, 0.4f);
            y -= rowH;
        }

        private void drawTotals() throws IOException {
            if (report.totals() == null || report.totals().isEmpty()) {
                return;
            }
            ensureSpace(rowHeight + 14);
            drawLine(MARGIN, y, width - MARGIN, y, PINE, 0.9f);
            y -= 2;
            drawRow(report.totals(), true, 0);
        }

        private void drawFootnotes() throws IOException {
            if (report.footnotes().isEmpty()) {
                return;
            }
            float lineHeight = 12f;
            float maxWidth = width - MARGIN * 2;
            List<String> lines = new ArrayList<>();
            for (String note : report.footnotes()) {
                if (note == null || note.isBlank()) {
                    continue;
                }
                lines.addAll(wrap("口径说明：" + note, regular, 7.6f, maxWidth));
            }
            if (lines.isEmpty()) {
                return;
            }
            if (y - lines.size() * lineHeight < MARGIN + FOOTER_HEIGHT + 6) {
                startPage();
            }
            y -= 6;
            for (String line : lines) {
                drawText(line, regular, 7.6f, MARGIN, y, MUTED);
                y -= lineHeight;
            }
        }

        /** 超长文本被截断时追加备注页，保证完整值可查 */
        private void drawTruncatedPage() throws IOException {
            if (truncated.isEmpty()) {
                return;
            }
            startPage();
            drawText("附：超长文本完整值", bold, 11, MARGIN, y, INK);
            y -= 16;
            float maxWidth = width - MARGIN * 2;
            for (String item : truncated) {
                for (String line : wrap(item, regular, 7.8f, maxWidth)) {
                    if (y < MARGIN + FOOTER_HEIGHT + 10) {
                        startPage();
                    }
                    drawText(line, regular, 7.8f, MARGIN, y, INK);
                    y -= 11.5f;
                }
            }
        }

        private void ensureSpace(float needed) throws IOException {
            if (y - needed >= MARGIN + FOOTER_HEIGHT + 6) {
                return;
            }
            startPage();
            if (tableStarted) {
                drawTableHeader();
            }
        }

        // ==================== 水印与页脚 ====================

        private void drawWatermarkAndFooter() throws IOException {
            // 页脚与水印要重开内容流；先把最后一页的正文流关掉，否则 save 会报 open stream writer
            closeStream();
            List<PDPage> pages = new ArrayList<>();
            for (PDPage item : document.getPages()) {
                pages.add(item);
            }
            int total = pages.size();
            String stamp = meta.exportedAt() == null ? "" : meta.exportedAt().format(STAMP);
            String watermark = (report.orgName() == null ? "启明AI" : report.orgName())
                    + " · " + (meta.exporter() == null ? "—" : meta.exporter())
                    + " · " + (meta.exportedAt() == null ? "" : meta.exportedAt().toLocalDate().toString())
                    + " · 内部资料";
            for (int i = 0; i < total; i++) {
                PDPage target = pages.get(i);
                try (PDPageContentStream footer = new PDPageContentStream(document, target,
                        PDPageContentStream.AppendMode.APPEND, true, true)) {
                    float w = target.getMediaBox().getWidth();
                    float h = target.getMediaBox().getHeight();
                    if (meta.watermarkEnabled()) {
                        drawWatermark(footer, watermark, w, h);
                    }
                    drawFooter(footer, w, i + 1, total, stamp);
                }
            }
        }

        private void drawWatermark(PDPageContentStream footer, String text, float w, float h)
                throws IOException {
            PDExtendedGraphicsState state = new PDExtendedGraphicsState();
            state.setNonStrokingAlphaConstant(0.08f);
            footer.saveGraphicsState();
            footer.setGraphicsStateParameters(state);
            float fontSize = 30f;
            String safeText = safe(text);
            float textWidth = textWidth(safeText, bold, fontSize);
            for (float offset : new float[]{0.18f, -0.18f}) {
                footer.saveGraphicsState();
                footer.transform(Matrix.getRotateInstance(Math.toRadians(45), w / 2, h / 2));
                footer.beginText();
                footer.setFont(bold, fontSize);
                footer.setNonStrokingColor(0.35f, 0.38f, 0.36f);
                footer.newLineAtOffset(-textWidth / 2, offset * h);
                footer.showText(safeText);
                footer.endText();
                footer.restoreGraphicsState();
            }
            footer.restoreGraphicsState();
        }

        private void drawFooter(PDPageContentStream footer, float w, int pageNo, int total, String stamp)
                throws IOException {
            footer.setStrokingColor(LINE[0], LINE[1], LINE[2]);
            footer.setLineWidth(0.5f);
            footer.moveTo(MARGIN, MARGIN + 14);
            footer.lineTo(w - MARGIN, MARGIN + 14);
            footer.stroke();
            String left = "第 " + pageNo + " / " + total + " 页 · 导出人 " + (meta.exporter() == null ? "—" : meta.exporter())
                    + " · " + stamp;
            String right = "数据来源：启明AI 经营报表（按订单归属期）· 内部资料";
            footer.beginText();
            footer.setFont(regular, 7f);
            footer.setNonStrokingColor(MUTED[0], MUTED[1], MUTED[2]);
            footer.newLineAtOffset(MARGIN, MARGIN + 3);
            footer.showText(safe(left));
            footer.endText();
            float rightWidth = textWidth(right, regular, 7f);
            footer.beginText();
            footer.setFont(regular, 7f);
            footer.setNonStrokingColor(MUTED[0], MUTED[1], MUTED[2]);
            footer.newLineAtOffset(w - MARGIN - rightWidth, MARGIN + 3);
            footer.showText(safe(right));
            footer.endText();
        }

        // ==================== 绘图基础 ====================

        private void closeStream() throws IOException {
            if (stream != null) {
                stream.close();
                stream = null;
            }
        }

        private void fillRect(float x, float top, float w, float h, float[] color) throws IOException {
            stream.setNonStrokingColor(color[0], color[1], color[2]);
            stream.addRect(x, top, w, h);
            stream.fill();
        }

        private void strokeRect(float x, float top, float w, float h, float[] color, float lineWidth)
                throws IOException {
            stream.setStrokingColor(color[0], color[1], color[2]);
            stream.setLineWidth(lineWidth);
            stream.addRect(x, top, w, h);
            stream.stroke();
        }

        private void drawLine(float x1, float y1, float x2, float y2, float[] color, float lineWidth)
                throws IOException {
            stream.setStrokingColor(color[0], color[1], color[2]);
            stream.setLineWidth(lineWidth);
            stream.moveTo(x1, y1);
            stream.lineTo(x2, y2);
            stream.stroke();
        }

        private void drawText(String text, PDFont font, float size, float x, float y, float[] color)
                throws IOException {
            if (text == null || text.isEmpty()) {
                return;
            }
            stream.beginText();
            stream.setFont(font, size);
            stream.setNonStrokingColor(color[0], color[1], color[2]);
            stream.newLineAtOffset(x, y);
            stream.showText(safe(text));
            stream.endText();
        }

        private String trim(String text, PDFont font, float size, float maxWidth, String context) {
            String value = safe(text);
            if (maxWidth <= 0 || textWidth(value, font, size) <= maxWidth) {
                return value;
            }
            String ellipsis = "…";
            String cut = value;
            while (!cut.isEmpty()) {
                cut = cut.substring(0, cut.offsetByCodePoints(cut.length(), -1));
                if (textWidth(cut + ellipsis, font, size) <= maxWidth) {
                    break;
                }
            }
            String result = cut + ellipsis;
            if (context != null && !result.equals(value)) {
                String note = context + "：" + value;
                if (!truncated.contains(note)) {
                    truncated.add(note);
                }
            }
            return result;
        }

        private List<String> wrap(String text, PDFont font, float size, float maxWidth) {
            List<String> lines = new ArrayList<>();
            String value = safe(text);
            StringBuilder current = new StringBuilder();
            for (int i = 0; i < value.length(); ) {
                int cp = value.codePointAt(i);
                String ch = new String(Character.toChars(cp));
                if (current.length() > 0 && textWidth(current + ch, font, size) > maxWidth) {
                    lines.add(current.toString());
                    current.setLength(0);
                }
                current.append(ch);
                i += Character.charCount(cp);
            }
            if (current.length() > 0) {
                lines.add(current.toString());
            }
            return lines.isEmpty() ? List.of("") : lines;
        }

        private float textWidth(String text, PDFont font, float size) {
            try {
                return font.getStringWidth(safe(text)) / 1000f * size;
            } catch (Exception e) {
                return 0;
            }
        }

        /** 字体未覆盖的字符替换为 ?，避免 showText 抛异常导致整份报表失败 */
        private String safe(String text) {
            if (text == null) {
                return "";
            }
            StringBuilder builder = null;
            for (int i = 0; i < text.length(); ) {
                int cp = text.codePointAt(i);
                String ch = new String(Character.toChars(cp));
                boolean encodable;
                try {
                    regular.encode(ch);
                    encodable = true;
                } catch (Exception e) {
                    encodable = false;
                }
                if (!encodable) {
                    if (builder == null) {
                        builder = new StringBuilder(text.length());
                        builder.append(text, 0, i);
                    }
                    builder.append('?');
                } else if (builder != null) {
                    builder.append(ch);
                }
                i += Character.charCount(cp);
            }
            return builder == null ? text : builder.toString();
        }

        private String paren(String text) {
            // 数据层已带括号的金额不重复处理
            return text.startsWith("(") ? text : "(" + text + ")";
        }
    }
}
