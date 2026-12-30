package com.plant.eam.specialty.api;

import java.time.*;
import java.util.*;

/** 仅证明指定设备上的指定版专业原件，调用方另核适用性和交接要求。 */
public interface ProfessionalEvidenceApi {
    record Conclusion(
            UUID id,
            int version,
            UUID revision,
            UUID equipment,
            UUID installation,
            String kind,
            String code,
            String status,
            String result,
            OffsetDateTime observed,
            UUID report,
            String reportNo,
            UUID order,
            UUID moc,
            Integer mocVersion,
            int round,
            int repairs,
            boolean current) {}

    Conclusion original(UUID equipment, UUID id, int version);

    record Origin(String type, UUID source, Integer version, UUID backlog) {}

    Origin source(UUID equipment, UUID id, int version);

    Compliance.ComplianceTask inspection(UUID id);
}
