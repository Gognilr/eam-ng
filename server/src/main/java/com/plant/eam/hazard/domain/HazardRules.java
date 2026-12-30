package com.plant.eam.hazard.domain;

import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;

public final class HazardRules {
    private static final int TEXT_LENGTH = 500;

    private HazardRules() {}

    public static String reason(String value) {
        if (value == null || value.isBlank() || value.length() > TEXT_LENGTH)
            throw new BizException(CommonErrors.BAD_REQUEST);
        return value.strip();
    }

    public static String stage(boolean evidence, boolean assigned) {
        return evidence && assigned ? "PENDING_VERIFY" : "DRAFT";
    }

    public static boolean newer(Integer prior, int next) {
        return next >= 0 && (prior == null || next > prior);
    }
}
