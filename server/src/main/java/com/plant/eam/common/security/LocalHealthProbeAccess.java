package com.plant.eam.common.security;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Enumeration;
import java.util.Locale;

/** 规格：Q-274，仅本机 socket 的无细节监控读，不信任代理转发身份。 */
public final class LocalHealthProbeAccess {
    public static final String PATH = "/internal/ops/health";

    private LocalHealthProbeAccess() {}

    public static boolean allows(HttpServletRequest request) {
        if (!"GET".equals(request.getMethod())
                || !PATH.equals(request.getRequestURI())
                || !request.getContextPath().isEmpty()
                || !"127.0.0.1".equals(request.getRemoteAddr())
                || !"127.0.0.1".equals(request.getLocalAddr())
                // hardcode-ok: Q-274/Q-416：固定127.0.0.1:8080监听器身份边界。
                || request.getLocalPort() != 8080
                || request.isSecure()
                || request.getQueryString() != null) {
            return false;
        }
        Enumeration<String> names = request.getHeaderNames();
        if (names == null) return false;
        while (names.hasMoreElements()) {
            String name = names.nextElement().toLowerCase(Locale.ROOT);
            if (name.equals("forwarded")
                    || name.startsWith("x-forwarded-")
                    || name.equals("x-real-ip")
                    || name.equals("x-client-cert-fingerprint")) {
                return false;
            }
        }
        return true;
    }
}
