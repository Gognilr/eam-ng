package com.plant.eam.notify.support;

import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.iam.api.UserQueryApi;
import com.plant.eam.notify.api.*;
import com.plant.eam.notify.app.NotifyEscalationService;
import com.plant.eam.notify.app.NotifyService;
import com.plant.eam.support.DemoScenarioSupport;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import tools.jackson.databind.JsonNode;

public abstract class NotifyScenarioSupport extends DemoScenarioSupport {
    @Autowired protected NotifyApi notifyApi;
    @Autowired protected NotifyAdminApi notifyAdminApi;
    @Autowired protected NotifyEscalationService escalationService;
    @Autowired protected NotifyService notifyService;
    @Autowired protected UserQueryApi userQueryApi;

    @Override
    protected DemoUsers createDemoUsers() {
        DemoUsers users = super.createDemoUsers();
        var user = userQueryApi.user(users.authorUserId()).orElseThrow();
        UserPrincipal principal =
                new UserPrincipal(
                        user.id(),
                        user.personId(),
                        user.orgUnitId(),
                        "notify-automation",
                        false,
                        List.of("sys:notify:edit", "sys:notify:view"));
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(
                new UsernamePasswordAuthenticationToken(
                        principal, null, principal.getAuthorities()));
        SecurityContextHolder.setContext(context);
        return users;
    }

    @AfterEach
    void clearNotifyScenarioAuthentication() {
        SecurityContextHolder.clearContext();
    }

    protected void saveTemplate(String code) {
        notifyAdminApi.saveTemplate(
                new NotifyTemplateCommand(
                        code, "通知 {{docNumber}}", "单据 {{docNumber}} 提醒", "{{docNumber}} 有提醒"));
    }

    protected UUID saveRule(
            String eventCode,
            UUID recipientId,
            String templateCode,
            List<String> channels,
            String frequency,
            Integer repeatMinutes,
            boolean ackRequired,
            boolean respectQuiet,
            String mergeKey,
            String escalationJson)
            throws Exception {
        JsonNode recipients =
                objectMapper.readTree(
                        "[{\"type\":\"USERS\",\"userIds\":[\"" + recipientId + "\"]}]");
        JsonNode escalation = escalationJson == null ? null : objectMapper.readTree(escalationJson);
        return notifyAdminApi.saveRule(
                new NotifyRuleCommand(
                        null,
                        eventCode,
                        eventCode,
                        null,
                        recipients,
                        channels,
                        null,
                        frequency,
                        repeatMinutes,
                        escalation,
                        ackRequired,
                        respectQuiet,
                        templateCode,
                        mergeKey,
                        true));
    }

    protected void publish(String eventCode, Map<String, Object> variables, UUID docId) {
        notifyApi.publishEvent(
                new NotifyEventCommand(UUID.randomUUID(), eventCode, variables, "DEMO_REQ", docId));
    }

    protected UUID latestMessage(String eventCode, UUID recipientId) {
        return jdbcTemplate.queryForObject(
                "select id from sys.ntf_message where event_code = ? and recipient_id = ? order by created_at desc limit 1",
                UUID.class,
                eventCode,
                recipientId);
    }

    protected BizException captureBizException(Runnable action) {
        try {
            action.run();
        } catch (BizException exception) {
            return exception;
        }
        throw new AssertionError("预期操作被业务规则拒绝");
    }
}
