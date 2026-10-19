package com.plant.eam.ops.infra;

import com.plant.eam.config.api.ParamApi;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.MathContext;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;
import tools.jackson.core.JsonToken;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Q-338：只读当前Windows机保护状态；不访问NAS，不接受远程状态或自报身份。 */
@Component
public class WindowsNasStatusReader {
    // Q-416：协议形状/输入预算或已批准配置范围；不是参数默认值。
    private static final int PROTOCOL_ACCOUNT_TEXT_LIMIT = 200;
    private static final int PROTOCOL_DIRECTORY_TEXT_LIMIT = 1024;
    private static final int PROTOCOL_STATUS_AGE_MAX_MINUTES = 1440;
    private static final int PROTOCOL_DECIMAL_SCALE_MIN = -64;
    private static final int PROTOCOL_DECIMAL_SCALE_MAX = 64;
    private static final int PROTOCOL_NAS_FIELD_COUNT = 5;
    private static final int PROTOCOL_CAPACITY_FIELD_COUNT = 11;
    private static final int PROTOCOL_PERCENT_MAX = 100;

    private static final JsonFactory STRICT_JSON =
            JsonFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();
    private static final BigInteger MAX_UINT64 =
            BigInteger.ONE.shiftLeft(64).subtract(BigInteger.ONE);
    private final ParamApi parameters;
    private final ObjectMapper mapper;
    private final Clock clock;

    public WindowsNasStatusReader(ParamApi parameters, ObjectMapper mapper, Clock clock) {
        this.parameters = parameters;
        this.mapper = mapper;
        this.clock = clock;
    }

    public Sample read() {
        Process process = null;
        try {
            String monitor = parameters.requiredValue("ops.nas.monitor-account");
            String reader = parameters.requiredValue("ops.nas.reader-account");
            String directory = parameters.requiredValue("ops.nas.status-dir");
            int age = parameters.requiredInteger("ops.nas.max-age-min");
            if (!System.getProperty("os.name", "").startsWith("Windows")
                    || monitor == null
                    || reader == null
                    || directory == null
                    || monitor.isBlank()
                    || reader.isBlank()
                    || directory.isBlank()
                    // hardcode-ok: Q-338/Q-416：账号200/目录1024字符是子进程输入预算。
                    || monitor.length() > 200
                    || reader.length() > PROTOCOL_ACCOUNT_TEXT_LIMIT
                    || directory.length() > PROTOCOL_DIRECTORY_TEXT_LIMIT
                    // hardcode-ok: Q-338/Q-416：5..1440校验有效期参数范围，年龄来自ParamApi。
                    || age < 5
                    || age > PROTOCOL_STATUS_AGE_MAX_MINUTES) return unavailable();
            String absolute = Path.of(directory).toAbsolutePath().normalize().toString();
            if (!absolute.matches("^[A-Za-z]:[\\\\/].*")
                    || !Path.of(absolute).getFileName().toString().equalsIgnoreCase("nas-status"))
                return unavailable();
            String script;
            try (var input = getClass().getResourceAsStream("/ops/nas-status-reader.ps1")) {
                if (input == null) return unavailable();
                script =
                        new String(input.readAllBytes(), StandardCharsets.UTF_8)
                                .replace("\uFEFF", "");
            }
            String encoded =
                    Base64.getEncoder().encodeToString(script.getBytes(StandardCharsets.UTF_16LE));
            var builder =
                    new ProcessBuilder(
                            "C:/Windows/System32/WindowsPowerShell/v1.0/powershell.exe",
                            "-NoProfile",
                            "-NonInteractive",
                            "-EncodedCommand",
                            encoded);
            builder.redirectError(ProcessBuilder.Redirect.DISCARD);
            builder.environment().clear();
            builder.environment().put("SystemRoot", "C:\\Windows");
            builder.environment().put("WINDIR", "C:\\Windows");
            process = builder.start();
            final Process child = process;
            try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
                var output = executor.submit(() -> child.getInputStream().readNBytes(65537));
                try {
                    byte[] request =
                            mapper.writeValueAsBytes(
                                    Map.of(
                                            "path",
                                            absolute,
                                            "monitorAccount",
                                            monitor,
                                            "readerAccount",
                                            reader));
                    // hardcode-ok: Q-338/Q-416：4KiB为子进程stdin报文预算。
                    if (request.length > 4096) return unavailable();
                    try (var stdin = child.getOutputStream()) {
                        stdin.write(request);
                    }
                    if (!child.waitFor(10, TimeUnit.SECONDS) || child.exitValue() != 0)
                        return unavailable();
                    byte[] bytes = output.get(1, TimeUnit.SECONDS);
                    // hardcode-ok: Q-338/Q-416：64KiB为子进程stdout报文预算。
                    if (bytes.length == 0 || bytes.length > 65536) return unavailable();
                    // 严格解析完整单对象，避免宽松ObjectMapper丢失重复字段或尾随JSON。
                    BigDecimal rawPercent = null;
                    try (var parser = STRICT_JSON.createParser(bytes)) {
                        if (parser.nextToken() != JsonToken.START_OBJECT) return unavailable();
                        int depth = 1;
                        JsonToken token;
                        while (depth > 0 && (token = parser.nextToken()) != null) {
                            if (token == JsonToken.START_OBJECT || token == JsonToken.START_ARRAY)
                                depth++;
                            else if (token == JsonToken.END_OBJECT || token == JsonToken.END_ARRAY)
                                depth--;
                            // hardcode-ok: Q-338/Q-416：depth2标识capacity对象的usedPercent字段位置。
                            else if (depth == 2
                                    && "usedPercent".equals(parser.currentName())
                                    && (token == JsonToken.VALUE_NUMBER_INT
                                            || token == JsonToken.VALUE_NUMBER_FLOAT)) {
                                String literal = parser.getText();
                                // hardcode-ok: Q-338/Q-416：128字符为decimal原始字面量解析预算。
                                if (literal.length() > 128) return unavailable();
                                rawPercent = new BigDecimal(literal);
                                // hardcode-ok: Q-338/Q-416：正负64 scale/64精度为decimal解析资源预算。
                                if (rawPercent.precision() > 64
                                        || rawPercent.scale() < PROTOCOL_DECIMAL_SCALE_MIN
                                        || rawPercent.scale() > PROTOCOL_DECIMAL_SCALE_MAX)
                                    return unavailable();
                            }
                        }
                        if (depth != 0 || parser.nextToken() != null) return unavailable();
                    }
                    return validate(mapper.readTree(bytes), age, rawPercent);
                } finally {
                    child.destroyForcibly();
                    child.getInputStream().close();
                    output.cancel(true);
                }
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return unavailable();
        } catch (Exception exception) {
            // 路径、身份、原始状态和异常不进入HTTP、审计或日志。
            return unavailable();
        } finally {
            if (process != null) process.destroyForcibly();
        }
    }

    private Sample validate(JsonNode json, int age, BigDecimal rawPercent) {
        // hardcode-ok: Q-338/Q-416：NAS外层状态协议恰好五字段。
        if (json == null
                || !json.isObject()
                || json.size() != PROTOCOL_NAS_FIELD_COUNT
                || !json.path("schemaVersion").isIntegralNumber()
                || !json.path("schemaVersion").canConvertToInt()
                || json.path("schemaVersion").asInt() != 1
                || !json.path("observedAt").isString()
                || !json.path("alarmRequired").isBoolean()
                || !json.path("notification").isString()
                || !Set.of("NOT_CONFIGURED", "DISABLED", "NOT_REQUIRED", "ACKNOWLEDGED", "FAILED")
                        .contains(json.path("notification").asString())) return unavailable();
        var capacity = json.path("capacity");
        // hardcode-ok: Q-338/Q-416：capacity内层协议恰好十一字段。
        if (!capacity.isObject()
                || capacity.size() != PROTOCOL_CAPACITY_FIELD_COUNT
                || !capacity.path("schemaVersion").isIntegralNumber()
                || !capacity.path("schemaVersion").canConvertToInt()
                || capacity.path("schemaVersion").asInt() != 1
                || !capacity.path("state").isString()
                || !Set.of("AVAILABLE", "UNAVAILABLE").contains(capacity.path("state").asString())
                || !capacity.path("basis").isString()
                || !capacity.path("basis").asString().equals("CALLER_QUOTA")
                || !capacity.path("observedAt").isString()
                || !capacity.path("warning").isBoolean()
                || !capacity.path("thresholdPercent").isIntegralNumber()
                || !capacity.path("thresholdPercent").canConvertToInt()) return unavailable();
        int threshold = capacity.path("thresholdPercent").asInt();
        // hardcode-ok: Q-338/Q-416：100为百分比数学上界，阈值来自可信报文。
        if (threshold < 1 || threshold > 100) return unavailable();
        var observed = OffsetDateTime.parse(capacity.path("observedAt").asString());
        var published = OffsetDateTime.parse(json.path("observedAt").asString());
        var now = OffsetDateTime.now(clock);
        if (observed.isAfter(published) || published.isAfter(now)) return unavailable();
        boolean warning = capacity.path("warning").asBoolean();
        if (warning != json.path("alarmRequired").asBoolean()) return unavailable();
        boolean stale =
                observed.isBefore(now.minusMinutes(age))
                        || published.isBefore(now.minusMinutes(age));
        if (capacity.path("state").asString().equals("UNAVAILABLE")) {
            for (String key :
                    Set.of(
                            "capacityBytes",
                            "freeBytes",
                            "volumeFreeBytes",
                            "usedBytes",
                            "usedPercent"))
                if (!capacity.has(key) || !capacity.path(key).isNull()) return unavailable();
            if (!warning) return unavailable();
            return new Sample(
                    stale ? State.STALE : State.UNAVAILABLE,
                    observed,
                    threshold,
                    null,
                    null,
                    null,
                    null);
        }
        BigInteger total = uint64(capacity.path("capacityBytes"));
        BigInteger free = uint64(capacity.path("freeBytes"));
        BigInteger volumeFree = uint64(capacity.path("volumeFreeBytes"));
        BigInteger used = uint64(capacity.path("usedBytes"));
        if (total.signum() == 0
                || free.compareTo(total) > 0
                || free.compareTo(volumeFree) > 0
                || !total.subtract(free).equals(used)
                || !capacity.path("usedPercent").isNumber()) return unavailable();
        boolean calculated =
                used.multiply(BigInteger.valueOf(100))
                                .compareTo(total.multiply(BigInteger.valueOf(threshold)))
                        > 0;
        if (warning != calculated) return unavailable();
        if (rawPercent == null) return unavailable();
        var percent = rawPercent;
        var expected =
                new BigDecimal(used)
                        .multiply(BigDecimal.valueOf(100))
                        .divide(new BigDecimal(total), MathContext.DECIMAL128);
        // Q-338：容差只核对Windows decimal展示舍入；告警始终整数精确比较。
        // hardcode-ok: Q-338/Q-416：100为实测百分比数学上界，非告警策略。
        if (percent.signum() < 0
                || percent.compareTo(BigDecimal.valueOf(PROTOCOL_PERCENT_MAX)) > 0
                || percent.subtract(expected).abs().compareTo(new BigDecimal("1E-20")) > 0)
            return unavailable();
        if (stale) return new Sample(State.STALE, observed, threshold, null, null, null, null);
        return new Sample(
                calculated ? State.CAPACITY_WARNING : State.WITHIN_LIMIT,
                observed,
                threshold,
                total,
                free,
                used,
                percent);
    }

    private BigInteger uint64(JsonNode value) {
        if (!value.isIntegralNumber()) throw new IllegalArgumentException();
        var integer = new BigInteger(value.toString());
        if (integer.signum() < 0 || integer.compareTo(MAX_UINT64) > 0)
            throw new IllegalArgumentException();
        return integer;
    }

    private Sample unavailable() {
        return new Sample(State.UNAVAILABLE, null, null, null, null, null, null);
    }

    // hardcode-ok: 固定指标协议码，不是业务阈值。
    public enum State {
        UNAVAILABLE(0),
        WITHIN_LIMIT(1),
        CAPACITY_WARNING(2),
        STALE(3);
        private final int code;

        State(int code) {
            this.code = code;
        }

        public int code() {
            return code;
        }
    }

    public record Sample(
            State state,
            OffsetDateTime observedAt,
            Integer thresholdPercent,
            BigInteger capacityBytes,
            BigInteger freeBytes,
            BigInteger usedBytes,
            BigDecimal usedPercent) {}
}
