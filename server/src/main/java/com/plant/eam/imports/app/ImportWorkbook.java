package com.plant.eam.imports.app;

import com.plant.eam.common.api.BizException;
import com.plant.eam.common.imports.*;
import com.plant.eam.imports.domain.ImportErrors;
import java.io.*;
import java.math.BigDecimal;
import java.util.*;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellRangeAddressList;
import org.apache.poi.xssf.usermodel.XSSFCell;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Component;

@Component
public class ImportWorkbook implements PassiveWorkbook {
    private static final int DATA_START = 2;
    private static final String ERROR_REASON_CODE = "errorReason";
    private static final String ERROR_REASON_LABEL = "错误原因";
    private static final int MAX_ROWS = 100000; // hardcode-ok: 工作簿内存与解析资源上限，不是业务容量策略
    private static final int MAX_COLUMNS = 512; // hardcode-ok: 工作簿解析资源上限

    // hardcode-ok: 有界十进制文本，覆盖常规 XLSX 数字跨度；不是业务精度。
    private static final int MAX_ATTRIBUTE_NUMBER_TEXT = 350;

    public byte[] template(List<ImportColumn> columns, Map<String, List<String>> dictionaries) {
        try (var book = new XSSFWorkbook();
                var out = new ByteArrayOutputStream()) {
            if (columns.isEmpty()
                    || columns.size() > MAX_COLUMNS
                    || columns.stream().anyMatch(c -> ERROR_REASON_CODE.equals(c.code())))
                throw invalid();
            var sheet = book.createSheet("data");
            var keys = sheet.createRow(0);
            var labels = sheet.createRow(1);
            var instructions = book.createSheet("instructions");
            boolean versioned = columns.stream().anyMatch(c -> c.code().startsWith("template_"));
            var textStyle = book.createCellStyle();
            textStyle.setDataFormat(book.createDataFormat().getFormat("@"));
            var font = book.createFont();
            font.setColor(IndexedColors.RED.getIndex());
            var requiredStyle = book.createCellStyle();
            requiredStyle.setFont(font);
            for (int i = 0; i < columns.size(); i++) {
                var column = columns.get(i);
                keys.createCell(i).setCellValue(column.code());
                var label = labels.createCell(i);
                label.setCellValue(
                        column.name() + (column.unit() == null ? "" : " (" + column.unit() + ")"));
                if (column.required()) label.setCellStyle(requiredStyle);
                var instruction = instructions.createRow(i);
                instruction.createCell(0).setCellValue(column.code());
                instruction.createCell(1).setCellValue(column.required() ? "必填" : "选填");
                instruction
                        .createCell(2)
                        .setCellValue(column.description() == null ? "" : column.description());
                var values =
                        column.dictionaryCode() == null
                                ? List.<String>of()
                                : dictionaries.getOrDefault(column.dictionaryCode(), List.of());
                instruction.createCell(3).setCellValue(String.join("、", values));
                if (!values.isEmpty()) {
                    String dictionarySheetName = "dict_" + i;
                    var dictionary = book.createSheet(dictionarySheetName);
                    for (int j = 0; j < values.size(); j++)
                        dictionary.createRow(j).createCell(0).setCellValue(values.get(j));
                    var name = book.createName();
                    name.setNameName("list_" + i);
                    name.setRefersToFormula(dictionarySheetName + "!$A$1:$A$" + values.size());
                    book.setSheetHidden(book.getSheetIndex(dictionary), true);
                    var helper = sheet.getDataValidationHelper();
                    var validation =
                            helper.createValidation(
                                    helper.createFormulaListConstraint(name.getNameName()),
                                    new CellRangeAddressList(DATA_START, MAX_ROWS, i, i));
                    validation.setShowErrorBox(true);
                    validation.setErrorStyle(DataValidation.ErrorStyle.STOP);
                    sheet.addValidationData(validation);
                }
                if (column.code().startsWith("template_")) sheet.setColumnHidden(i, true);
                if (versioned
                        && (column.type() == ImportValueType.TEXT
                                || column.type() == ImportValueType.CODE))
                    sheet.setDefaultColumnStyle(i, textStyle);
                sheet.setColumnWidth(i, 24 * 256);
            }
            sheet.createFreezePane(0, DATA_START);
            book.write(out);
            return out.toByteArray();
        } catch (IOException | IllegalArgumentException e) {
            throw invalid();
        }
    }

    public List<ImportRow> read(byte[] source, List<ImportColumn> columns) {
        try (var book = new XSSFWorkbook(new ByteArrayInputStream(source))) {
            requirePassive(book);
            var result = new ArrayList<ImportRow>();
            var definitions = new HashMap<String, ImportColumn>();
            for (var column : columns)
                if (ERROR_REASON_CODE.equals(column.code())
                        || definitions.put(column.code(), column) != null) throw invalid();
            boolean versioned = columns.stream().anyMatch(c -> c.code().startsWith("template_"));
            for (int s = 0; s < book.getNumberOfSheets(); s++) {
                var sheet = book.getSheetAt(s);
                // Q-202：所有页都已经过 requirePassive，只有可见业务页才参与预检和确认。
                if (book.getSheetVisibility(s) != SheetVisibility.VISIBLE
                        || "instructions".equals(sheet.getSheetName())) continue;
                if (sheet.getLastRowNum() > MAX_ROWS || sheet.getRow(0) == null) throw invalid();
                var header = sheet.getRow(0);
                if (header.getLastCellNum() > MAX_COLUMNS) throw invalid();
                int reasonColumn = errorReasonColumn(sheet);
                Map<Integer, ImportColumn> mapping = new LinkedHashMap<>();
                Set<String> seen = new HashSet<>();
                for (int c = 0; c < header.getLastCellNum(); c++) {
                    var cell = header.getCell(c);
                    if (cell == null || cell.getCellType() != CellType.STRING) throw invalid();
                    if (c == reasonColumn) continue;
                    var key = cell.getStringCellValue().trim();
                    if (!seen.add(key) || !definitions.containsKey(key)) throw invalid();
                    mapping.put(c, definitions.get(key));
                }
                if (columns.stream()
                        .anyMatch(
                                c ->
                                        (c.required() || c.code().startsWith("template_"))
                                                && !seen.contains(c.code()))) throw invalid();
                for (int r = DATA_START; r <= sheet.getLastRowNum(); r++) {
                    var row = sheet.getRow(r);
                    if (row == null) continue;
                    Map<String, Object> values = new LinkedHashMap<>();
                    boolean nonempty = false;
                    for (var entry : mapping.entrySet()) {
                        var value = value(row.getCell(entry.getKey()), entry.getValue(), versioned);
                        if (entry.getValue().code().startsWith("template_")
                                && value != null
                                && !value.toString().isBlank()) throw invalid();
                        nonempty |= value != null && !value.toString().isBlank();
                        values.put(entry.getValue().code(), value);
                    }
                    for (var cell : row) {
                        if (cell.getCellType() == CellType.BLANK) continue;
                        if (cell.getColumnIndex() == reasonColumn) {
                            if (cell.getCellType() != CellType.STRING) throw invalid();
                        } else if (!mapping.containsKey(cell.getColumnIndex())) throw invalid();
                    }
                    if (nonempty) result.add(new ImportRow(s, sheet.getSheetName(), r + 1, values));
                    if (result.size() > MAX_ROWS) throw invalid();
                }
            }
            if (versioned && result.isEmpty()) throw invalid();
            return List.copyOf(result);
        } catch (IOException | RuntimeException e) {
            throw invalid();
        }
    }

    private Object value(Cell cell, ImportColumn column, boolean preserveText) {
        if (cell == null || cell.getCellType() == CellType.BLANK) return null;
        return switch (cell.getCellType()) {
            case STRING ->
                    preserveText ? cell.getStringCellValue() : cell.getStringCellValue().trim();
            case BOOLEAN -> cell.getBooleanCellValue();
            case NUMERIC -> {
                if (DateUtil.isCellDateFormatted(cell)) {
                    var date = cell.getLocalDateTimeCellValue();
                    yield column.type() == ImportValueType.DATE
                            ? date.toLocalDate().toString()
                            : date.toString();
                }
                if (preserveText
                        && column.code().startsWith("attr.")
                        && (column.type() == ImportValueType.DECIMAL
                                || column.type() == ImportValueType.INTEGER)) {
                    // Q-091：参数的原值必须先进入模板校验，不能先经 double 舍入。
                    yield originalAttributeNumber((XSSFCell) cell);
                }
                yield BigDecimal.valueOf(cell.getNumericCellValue())
                        .stripTrailingZeros()
                        .toPlainString();
            }
            default -> throw invalid();
        };
    }

    private String originalAttributeNumber(XSSFCell cell) {
        String raw = cell.getRawValue();
        if (raw == null || raw.length() > MAX_ATTRIBUTE_NUMBER_TEXT) throw invalid();
        BigDecimal number = new BigDecimal(raw);
        if (Math.abs((long) number.scale()) > MAX_ATTRIBUTE_NUMBER_TEXT) throw invalid();
        // 原文长度与指数已受限；规范化只去掉末尾零，不改变数值。
        String plain = number.stripTrailingZeros().toPlainString();
        if (plain.length() > MAX_ATTRIBUTE_NUMBER_TEXT) throw invalid();
        return plain;
    }

    public byte[] errors(byte[] source, Map<ImportRowKey, List<ImportFieldError>> errors) {
        try (var book = new XSSFWorkbook(new ByteArrayInputStream(source));
                var out = new ByteArrayOutputStream()) {
            requirePassive(book);
            Map<Integer, Integer> errorColumns = new HashMap<>();
            for (int index = 0; index < book.getNumberOfSheets(); index++) {
                var sheet = book.getSheetAt(index);
                if (book.getSheetVisibility(index) != SheetVisibility.VISIBLE
                        || "instructions".equals(sheet.getSheetName())) continue;
                int column = errorReasonColumn(sheet);
                if (column < 0) continue;
                errorColumns.put(index, column);
                for (var row : sheet) {
                    if (row.getRowNum() < DATA_START) continue;
                    var previous = row.getCell(column);
                    if (previous != null) row.removeCell(previous);
                }
            }
            for (var entry : errors.entrySet()) {
                var key = entry.getKey();
                var sheet = book.getSheetAt(key.sheetIndex());
                int column =
                        errorColumns.computeIfAbsent(
                                key.sheetIndex(),
                                index -> {
                                    int next = sheet.getRow(0).getLastCellNum();
                                    sheet.getRow(0)
                                            .createCell(next)
                                            .setCellValue(ERROR_REASON_CODE);
                                    var labels = sheet.getRow(1);
                                    if (labels == null) labels = sheet.createRow(1);
                                    labels.createCell(next).setCellValue(ERROR_REASON_LABEL);
                                    return next;
                                });
                String reason =
                        entry.getValue().stream()
                                .map(
                                        e ->
                                                (e.columnKey() == null ? "" : e.columnKey() + ": ")
                                                        + e.message())
                                .collect(java.util.stream.Collectors.joining("；"));
                sheet.getRow(key.rowNumber() - 1).createCell(column).setCellValue(reason);
            }
            book.write(out);
            return out.toByteArray();
        } catch (IOException | RuntimeException e) {
            throw invalid();
        }
    }

    // Q-189：只认系统错误表的末列编码和标签，不以备注绕过整簿校验。
    private int errorReasonColumn(Sheet sheet) {
        var header = sheet.getRow(0);
        var labels = sheet.getRow(1);
        if (header == null || labels == null) return -1;
        int column = header.getLastCellNum() - 1;
        if (column < 1) return -1;
        var code = header.getCell(column);
        var label = labels.getCell(column);
        return code != null
                        && code.getCellType() == CellType.STRING
                        && ERROR_REASON_CODE.equals(code.getStringCellValue())
                        && label != null
                        && label.getCellType() == CellType.STRING
                        && ERROR_REASON_LABEL.equals(label.getStringCellValue())
                ? column
                : -1;
    }

    private void requirePassive(XSSFWorkbook book) {
        if (book.isMacroEnabled() || !book.getExternalLinksTable().isEmpty()) throw invalid();
        for (var sheet : book) {
            if (sheet.getLastRowNum() > MAX_ROWS) throw invalid();
            for (var row : sheet) {
                if (row.getLastCellNum() > MAX_COLUMNS) throw invalid();
                for (var cell : row) if (cell.getCellType() == CellType.FORMULA) throw invalid();
            }
        }
    }

    private BizException invalid() {
        return new BizException(ImportErrors.WORKBOOK_INVALID);
    }
}
