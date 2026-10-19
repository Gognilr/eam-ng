package com.plant.eam.imports.app;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.common.api.BizException;
import com.plant.eam.common.imports.*;
import java.io.*;
import java.util.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.*;

class ImportWorkbookSafetyTest {
    @Test
    @DisplayName("隐藏及说明工作表的单元格公式拒绝，错误文件不得重新分发主动内容")
    void hiddenCellFormulasAreRejectedBeforeReadAndErrorExport() throws Exception {
        var workbook = new ImportWorkbook();
        var columns =
                List.of(
                        new ImportColumn(
                                "code", "编码", ImportValueType.CODE, true, null, null, null));
        byte[] template = workbook.template(columns, Map.of());
        byte[] active;
        try (var book = new XSSFWorkbook(new ByteArrayInputStream(template));
                var out = new ByteArrayOutputStream()) {
            var hidden = book.createSheet("hidden-active");
            hidden.createRow(0).createCell(0).setCellFormula("1+1");
            book.setSheetHidden(book.getSheetIndex(hidden), true);
            book.write(out);
            active = out.toByteArray();
        }
        assertThatThrownBy(() -> workbook.read(active, columns)).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> workbook.errors(active, Map.of()))
                .isInstanceOf(BizException.class);
        assertThat(workbook.read(template, columns)).isEmpty();
    }
}
