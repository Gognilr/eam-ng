package com.plant.eam.contractor.api;

import java.time.LocalDate;
import java.util.*;

/** 仅供已核权的单据办理方，返回当前事实，不直接决定许可。 */
public interface ContractorQualificationApi {
    record Evidence(
            boolean admitted,
            boolean blocked,
            boolean insured,
            Set<String> certificates,
            Set<String> passedLevels,
            int generation,
            LocalDate admittedUntil) {}

    Evidence check(UUID companyId, UUID personId);

    void violation(UUID companyId, UUID personId, UUID sourceId, int points);

    void attendance(UUID companyId, UUID personId, boolean cleared);

    static boolean purgeDue(LocalDate cleared, LocalDate lastEntry, LocalDate today, int months) {
        return cleared != null
                && months > 0
                && !today.isBefore(cleared.plusMonths(months))
                && (lastEntry == null || !lastEntry.isAfter(cleared));
    }
}
