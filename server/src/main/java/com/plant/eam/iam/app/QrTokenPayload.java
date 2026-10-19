package com.plant.eam.iam.app;

import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.regex.Pattern;

/** 规格：P1 3.2、3.5；Q-219、Q-229。 */
public final class QrTokenPayload {
    private static final Pattern CANONICAL = Pattern.compile("EAM1:USR:[0-9a-f]{32}");

    private QrTokenPayload() {}

    public static String generate(SecureRandom random) {
        byte[] token = new byte[16];
        random.nextBytes(token);
        return "EAM1:USR:" + HexFormat.of().formatHex(token);
    }

    public static boolean isCanonical(String payload) {
        return payload != null && CANONICAL.matcher(payload).matches();
    }
}
