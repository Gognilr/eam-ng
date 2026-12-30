package com.plant.eam.asset.app;

import static com.plant.eam.asset.app.VerificationCommandService.*;

import com.plant.eam.asset.app.VerificationSourceStore.Photo;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.module.SyncOperationHandler.Operation;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import tools.jackson.databind.JsonNode;

/** B01 §3.7。只解析白名单字段，禁止把本机时间和编号当作在线登录或签名证明。 */
record VerificationPayload(
        Submission input,
        String filledAt,
        UUID local,
        List<Photo> photos,
        UUID draftId,
        UUID confirmation,
        int version) {
    private static final int UUID_TIMESTAMP_SHIFT = 16;

    private static final int UUID_V7 = 7, RFC_VARIANT = 2;

    private static BizException invalid() {
        return new BizException(CommonErrors.VALIDATION_FAILED);
    }

    private static void fields(JsonNode node, String... names) {
        if (node == null || !node.isObject() || !Set.of(names).containsAll(node.propertyNames()))
            throw invalid();
    }

    private static String string(JsonNode node, String key) {
        if (!node.path(key).isTextual()) throw invalid();
        return node.get(key).asString();
    }

    private static String optional(JsonNode node, String key) {
        return node.hasNonNull(key) ? string(node, key) : null;
    }

    private static UUID uuid(JsonNode node, String key) {
        var text = string(node, key);
        var id = UUID.fromString(text);
        if (!id.toString().equals(text)) throw invalid();
        return id;
    }

    private static UUID ref(JsonNode node, String key) {
        return node.hasNonNull(key) ? uuid(node, key) : null;
    }

    private static Integer number(JsonNode node, String key) {
        if (!node.hasNonNull(key)) return null;
        if (!node.get(key).isIntegralNumber() || !node.get(key).canConvertToInt()) throw invalid();
        return node.get(key).intValue();
    }

    private static void unique(Set<UUID> seen, UUID id, OffsetDateTime at) {
        if (id == null
                || id.version() != UUID_V7
                || id.variant() != RFC_VARIANT
                || !seen.add(id)
                || at != null
                        && id.getMostSignificantBits() >>> UUID_TIMESTAMP_SHIFT
                                != at.toInstant().toEpochMilli()) throw invalid();
    }

    static VerificationPayload parse(Operation op, boolean draft, String owner, Clock clock) {
        try {
            JsonNode p = op.payload();
            if (p == null || !owner.equals(string(p, "owner"))) throw invalid();
            var now = op.deviceTime();
            if (now == null || !now.equals(now.truncatedTo(ChronoUnit.MILLIS))) throw invalid();
            var seen = new HashSet<UUID>();
            unique(seen, op.opId(), now);
            unique(seen, op.entityId(), null);
            if (!draft && p.has("draftId")) {
                fields(p, "owner", "draftId", "confirmationId", "version");
                UUID id = uuid(p, "draftId"), confirmation = uuid(p, "confirmationId");
                unique(seen, id, null);
                unique(seen, confirmation, null);
                var version = number(p, "version");
                if (!op.fileIds().isEmpty() || version == null || version < 0) throw invalid();
                return new VerificationPayload(
                        null, null, null, List.of(), id, confirmation, version);
            }
            if (draft)
                fields(
                        p,
                        "owner",
                        "target",
                        "result",
                        "proposed",
                        "photos",
                        "localOpId",
                        "filledAt");
            else fields(p, "owner", "target", "result", "proposed", "photos");
            var text = draft ? string(p, "filledAt") : now.toString();
            var filled = OffsetDateTime.parse(text);
            if (filled.isAfter(now)) throw invalid();
            var local = draft ? uuid(p, "localOpId") : null;
            if (draft) unique(seen, local, filled);
            var t = p.get("target");
            fields(
                    t,
                    "equipmentId",
                    "equipmentVersion",
                    "locationId",
                    "locationVersion",
                    "installationId");
            var target =
                    new Target(
                            ref(t, "equipmentId"),
                            number(t, "equipmentVersion"),
                            ref(t, "locationId"),
                            number(t, "locationVersion"),
                            ref(t, "installationId"));
            Proposal proposed = null;
            if (p.has("proposed")) {
                var v = p.get("proposed");
                fields(v, "name", "modelId", "serialNo", "useStatus", "techStatus");
                proposed =
                        new Proposal(
                                optional(v, "name"),
                                ref(v, "modelId"),
                                optional(v, "serialNo"),
                                optional(v, "useStatus"),
                                optional(v, "techStatus"));
            }
            var input =
                    validate(
                            new Submission(
                                    op.opId(),
                                    target,
                                    Result.valueOf(string(p, "result")),
                                    proposed,
                                    filled.toInstant()),
                            clock);
            var photos = new ArrayList<Photo>();
            var list = p.path("photos");
            if (!list.isArray() || list.size() != op.fileIds().size()) throw invalid();
            for (var node : list) {
                fields(node, "fileId", "capturedAt", "sha256");
                var file = uuid(node, "fileId");
                String at = string(node, "capturedAt"), sha = string(node, "sha256");
                var captured = OffsetDateTime.parse(at);
                unique(seen, file, captured);
                if (!file.equals(op.fileIds().get(photos.size()))
                        || !sha.matches("[0-9a-f]{64}")
                        || captured.isAfter(filled)) throw invalid();
                photos.add(new Photo(file, at, sha));
            }
            return new VerificationPayload(input, text, local, List.copyOf(photos), null, null, 0);
        } catch (DateTimeException | IllegalArgumentException | ArithmeticException invalid) {
            throw invalid();
        }
    }
}
