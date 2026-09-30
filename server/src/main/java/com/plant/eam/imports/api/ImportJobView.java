package com.plant.eam.imports.api;

import com.plant.eam.common.imports.ImportRow;
import java.util.*;

public record ImportJobView(
        UUID id,
        String defCode,
        String status,
        String statusName,
        int version,
        int totalRows,
        int errorRows,
        int createdRows,
        int updatedRows,
        int failedRows,
        UUID errorFileId,
        UUID resultFileId,
        List<ImportRow> preview,
        List<Action> availableActions) {
    @io.swagger.v3.oas.annotations.media.Schema(name = "ImportJobAction")
    public record Action(String code, String name) {}
}
