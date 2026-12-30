package com.plant.eam.asset.app;

import static com.plant.eam.asset.app.RunEventAccess.*;

import com.plant.eam.asset.api.*;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.module.*;
import com.plant.eam.iam.api.MobileIdentityApi;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/** B01 §8.2。只处理 P4 认证并防重的原人原机操作，不接受自报来源或服务器计算值。 */
@Component
class RunEventSync implements SyncOperationHandler {
    private static final Set<String> FIELDS =
            Set.of("eventType", "version", "occurredAt", "remark", "confirmed", "inferredStopAt");
    private final MobileIdentityApi mobile;
    private final RunEventAccess access;
    private final RunEventCommands commands;

    RunEventSync(MobileIdentityApi mobile, RunEventAccess access, RunEventCommands commands) {
        this.mobile = mobile;
        this.access = access;
        this.commands = commands;
    }

    @Override
    public String moduleCode() {
        return "asset";
    }

    @Override
    public String operationCode() {
        return "asset.run-event.record";
    }

    @Override
    public Set<String> allowedDeviceKinds() {
        return Set.of("EX_PHONE", "EX_PAD");
    }

    void online() {
        var user = access.actor();
        if (user.loginType() == null
                || !Set.of("QR_PIN", "CARD_PIN", "PASSWORD").contains(user.loginType()))
            throw denied();
        var device = mobile.currentTerminal();
        if (device == null) throw denied();
        terminal(
                new SyncExecutionContext(
                        user.userId(),
                        user.personId(),
                        user.orgUnitId(),
                        user.deviceId(),
                        device.ownerOrgId(),
                        device.ownerUserId(),
                        user.loginType(),
                        user.deviceKind(),
                        user.deviceMode()));
    }

    private void terminal(SyncExecutionContext context) {
        var user = access.actor();
        if (context == null
                || user.deviceId() == null
                || user.personId() == null
                || user.orgUnitId() == null
                || user.loginType() == null
                || !mobile.currentUserWithinTerminalScope()) throw denied();
        var device = mobile.currentTerminal();
        if (device == null
                || !"ACTIVE".equals(device.status())
                || !user.deviceId().equals(device.deviceId())
                || device.deviceKind() == null
                || !allowedDeviceKinds().contains(device.deviceKind())
                || !device.deviceKind().equals(user.deviceKind())
                || !("SHARED".equals(device.mode())
                        || "PERSONAL".equals(device.mode())
                                && "EX_PHONE".equals(device.deviceKind()))
                || !device.mode().equals(user.deviceMode())
                || !context.equals(
                        new SyncExecutionContext(
                                user.userId(),
                                user.personId(),
                                user.orgUnitId(),
                                user.deviceId(),
                                device.ownerOrgId(),
                                device.ownerUserId(),
                                user.loginType(),
                                device.deviceKind(),
                                device.mode()))
                || access.actor() != user) throw denied();
    }

    @Override
    public ScopeDecision validateScope(SyncExecutionContext context, Operation operation) {
        try {
            terminal(context);
            var input = parse(operation);
            access.requireMobileScope(input.equipmentId());
            terminal(context);
            return new ScopeDecision(true, null, null);
        } catch (BizException failure) {
            return new ScopeDecision(false, failure.code(), failure.getMessage());
        }
    }

    @Override
    public Decision apply(SyncExecutionContext context, Operation operation, boolean timeSuspect) {
        if (timeSuspect)
            return new Decision(
                    Decision.Status.REJECTED, CommonErrors.VALIDATION_FAILED.code(), "请核对终端时间");
        var scope = validateScope(context, operation);
        if (!scope.allowed())
            return new Decision(Decision.Status.REJECTED, scope.code(), scope.message());
        return commands.mobile(
                parse(operation),
                operation.opId(),
                operation.deviceTime(),
                () -> terminal(context));
    }

    private RunEventCreate parse(Operation op) {
        if (op == null
                || !operationCode().equals(op.operationCode())
                || op.opId() == null
                || op.entityId() == null
                || op.deviceTime() == null
                || !op.fileIds().isEmpty()) throw bad();
        var p = op.payload();
        if (p == null
                || !p.isObject()
                || !FIELDS.containsAll(p.propertyNames())
                || !p.path("version").isIntegralNumber()
                || !p.get("version").canConvertToInt()
                || p.get("version").intValue() < 0
                || !p.path("eventType").isTextual()
                || p.hasNonNull("confirmed") && !p.get("confirmed").isBoolean()
                || p.hasNonNull("remark") && !p.get("remark").isTextual()) throw bad();
        try {
            return new RunEventCreate(
                    op.entityId(),
                    p.get("version").intValue(),
                    RunEventType.valueOf(p.get("eventType").asString()),
                    time(p, "occurredAt"),
                    p.hasNonNull("remark") ? p.get("remark").asString() : null,
                    p.hasNonNull("confirmed") ? p.get("confirmed").asBoolean() : null,
                    time(p, "inferredStopAt"));
        } catch (IllegalArgumentException | java.time.DateTimeException malformed) {
            throw bad();
        }
    }

    private OffsetDateTime time(JsonNode payload, String field) {
        if (!payload.hasNonNull(field)) return null;
        if (!payload.get(field).isTextual()) throw bad();
        return OffsetDateTime.parse(payload.get(field).asString());
    }
}
