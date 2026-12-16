package com.plant.eam.common.imports;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Read-only context shared by validation and upsert for an import job. */
public record ImportContext(
        Map<String, Object> params,
        UUID operatorId,
        Map<String, Object> references,
        Map<ImportRowKey, List<UUID>> fileIdsByRow) {

    public ImportContext {
        params = Collections.unmodifiableMap(new LinkedHashMap<>(Objects.requireNonNull(params)));
        references =
                Collections.unmodifiableMap(
                        new LinkedHashMap<>(Objects.requireNonNull(references)));
        Objects.requireNonNull(fileIdsByRow);
        Map<ImportRowKey, List<UUID>> files = new LinkedHashMap<>();
        fileIdsByRow.forEach(
                (key, ids) ->
                        files.put(
                                Objects.requireNonNull(key),
                                List.copyOf(Objects.requireNonNull(ids))));
        fileIdsByRow = Collections.unmodifiableMap(files);
    }

    public ImportContext(
            Map<String, Object> params, UUID operatorId, Map<String, Object> references) {
        this(params, operatorId, references, Map.of());
    }

    public UUID jobId() {
        return (UUID) references.get("jobId");
    }

    public boolean confirming() {
        return Boolean.TRUE.equals(references.get("confirming"));
    }

    public String sourceHash() {
        return (String) references.get("sourceHash");
    }

    public List<UUID> fileIds(ImportRow row) {
        return fileIdsByRow.getOrDefault(ImportRowKey.of(row), List.of());
    }
}
