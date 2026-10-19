package com.plant.eam.notify.domain;

import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/** 规格：P4 1.5/Q-168；任务完成不等于目标用户发送成功。 */
@Component
public class DingTalkResultPolicy {
    private static final int PROCESSING_COMPLETE = 2; // 官方 getsendprogress 协议值，不是业务阈值。

    public enum Outcome {
        PENDING,
        SENT,
        FAILED
    }

    public Outcome evaluate(JsonNode progress, JsonNode result, String target) {
        if (target == null
                || target.isBlank()
                || !completed(progress)
                || !ok(result)
                || !result.path("send_result").isObject()) return Outcome.PENDING;
        JsonNode details = result.path("send_result");
        for (String field :
                java.util.List.of(
                        "invalid_user_id_list",
                        "forbidden_user_id_list",
                        "failed_user_id_list",
                        "read_user_id_list",
                        "unread_user_id_list")) {
            JsonNode values = details.path(field);
            if (!values.isMissingNode() && !values.isNull() && !values.isArray())
                return Outcome.PENDING;
            if (values.isArray())
                for (JsonNode value : values) if (!value.isString()) return Outcome.PENDING;
        }
        JsonNode forbidden = details.path("forbidden_list");
        if (!forbidden.isMissingNode() && !forbidden.isNull() && !forbidden.isArray())
            return Outcome.PENDING;
        for (String field :
                java.util.List.of(
                        "invalid_user_id_list", "forbidden_user_id_list", "failed_user_id_list")) {
            if (contains(details.path(field), target)) return Outcome.FAILED;
        }
        if (forbidden.isArray()) {
            for (JsonNode value : forbidden) {
                if (!value.isObject() || !value.path("userid").isString()) return Outcome.PENDING;
                if (target.equals(value.path("userid").asString())) return Outcome.FAILED;
            }
        }
        return contains(details.path("read_user_id_list"), target)
                        || contains(details.path("unread_user_id_list"), target)
                ? Outcome.SENT
                : Outcome.PENDING;
    }

    public static boolean ok(JsonNode value) {
        return value != null
                && value.isObject()
                && value.path("errcode").isIntegralNumber()
                && value.path("errcode").longValue() == 0;
    }

    public static boolean completed(JsonNode value) {
        return ok(value)
                && value.path("progress").path("status").isIntegralNumber()
                && value.path("progress").path("status").intValue() == PROCESSING_COMPLETE;
    }

    private static boolean contains(JsonNode values, String target) {
        if (!values.isArray()) return false;
        for (JsonNode value : values) if (target.equals(value.asString())) return true;
        return false;
    }
}
