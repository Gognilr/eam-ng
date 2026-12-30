package com.plant.eam.common.imports;

import java.util.List;

public interface PassiveWorkbook {
    List<ImportRow> read(byte[] source, List<ImportColumn> columns);

    byte[] template(List<ImportColumn> columns, java.util.Map<String, List<String>> dictionaries);
}
