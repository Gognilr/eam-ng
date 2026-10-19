package com.plant.eam.ops.infra;

import com.plant.eam.ops.spi.RemoteHostMonitoringSample;
import com.plant.eam.ops.spi.RemoteHostMonitoringSample.DiskState;
import com.plant.eam.ops.spi.RemoteHostMonitoringSample.TimeState;
import com.plant.eam.ops.spi.TimeOffsetSample;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.MathContext;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.Objects;
import java.util.Set;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Q-381：仅真实mTLS传输后调用；没有网络入口，也不接受客户端自报身份。 */
final class RemoteHostMonitorStatusDecoder {
    // Q-416：协议形状/输入预算或已批准配置范围；不是参数默认值。
    private static final int PROTOCOL_STATUS_BYTE_LIMIT = 65536;
    private static final int PROTOCOL_SAMPLE_AGE_MAX_SECONDS = 300;
    private static final int PROTOCOL_STATUS_AGE_MAX_SECONDS = 86400;
    private static final int PROTOCOL_PERCENT_MAX = 100;

    // hardcode-ok: 以下仅技术形状/精度预算，业务阈值全部由受控调用者提供。
    private static final BigInteger MAX_UINT64 =
            BigInteger.ONE.shiftLeft(64).subtract(BigInteger.ONE);
    private static final BigDecimal PERCENT = BigDecimal.valueOf(100);
    private static final BigDecimal MAX_DECIMAL = new BigDecimal("79228162514264337593543950335");
    private static final BigDecimal DISPLAY_TOLERANCE = new BigDecimal("1E-20");
    private static final JsonFactory STRICT_JSON =
            JsonFactory.builder()
                    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                    .streamReadConstraints(
                            StreamReadConstraints.builder()
                                    .maxNestingDepth(16)
                                    .maxStringLength(256)
                                    .maxNumberLength(128)
                                    .build())
                    .build();
    private static final JsonMapper JSON =
            JsonMapper.builder(STRICT_JSON)
                    .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                    .build();
    private static final Set<String> NOTIFICATIONS =
            Set.of("NOT_CONFIGURED", "DISABLED", "NOT_REQUIRED", "ACKNOWLEDGED", "FAILED");
    private final Clock clock;

    RemoteHostMonitorStatusDecoder(Clock clock) {
        this.clock = Objects.requireNonNull(clock);
    }

    RemoteHostMonitoringSample decode(
            byte[] bytes,
            RemoteHostMonitorEndpoint.Role expectedRole,
            BigDecimal timeThreshold,
            int timeSampleAgeSeconds,
            int statusAgeSeconds,
            int diskThresholdPercent)
            throws IOException {
        try {
            // hardcode-ok: Q-381/Q-416：64KiB为状态报文解析资源预算。
            if (bytes == null
                    || bytes.length == 0
                    || bytes.length > PROTOCOL_STATUS_BYTE_LIMIT
                    || expectedRole == null
                    || timeThreshold == null
                    || timeThreshold.signum() <= 0
                    // hardcode-ok: Q-382/Q-416：1..300校验采样有效期参数范围，值来自ParamApi。
                    || timeSampleAgeSeconds < 1
                    || timeSampleAgeSeconds > PROTOCOL_SAMPLE_AGE_MAX_SECONDS
                    // hardcode-ok: Q-382/Q-416：1..86400校验整份状态有效期范围，值来自ParamApi。
                    || statusAgeSeconds < 1
                    || statusAgeSeconds > PROTOCOL_STATUS_AGE_MAX_SECONDS
                    // hardcode-ok: Q-381/Q-416：100为百分比数学上界，阈值来自参数。
                    || diskThresholdPercent < 1
                    || diskThresholdPercent > PROTOCOL_PERCENT_MAX) throw invalid();
            decimalBudget(timeThreshold, 28);
            if (timeThreshold.compareTo(MAX_DECIMAL) > 0) throw invalid();
            String text =
                    StandardCharsets.UTF_8
                            .newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT)
                            .decode(ByteBuffer.wrap(bytes))
                            .toString();
            JsonNode root;
            try (var parser = STRICT_JSON.createParser(text)) {
                root = JSON.readTree(parser);
                if (parser.nextToken() != null) throw invalid();
            }
            fields(
                    root,
                    "schemaVersion",
                    "observedAt",
                    "hostRole",
                    "time",
                    "disk",
                    "alarmRequired",
                    "notification");
            version(root);
            if (!expectedRole.name().equals(string(root.path("hostRole")))) throw invalid();
            OffsetDateTime published = timestamp(root.path("observedAt"));
            OffsetDateTime now = OffsetDateTime.now(clock);
            if (published.isAfter(now)) throw invalid();
            String notification = string(root.path("notification"));
            if (!NOTIFICATIONS.contains(notification)) throw invalid();
            boolean declaredAlarm = bool(root.path("alarmRequired"));
            var time =
                    evaluateTime(root.path("time"), published, timeThreshold, timeSampleAgeSeconds);
            var disk = evaluateDisk(root.path("disk"), published, diskThresholdPercent);
            boolean originalAlarm =
                    !string(root.path("time").path("classification")).equals("WITHIN_LIMIT")
                            || bool(root.path("disk").path("warning"));
            if (declaredAlarm != originalAlarm
                    || declaredAlarm && notification.equals("NOT_REQUIRED")
                    || !declaredAlarm && notification.equals("ACKNOWLEDGED")) throw invalid();
            OffsetDateTime cutoff = now.minusSeconds(statusAgeSeconds);
            boolean stale = published.isBefore(cutoff) || disk.observedAt().isBefore(cutoff);
            TimeState timeState = stale ? TimeState.STALE : time.state();
            DiskState diskState = stale ? DiskState.STALE : disk.state();
            boolean alarm =
                    timeState != TimeState.WITHIN_LIMIT || diskState != DiskState.WITHIN_LIMIT;
            return new RemoteHostMonitoringSample(
                    expectedRole.name(),
                    published,
                    time.sample(),
                    timeState,
                    timeThreshold,
                    diskState,
                    diskThresholdPercent,
                    disk.maximumUsedPercent(),
                    alarm,
                    notification);
        } catch (Exception exception) {
            throw invalid(); // 不输出原JSON、身份、配置或异常正文。
        } finally {
            if (bytes != null) Arrays.fill(bytes, (byte) 0);
        }
    }

    private static TimeEvaluation evaluateTime(
            JsonNode node, OffsetDateTime published, BigDecimal threshold, int maximumAgeSeconds)
            throws IOException {
        fields(
                node,
                "schemaVersion",
                "state",
                "observedAt",
                "offsetSeconds",
                "roundTripSeconds",
                "errorEstimateSeconds",
                "classification",
                "thresholdSeconds");
        version(node);
        if (number(node.path("thresholdSeconds")).compareTo(threshold) != 0) throw invalid();
        OffsetDateTime observed = timestamp(node.path("observedAt"));
        if (observed.isAfter(published)) throw invalid();
        String state = string(node.path("state"));
        String declared = string(node.path("classification"));
        if (state.equals("UNAVAILABLE")) {
            if (!node.path("offsetSeconds").isNull()
                    || !node.path("roundTripSeconds").isNull()
                    || !node.path("errorEstimateSeconds").isNull()
                    || !Set.of("UNAVAILABLE", "STALE").contains(declared)) throw invalid();
            return new TimeEvaluation(
                    new TimeOffsetSample("UNAVAILABLE", null, null, null, observed),
                    TimeState.valueOf(declared));
        }
        if (!state.equals("AVAILABLE")) throw invalid();
        BigDecimal offset = timeNumber(node.path("offsetSeconds"));
        BigDecimal roundTrip = timeNumber(node.path("roundTripSeconds"));
        BigDecimal error = timeNumber(node.path("errorEstimateSeconds"));
        if (roundTrip.signum() < 0 || error.signum() < 0) throw invalid();
        BigDecimal absolute = offset.abs();
        if (absolute.add(error).compareTo(MAX_DECIMAL) > 0) throw invalid();
        TimeState computed =
                absolute.subtract(error).compareTo(threshold) >= 0
                        ? TimeState.SKEW
                        : absolute.add(error).compareTo(threshold) < 0
                                ? TimeState.WITHIN_LIMIT
                                : TimeState.INDETERMINATE;
        if (!computed.name().equals(declared)) throw invalid();
        if (observed.isBefore(published.minusSeconds(maximumAgeSeconds)))
            computed = TimeState.STALE;
        return new TimeEvaluation(
                new TimeOffsetSample(
                        "AVAILABLE",
                        finiteDouble(offset),
                        finiteDouble(roundTrip),
                        finiteDouble(error),
                        observed),
                computed);
    }

    private static DiskEvaluation evaluateDisk(
            JsonNode node, OffsetDateTime published, int threshold) throws IOException {
        fields(node, "schemaVersion", "observedAt", "status", "warning", "volumes");
        version(node);
        OffsetDateTime observed = timestamp(node.path("observedAt"));
        if (observed.isAfter(published)) throw invalid();
        String status = string(node.path("status"));
        boolean declaredWarning = bool(node.path("warning"));
        JsonNode volumes = node.path("volumes");
        if (!volumes.isArray()) throw invalid();
        if (status.equals("UNAVAILABLE")) {
            if (!volumes.isEmpty() || !declaredWarning) throw invalid();
            return new DiskEvaluation(DiskState.UNAVAILABLE, observed, null);
        }
        // hardcode-ok: Q-381/Q-416：128为状态协议卷集合资源预算。
        if (!status.equals("AVAILABLE") || volumes.isEmpty() || volumes.size() > 128)
            throw invalid();
        boolean warning = false;
        BigDecimal peak = BigDecimal.ZERO;
        int point = 0;
        for (JsonNode volume : volumes) {
            fields(
                    volume,
                    "point",
                    "capacityBytes",
                    "freeBytes",
                    "usedBytes",
                    "usedPercent",
                    "warning");
            if (!volume.path("point").isIntegralNumber()
                    || !volume.path("point").canConvertToInt()
                    || volume.path("point").asInt() != ++point) throw invalid();
            BigInteger capacity = uint64(volume.path("capacityBytes"));
            BigInteger free = uint64(volume.path("freeBytes"));
            BigInteger used = uint64(volume.path("usedBytes"));
            if (capacity.signum() <= 0
                    || free.compareTo(capacity) > 0
                    || !used.equals(capacity.subtract(free))) throw invalid();
            BigDecimal percent = number(volume.path("usedPercent"));
            BigDecimal expected =
                    new BigDecimal(used)
                            .multiply(PERCENT)
                            .divide(new BigDecimal(capacity), MathContext.DECIMAL128);
            if (percent.signum() < 0
                    || percent.compareTo(PERCENT) > 0
                    || percent.subtract(expected).abs().compareTo(DISPLAY_TOLERANCE) > 0)
                throw invalid();
            boolean over =
                    used.multiply(BigInteger.valueOf(100))
                                    .compareTo(capacity.multiply(BigInteger.valueOf(threshold)))
                            > 0;
            if (bool(volume.path("warning")) != over) throw invalid();
            warning |= over;
            peak = peak.max(expected); // 只显示峰值，不按展示舍入值判断策略。
        }
        if (warning != declaredWarning) throw invalid();
        return new DiskEvaluation(
                warning ? DiskState.CAPACITY_WARNING : DiskState.WITHIN_LIMIT, observed, peak);
    }

    private static void fields(JsonNode node, String... keys) throws IOException {
        Set<String> allowed = Set.of(keys);
        if (node == null
                || !node.isObject()
                || node.size() != allowed.size()
                || !allowed.containsAll(node.propertyNames())) throw invalid();
    }

    private static void version(JsonNode node) throws IOException {
        JsonNode value = node.path("schemaVersion");
        if (!value.isIntegralNumber() || !value.canConvertToInt() || value.asInt() != 1)
            throw invalid();
    }

    private static String string(JsonNode node) throws IOException {
        if (!node.isString()) throw invalid();
        return node.asString();
    }

    private static boolean bool(JsonNode node) throws IOException {
        if (!node.isBoolean()) throw invalid();
        return node.asBoolean();
    }

    private static OffsetDateTime timestamp(JsonNode node) throws IOException {
        String value = string(node);
        if (!value.matches(
                "[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(?:\\.[0-9]{1,9})?(?:Z|[+-][0-9]{2}:[0-9]{2})"))
            throw invalid();
        return OffsetDateTime.parse(value);
    }

    private static BigInteger uint64(JsonNode node) throws IOException {
        if (!node.isIntegralNumber()) throw invalid();
        BigInteger value = new BigInteger(node.asString());
        if (value.signum() < 0 || value.compareTo(MAX_UINT64) > 0) throw invalid();
        return value;
    }

    private static BigDecimal number(JsonNode node) throws IOException {
        if (!node.isNumber()) throw invalid();
        BigDecimal value = new BigDecimal(node.asString());
        decimalBudget(value, 128);
        return value;
    }

    private static BigDecimal timeNumber(JsonNode node) throws IOException {
        BigDecimal value = number(node);
        decimalBudget(value, 28);
        if (value.abs().compareTo(MAX_DECIMAL) > 0) throw invalid();
        finiteDouble(value);
        return value;
    }

    private static void decimalBudget(BigDecimal value, int budget) throws IOException {
        BigDecimal canonical = value.stripTrailingZeros();
        if (canonical.precision() > budget
                || canonical.scale() < -budget
                || canonical.scale() > budget) throw invalid();
    }

    private static double finiteDouble(BigDecimal value) throws IOException {
        double number = value.doubleValue();
        if (!Double.isFinite(number) || value.signum() != 0 && number == 0) throw invalid();
        return number;
    }

    private static IOException invalid() {
        return new IOException("远程主机监测状态未确认");
    }

    private record TimeEvaluation(TimeOffsetSample sample, TimeState state) {}

    private record DiskEvaluation(
            DiskState state, OffsetDateTime observedAt, BigDecimal maximumUsedPercent) {}
}
