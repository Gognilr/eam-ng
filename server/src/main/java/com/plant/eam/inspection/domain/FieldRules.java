package com.plant.eam.inspection.domain;

import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import java.util.*;

public final class FieldRules {
    private FieldRules() {}

    public static boolean switchable(
            UUID out, UUID in, String a, String b, boolean running, boolean standbyRunning) {
        return out != null
                && in != null
                && !out.equals(in)
                && "RUNNING".equals(a)
                && "STANDBY".equals(b)
                && running
                && !standbyRunning;
    }

    public static List<UUID> units(List<UUID> ids) {
        if (ids.isEmpty() || new HashSet<>(ids).size() != ids.size())
            throw new BizException(CommonErrors.BAD_REQUEST);
        return List.copyOf(ids);
    }

    public static void result(String code, String note) {
        if (!Set.of("OK", "NA", "ISSUE").contains(code)
                || "ISSUE".equals(code) && (note == null || note.isBlank()))
            throw new BizException(CommonErrors.BAD_REQUEST);
    }

    public static List<String> columns(List<String> expected, List<String> actual) {
        if (expected.isEmpty()
                || expected.size() != actual.size()
                || new HashSet<>(actual).size() != actual.size()
                || !new HashSet<>(actual).equals(new HashSet<>(expected)))
            throw new BizException(CommonErrors.BAD_REQUEST);
        return List.copyOf(actual);
    }
}
