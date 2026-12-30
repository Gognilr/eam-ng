package com.plant.eam.report.app;

import com.plant.eam.report.app.MonthlyReports.ReportBasis;
import com.plant.eam.report.app.ReportDesk.Edition;
import java.io.*;
import java.time.*;
import java.util.*;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xwpf.usermodel.XWPFDocument;

final class ReportFiles {
    private ReportFiles() {}

    private static void row(Sheet page, Object... values) {
        var line = page.createRow(page.getPhysicalNumberOfRows());
        for (int i = 0; i < values.length; i++) {
            var cell = line.createCell(i);
            if (values[i] instanceof Number n) cell.setCellValue(n.doubleValue());
            else cell.setCellValue(Objects.toString(values[i], ""));
        }
    }

    static byte[] workbook(Edition data) {
        try (var book = new XSSFWorkbook();
                var out = new ByteArrayOutputStream()) {
            var metrics = book.createSheet("指标");
            row(metrics, "口径版本", data.edition(), "统计月", data.range().month(), "截止", data.cutoff());
            row(metrics, "编码", "指标", "公式", "分子", "分母", "值", "单位", "年度目标", "说明");
            var detail = book.createSheet("贡献");
            row(detail, "指标", "原件键", "分子", "分母", "说明");
            for (var item : data.indicators()) {
                var m = item.metric();
                row(
                        metrics,
                        m.code(),
                        m.name(),
                        m.formula(),
                        m.numerator(),
                        m.denominator(),
                        m.value(),
                        m.unit(),
                        item.target() == null ? null : item.target().value(),
                        m.note());
                for (var line : m.contributions())
                    row(
                            detail,
                            m.code(),
                            line.source(),
                            line.numerator(),
                            line.denominator(),
                            line.reason());
            }
            var originals = book.createSheet("原始依据");
            row(
                    originals, "原件键", "编号", "实物", "属地", "装置", "专业", "域", "状态", "明细", "数量", "发生",
                    "接收", "关联");
            data.sources()
                    .forEach(
                            (key, f) ->
                                    row(
                                            originals,
                                            key,
                                            f.reference(),
                                            f.equipment(),
                                            f.owner(),
                                            f.unit(),
                                            f.specialty(),
                                            f.domain(),
                                            f.state(),
                                            f.detail(),
                                            f.amount(),
                                            f.occurred(),
                                            f.received(),
                                            f.parent()));
            for (var entry : data.manual())
                row(originals, "补录", entry.id(), entry.version(), entry.input().reason());
            data.exclusions().forEach(note -> row(metrics, note));
            book.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("报表生成失败", e);
        }
    }

    static String summary(ReportBasis data) {
        var e = data.edition();
        var text =
                new StringBuilder("统计期间 ")
                        .append(e.range().month())
                        .append("  ")
                        .append(e.edition())
                        .append("  截止 ")
                        .append(e.cutoff());
        for (var item : e.indicators()) {
            var v = item.metric();
            text.append("\n")
                    .append(v.name())
                    .append("  ")
                    .append(Objects.toString(v.value(), "待核"))
                    .append(v.unit())
                    .append("  分子 ")
                    .append(v.numerator())
                    .append("  分母 ")
                    .append(v.denominator())
                    .append("  目标 ")
                    .append(item.target() == null ? "未设置" : item.target().value());
        }
        for (var m : e.manual())
            text.append("\n").append(m.input().kind()).append("  ").append(m.input().reason());
        return text.append("\n重大故障与事件分析  ")
                .append(data.analysis())
                .append("\n问题与建议  ")
                .append(data.suggestions())
                .toString();
    }

    static byte[] word(String number, ReportBasis data) {
        try (var document = new XWPFDocument();
                var out = new ByteArrayOutputStream()) {
            var title = document.createParagraph().createRun();
            title.setText("管理月报  " + number);
            title.setBold(true);
            title.setFontSize(18);
            for (String line : summary(data).split("\n"))
                document.createParagraph().createRun().setText(line);
            document.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("月报归档失败", e);
        }
    }
}
