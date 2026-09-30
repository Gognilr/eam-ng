package com.plant.eam.imports.scenario;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.common.imports.*;
import com.plant.eam.imports.app.ImportWorkbook;
import java.io.ByteArrayInputStream;
import java.util.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.*;

class AC_IMP_002_ErrorWorkbookTest {
    private final ImportWorkbook codec = new ImportWorkbook();
    private final List<ImportColumn> columns =
            List.of(
                    new ImportColumn("tagNo", "位号", ImportValueType.CODE, true, null, null, "唯一键"),
                    new ImportColumn(
                            "power", "功率", ImportValueType.DECIMAL, false, "kW", null, null));

    @Test
    @DisplayName("AC-IMP-002 原工作簿的 30 个错误行均保留原值和逐行错误原因")
    void everyErrorRowRetainsSourceAndReason() throws Exception {
        byte[] source = source(false);
        var rows = codec.read(source, columns);
        assertThat(rows).hasSize(30);
        assertThat(rows.getFirst().rowNumber()).isEqualTo(3);
        assertThat(rows.getFirst().values().get("tagNo")).isEqualTo("CONTROLLED-0");
        Map<ImportRowKey, List<ImportFieldError>> errors = new LinkedHashMap<>();
        for (var row : rows)
            errors.put(ImportRowKey.of(row), List.of(new ImportFieldError("power", "功率不能为空")));
        try (var result =
                new XSSFWorkbook(new ByteArrayInputStream(codec.errors(source, errors)))) {
            assertThat(result.getSheetAt(0).getLastRowNum()).isEqualTo(31);
            assertThat(result.getSheetAt(0).getRow(0).getCell(2).getStringCellValue())
                    .isEqualTo("errorReason");
            for (int row = 2; row < 32; row++) {
                assertThat(result.getSheetAt(0).getRow(row).getCell(0).getStringCellValue())
                        .isEqualTo("CONTROLLED-" + (row - 2));
                assertThat(result.getSheetAt(0).getRow(row).getCell(2).getStringCellValue())
                        .contains("power", "功率不能为空");
            }
        }
    }

    @Test
    @DisplayName("AC-IMP-002 公式和重复表头拒绝，不计算公式或输出其内容")
    void formulaAndDuplicateHeaderAreRejected() throws Exception {
        assertThatThrownBy(() -> codec.read(source(true), columns)).hasMessageContaining("工作簿");
        try (var book = new XSSFWorkbook(new ByteArrayInputStream(source(false)));
                var out = new java.io.ByteArrayOutputStream()) {
            book.getSheetAt(0).getRow(0).getCell(1).setCellValue("tagNo");
            book.write(out);
            assertThatThrownBy(() -> codec.read(out.toByteArray(), columns))
                    .hasMessageContaining("工作簿");
        }
    }

    private byte[] source(boolean formula) throws Exception {
        try (var book =
                        new XSSFWorkbook(
                                new ByteArrayInputStream(codec.template(columns, Map.of())));
                var out = new java.io.ByteArrayOutputStream()) {
            var sheet = book.getSheetAt(0);
            for (int i = 0; i < 30; i++) {
                var row = sheet.createRow(i + 2);
                row.createCell(0).setCellValue("CONTROLLED-" + i);
                if (formula) row.createCell(1).setCellFormula("1+1");
            }
            book.write(out);
            return out.toByteArray();
        }
    }
}
