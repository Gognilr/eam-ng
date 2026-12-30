package com.plant.eam.contractor.domain;

import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.contractor.api.ContractorQualificationApi.Evidence;
import java.time.LocalDate;
import java.util.*;

public final class GateRules {
    private GateRules() {}

    public static UUID owner(List<UUID> owners) {
        if (owners.isEmpty()
                || owners.stream().anyMatch(Objects::isNull)
                || new HashSet<>(owners).size() != 1)
            throw new BizException(CommonErrors.BAD_REQUEST);
        return owners.getFirst();
    }

    public static boolean worker(String type, boolean eligible) {
        return "CONSTRUCTION".equals(type) && eligible;
    }

    public static void escort(String type, boolean required, UUID person) {
        if ((required || !"CONSTRUCTION".equals(type)) && person == null)
            throw new BizException(CommonErrors.BAD_REQUEST);
    }

    public static boolean leader(boolean camera, boolean key, long days, int threshold) {
        return camera || key || days > threshold;
    }

    public static boolean qualified(Evidence e, Set<String> certs, Set<String> levels) {
        return e.admitted()
                && !e.blocked()
                && e.insured()
                && e.certificates().containsAll(certs)
                && e.passedLevels().containsAll(levels);
    }

    public static boolean current(String state, LocalDate from, LocalDate to, LocalDate date) {
        return "VALID".equals(state) && !date.isBefore(from) && !date.isAfter(to);
    }

    public static Optional<LocalDate> end(List<LocalDate> dates) {
        return dates.stream().max(Comparator.naturalOrder());
    }

    public static boolean manual(String mode, String status) {
        return mode.equals("NONE") || "DOWN".equals(status);
    }

    public static Set<String> differences(
            Map<String, LocalDate> expected, Map<String, LocalDate> actual) {
        var result = new TreeSet<>(expected.keySet());
        result.addAll(actual.keySet());
        result.removeIf(k -> Objects.equals(expected.get(k), actual.get(k)));
        return result;
    }
}
