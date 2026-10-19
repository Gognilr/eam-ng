package com.plant.eam.notify.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class DingTalkResultPolicyTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final DingTalkResultPolicy policy = new DingTalkResultPolicy();

    @Test
    void requiresCompletedProgressAndExplicitRecipientSuccess() throws Exception {
        var successful =
                mapper.readTree(
                        "{\"errcode\":0,\"send_result\":{\"unread_user_id_list\":[\"synthetic-target\"]}}");
        assertThat(
                        policy.evaluate(
                                mapper.readTree("{\"errcode\":0,\"progress\":{\"status\":1}}"),
                                successful,
                                "synthetic-target"))
                .isEqualTo(DingTalkResultPolicy.Outcome.PENDING);
        assertThat(
                        policy.evaluate(
                                mapper.readTree("{\"errcode\":0,\"progress\":{\"status\":2}}"),
                                successful,
                                "synthetic-target"))
                .isEqualTo(DingTalkResultPolicy.Outcome.SENT);
        assertThat(
                        policy.evaluate(
                                mapper.readTree("{\"errcode\":0,\"progress\":{\"status\":2}}"),
                                successful,
                                "other-target"))
                .isEqualTo(DingTalkResultPolicy.Outcome.PENDING);
    }

    @Test
    void explicitFailureOverridesReadOrUnread() throws Exception {
        var progress = mapper.readTree("{\"errcode\":0,\"progress\":{\"status\":2}}");
        for (String field :
                java.util.List.of(
                        "invalid_user_id_list", "forbidden_user_id_list", "failed_user_id_list")) {
            var result = mapper.createObjectNode().put("errcode", 0);
            var details = result.putObject("send_result");
            details.putArray(field).add("synthetic-target");
            details.putArray("read_user_id_list").add("synthetic-target");
            assertThat(policy.evaluate(progress, result, "synthetic-target"))
                    .isEqualTo(DingTalkResultPolicy.Outcome.FAILED);
        }
        assertThat(
                        policy.evaluate(
                                progress,
                                mapper.readTree(
                                        "{\"errcode\":0,\"send_result\":{\"forbidden_list\":[{\"userid\":\"synthetic-target\"}]}}"),
                                "synthetic-target"))
                .isEqualTo(DingTalkResultPolicy.Outcome.FAILED);
    }

    @Test
    void malformedOrFailedApiResponseCannotConfirmDelivery() throws Exception {
        var progress = mapper.readTree("{\"errcode\":0,\"progress\":{\"status\":2}}");
        for (String value :
                java.util.List.of(
                        "{}",
                        "{\"errcode\":88}",
                        "{\"errcode\":0,\"send_result\":{}}",
                        "{\"send_result\":{\"read_user_id_list\":[\"synthetic-target\"]}}",
                        "{\"errcode\":0,\"send_result\":{\"failed_user_id_list\":true,\"read_user_id_list\":[\"synthetic-target\"]}}")) {
            assertThat(policy.evaluate(progress, mapper.readTree(value), "synthetic-target"))
                    .isEqualTo(DingTalkResultPolicy.Outcome.PENDING);
        }
    }
}
