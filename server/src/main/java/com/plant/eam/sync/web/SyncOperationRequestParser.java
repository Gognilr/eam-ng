package com.plant.eam.sync.web;

import com.plant.eam.sync.app.SyncContracts.OperationCommand;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** Parses the public operation shape and rejects client supplied identity attributes. */
final class SyncOperationRequestParser {

    private static final int OPERATION_CODE_MAX_LENGTH =
            64; // hardcode-ok: P4 6.4 syn_op_log.op_type varchar(64)

    private static final Set<String> ALLOWED_FIELDS =
            Set.of("opId", "seq", "opType", "entityId", "payload", "fileIds", "deviceTime");

    private SyncOperationRequestParser() {}

    static OperationCommand parse(JsonNode value) {
        if (value == null || !value.isObject()) {
            throw new IllegalArgumentException("同步操作必须为对象");
        }
        if (!ALLOWED_FIELDS.containsAll(value.propertyNames())) {
            throw new IllegalArgumentException("同步操作包含未声明字段");
        }
        UUID opId = uuid(value.get("opId"), "opId");
        JsonNode sequence = value.get("seq");
        if (sequence == null || !sequence.isIntegralNumber() || !sequence.canConvertToLong()) {
            throw new IllegalArgumentException("同步操作顺序号无效");
        }
        long seq = sequence.longValue();
        if (seq < 1) throw new IllegalArgumentException("同步操作顺序号无效");
        JsonNode operationCode = value.get("opType");
        if (operationCode == null
                || !operationCode.isTextual()
                || operationCode.asText().isBlank()
                || operationCode.asText().length() > OPERATION_CODE_MAX_LENGTH) {
            throw new IllegalArgumentException("同步操作类型无效");
        }
        UUID entityId =
                value.hasNonNull("entityId") ? uuid(value.get("entityId"), "entityId") : null;
        JsonNode payload = value.get("payload");
        if (payload == null || payload.isNull()) {
            throw new IllegalArgumentException("同步操作载荷不能为空");
        }
        JsonNode fileIdsNode = value.get("fileIds");
        if (fileIdsNode == null || !fileIdsNode.isArray()) {
            throw new IllegalArgumentException("同步操作文件编号必须为数组");
        }
        List<UUID> fileIds = fileIdsNode.valueStream().map(item -> uuid(item, "fileIds")).toList();
        JsonNode deviceTime = value.get("deviceTime");
        if (deviceTime == null || !deviceTime.isTextual()) {
            throw new IllegalArgumentException("终端时间无效");
        }
        OffsetDateTime parsedDeviceTime;
        try {
            parsedDeviceTime = OffsetDateTime.parse(deviceTime.asText());
        } catch (DateTimeParseException exception) {
            throw new IllegalArgumentException("终端时间无效", exception);
        }
        return new OperationCommand(
                opId, seq, operationCode.asText(), entityId, payload, fileIds, parsedDeviceTime);
    }

    private static UUID uuid(JsonNode value, String field) {
        if (value == null || !value.isTextual()) {
            throw new IllegalArgumentException("同步操作编号无效：" + field);
        }
        try {
            return UUID.fromString(value.asText());
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("同步操作编号无效：" + field, exception);
        }
    }
}
