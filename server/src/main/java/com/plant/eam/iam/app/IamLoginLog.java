package com.plant.eam.iam.app;

final class IamLoginLog {

    // hardcode-ok: P1 3.5 defines sys.iam_login_log.user_agent as varchar(300).
    private static final int USER_AGENT_MAX_LENGTH = 300;

    private IamLoginLog() {}

    static String truncateUserAgent(String userAgent) {
        return userAgent == null || userAgent.length() <= USER_AGENT_MAX_LENGTH
                ? userAgent
                : userAgent.substring(0, USER_AGENT_MAX_LENGTH);
    }
}
