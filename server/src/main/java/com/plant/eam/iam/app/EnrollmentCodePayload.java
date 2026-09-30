package com.plant.eam.iam.app;

import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import java.net.URI;

/** Builds the one-use enrollment payload from the explicit deployment URL. */
public final class EnrollmentCodePayload {

    private EnrollmentCodePayload() {}

    public static String build(String configuredBaseUrl, String code) {
        try {
            if (configuredBaseUrl == null
                    || configuredBaseUrl.isBlank()
                    || code == null
                    || code.isBlank()) {
                throw new BizException(CommonErrors.INTERNAL_ERROR);
            }
            URI uri = URI.create(configuredBaseUrl.strip());
            if (!"https".equalsIgnoreCase(uri.getScheme())
                    || uri.getHost() == null
                    || uri.getUserInfo() != null
                    || uri.getQuery() != null
                    || uri.getFragment() != null) {
                throw new BizException(CommonErrors.INTERNAL_ERROR);
            }
            String normalized = uri.toASCIIString();
            while (normalized.endsWith("/"))
                normalized = normalized.substring(0, normalized.length() - 1);
            return "EAM1:ENROLL:" + normalized + ":" + code;
        } catch (BizException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw new BizException(CommonErrors.INTERNAL_ERROR);
        }
    }
}
