package com.plant.eam.common.imports;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** One spreadsheet row supplied to an import definition. */
public record ImportRow(
        int sheetIndex, String sheetName, int rowNumber, Map<String, Object> values) {

    public ImportRow {
        values = Collections.unmodifiableMap(new LinkedHashMap<>(Objects.requireNonNull(values)));
    }
}
