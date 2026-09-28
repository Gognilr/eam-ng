package com.plant.eam.common.imports;

/** Stable workbook location used to associate uploaded files with an import row. */
public record ImportRowKey(int sheetIndex, int rowNumber) {

    public ImportRowKey {
        if (sheetIndex < 0 || rowNumber < 1) {
            throw new IllegalArgumentException("导入行位置无效");
        }
    }

    public static ImportRowKey of(ImportRow row) {
        return new ImportRowKey(row.sheetIndex(), row.rowNumber());
    }
}
