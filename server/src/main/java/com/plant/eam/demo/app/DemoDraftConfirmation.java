package com.plant.eam.demo.app;

import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.module.SyncExecutionContext;
import com.plant.eam.common.module.SyncOperationHandler;
import com.plant.eam.demo.app.DemoRequestService.DraftOrigin;
import com.plant.eam.file.api.MobilePhotoCheck;
import com.plant.eam.iam.api.MobileIdentityApi;
import java.time.DateTimeException;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/** P5 §4.1 / Q-669 只处理本人本机新发起的在线确认，原草稿时间不参与 P4 在线身份判定。 */
@Component
@Profile({"dev", "test"})
public class DemoDraftConfirmation implements SyncOperationHandler {
    // RFC 9562 §4.1：UuidV7Generator 写入的变体位为 10，UUID.variant() 返回 2。
    private static final int RFC_9562_VARIANT = 2;
    private static final Set<String> REQUIRED = Set.of("draft", "owner", "localOpId", "filledAt");
    private static final Set<String> WITH_PHOTO =
            Set.of("draft", "owner", "localOpId", "filledAt", "capturedAt", "sha256");

    private final DemoRequestSync requests;
    private final MobileIdentityApi identity;
    private final MobilePhotoCheck photos;

    public DemoDraftConfirmation(
            DemoRequestSync requests, MobileIdentityApi identity, MobilePhotoCheck photos) {
        this.requests = requests;
        this.identity = identity;
        this.photos = photos;
    }

    @Override
    public String moduleCode() {
        return requests.moduleCode();
    }

    @Override
    public String operationCode() {
        return "demo.request.confirm";
    }

    @Override
    public Set<String> allowedDeviceKinds() {
        return requests.allowedDeviceKinds();
    }

    @Override
    public ScopeDecision validateScope(SyncExecutionContext context, Operation operation) {
        // P4 首次及丢响应核对都经过这里。owner 只能用于拒绝不一致，不能用于查找或登录用户。
        var terminal = identity.currentTerminal();
        var payload = operation.payload();
        if (!"SHARED".equals(context.deviceMode())
                || !"SHARED".equals(terminal.mode())
                || !terminal.deviceId().equals(context.deviceId())
                || terminal.deviceNo() == null
                || terminal.deviceNo().isBlank()
                || payload == null
                || !payload.path("owner").isTextual()
                || !(context.userId() + "|" + terminal.deviceNo())
                        .equals(payload.get("owner").asString())) {
            return new ScopeDecision(false, null, null);
        }
        return requests.validateScope(context, operation);
    }

    @Override
    public Decision apply(SyncExecutionContext context, Operation operation, boolean timeSuspect) {
        JsonNode payload = operation.payload();
        var origin = timeSuspect ? null : parseOrigin(operation, payload);
        if (origin == null
                || (!operation.fileIds().isEmpty()
                        && !photos.matches(
                                operation.fileIds().getFirst(),
                                payload.get("sha256").asString()))) {
            return new Decision(
                    Decision.Status.REJECTED, CommonErrors.VALIDATION_FAILED.code(), "本机草稿来源或照片无效");
        }
        return requests.create(context, operation, payload.get("draft"), origin);
    }

    private static DraftOrigin parseOrigin(Operation op, JsonNode payload) {
        boolean photo = !op.fileIds().isEmpty();
        var fields = photo ? WITH_PHOTO : REQUIRED;
        if (op.fileIds().size() > 1
                || payload == null
                || !payload.isObject()
                || payload.size() != fields.size()
                || !fields.containsAll(payload.propertyNames())
                || !payload.path("localOpId").isTextual()
                || !payload.path("filledAt").isTextual()
                || (photo
                        && (!payload.path("capturedAt").isTextual()
                                || !payload.path("sha256").isTextual()
                                || !payload.get("sha256").asString().matches("[0-9a-f]{64}"))))
            return null;
        try {
            String local = payload.get("localOpId").asString();
            UUID localOpId = UUID.fromString(local);
            String filledAt = payload.get("filledAt").asString();
            var filled = OffsetDateTime.parse(filledAt);
            var confirmed = op.deviceTime();
            if (!localOpId.toString().equals(local)
                    || localOpId.equals(op.opId())
                    || localOpId.equals(op.entityId())
                    || op.opId().equals(op.entityId())
                    || !confirmed.equals(confirmed.truncatedTo(ChronoUnit.MILLIS))
                    || filled.isAfter(confirmed)
                    || !matchesTime(localOpId, filled)
                    || !matchesTime(op.opId(), confirmed)) return null;
            var snapshot = new HashMap<String, String>();
            snapshot.put("confirmationId", op.opId().toString());
            snapshot.put("filledAt", filledAt);
            if (photo) {
                UUID file = op.fileIds().getFirst();
                String capturedAt = payload.get("capturedAt").asString();
                var captured = OffsetDateTime.parse(capturedAt);
                if (captured.isAfter(filled)
                        || !matchesTime(file, captured)
                        || file.equals(op.opId())
                        || file.equals(localOpId)
                        || file.equals(op.entityId())) return null;
                snapshot.put("capturedAt", capturedAt);
                snapshot.put("photoId", file.toString());
            }
            return new DraftOrigin(localOpId, Map.copyOf(snapshot));
        } catch (DateTimeException | IllegalArgumentException | ArithmeticException invalid) {
            return null;
        }
    }

    // 与 Android UuidV7Generator 一致。仅核对本机记录的一致性，不作为采集时身份的证明。
    private static boolean matchesTime(UUID id, OffsetDateTime time) {
        return id.version() == DemoRequestSync.UUID_V7_VERSION
                && id.variant() == RFC_9562_VARIANT
                && (id.getMostSignificantBits() >>> 16) == time.toInstant().toEpochMilli();
    }
}
