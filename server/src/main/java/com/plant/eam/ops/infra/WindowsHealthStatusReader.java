package com.plant.eam.ops.infra;

import com.plant.eam.config.api.ParamApi;
import com.plant.eam.ops.api.HealthMonitorView;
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
import tools.jackson.databind.ObjectMapper;

@Component
public class WindowsHealthStatusReader {
    // Q-416：协议形状/输入预算或已批准配置范围；不是参数默认值。
    private static final int PROTOCOL_ACCOUNT_TEXT_LIMIT = 200;
    private static final int PROTOCOL_DIRECTORY_TEXT_LIMIT = 1024;
    private static final int PROTOCOL_STATUS_AGE_MAX_MINUTES = 1440;
    private static final int PROTOCOL_HEALTH_FIELD_COUNT = 9;
    private static final int PROTOCOL_DATETIME_YEAR_MAX = 9999;

    private static final JsonFactory STRICT_JSON =
            JsonFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();
    private final ParamApi parameters;
    private final ObjectMapper mapper;
    private final Clock clock;

    public WindowsHealthStatusReader(ParamApi parameters, ObjectMapper mapper, Clock clock) {
        this.parameters = parameters;
        this.mapper = mapper;
        this.clock = clock;
    }

    public HealthMonitorView read() {
        Process process = null;
        try {
            String monitor = parameters.requiredValue("ops.health.monitor-account");
            String reader = parameters.requiredValue("ops.health.reader-account");
            String directory = parameters.requiredValue("ops.health.status-dir");
            int age = parameters.requiredInteger("ops.health.max-age-min");
            if (!System.getProperty("os.name", "").startsWith("Windows")
                    || monitor == null
                    || reader == null
                    || directory == null
                    || monitor.isBlank()
                    || reader.isBlank()
                    || directory.isBlank()
                    // hardcode-ok: Q-284/Q-416：账号200/目录1024字符是子进程输入预算。
                    || monitor.length() > 200
                    || reader.length() > PROTOCOL_ACCOUNT_TEXT_LIMIT
                    || directory.length() > PROTOCOL_DIRECTORY_TEXT_LIMIT
                    // hardcode-ok: Q-284/Q-416：5..1440校验有效期参数范围，年龄来自ParamApi。
                    || age < 5
                    || age > PROTOCOL_STATUS_AGE_MAX_MINUTES) return unavailable();
            Path local = Path.of(directory).toAbsolutePath().normalize();
            String absolute = local.toString();
            if (!absolute.matches("^[A-Za-z]:[\\/].*")) return unavailable();
            // 规格：Q-284；固定脚本先核对Fixed盘，再逐级拒绝重解析点，不先访问任意配置目录。
            String script;
            try (var input = getClass().getResourceAsStream("/ops/health-status-reader.ps1")) {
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
                var output = executor.submit(() -> child.getInputStream().readNBytes(8193));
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
                    // hardcode-ok: Q-340/Q-416：4KiB为子进程stdin报文预算。
                    if (request.length > 4096) return unavailable();
                    try (var stdin = child.getOutputStream()) {
                        stdin.write(request);
                    }
                    if (!child.waitFor(10, TimeUnit.SECONDS) || child.exitValue() != 0)
                        return unavailable();
                    byte[] bytes = output.get(1, TimeUnit.SECONDS);
                    // hardcode-ok: Q-340/Q-416：8KiB为子进程stdout报文预算。
                    if (bytes.length == 0 || bytes.length > 8192) return unavailable();
                    // Q-340：对原状态解析，不能由PowerShell摘要提前丢失重复字段。
                    try (var parser = STRICT_JSON.createParser(bytes)) {
                        if (parser.nextToken() != JsonToken.START_OBJECT) return unavailable();
                        parser.skipChildren();
                        if (parser.nextToken() != null) return unavailable();
                    }
                    var json = mapper.readTree(bytes);
                    // hardcode-ok: Q-340/Q-416：健康状态协议恰好九字段。
                    if (json == null
                            || !json.isObject()
                            || json.size() != PROTOCOL_HEALTH_FIELD_COUNT
                            || !json.path("schemaVersion").isIntegralNumber()
                            || !json.path("schemaVersion").canConvertToInt()
                            || json.path("schemaVersion").asInt() != 1
                            || !json.path("notification").isString()
                            || !Set.of(
                                            "NOT_CONFIGURED",
                                            "DISABLED",
                                            "NOT_REQUIRED",
                                            "ACKNOWLEDGED",
                                            "FAILED")
                                    .contains(json.path("notification").asString())
                            || !json.path("status").isString()
                            || !json.path("observedAt").isString()
                            || !json.path("consecutiveFailures").isIntegralNumber()
                            || !json.path("consecutiveFailures").canConvertToInt())
                        return unavailable();
                    for (String key :
                            Set.of(
                                    "restartAttempted",
                                    "restartSucceeded",
                                    "restartBlocked",
                                    "alarmRequired"))
                        if (!json.path(key).isBoolean()) return unavailable();
                    String status = json.path("status").asString();
                    if (!Set.of(
                                    "UP",
                                    "DOWN",
                                    "MONITOR_FAILED",
                                    "SKIPPED_MAINTENANCE",
                                    "UNRESOLVED_MAINTENANCE")
                            .contains(status)) return unavailable();
                    String rawObserved = json.path("observedAt").asString();
                    if (!rawObserved.matches(
                            "\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{7}[+-]\\d{2}:\\d{2}"))
                        return unavailable();
                    OffsetDateTime observed = OffsetDateTime.parse(rawObserved);
                    // hardcode-ok: Q-340 保留.NET DateTimeOffset格式边界，不是业务时限。
                    int utcYear =
                            observed.withOffsetSameInstant(java.time.ZoneOffset.UTC).getYear();
                    // hardcode-ok: Q-340/Q-416：年份1..9999是Windows DateTimeOffset互操作范围。
                    if (observed.getYear() < 1
                            || utcYear < 1
                            || utcYear > PROTOCOL_DATETIME_YEAR_MAX
                            // hardcode-ok: Q-340/Q-416：正负14小时是Windows DateTimeOffset偏移范围。
                            || Math.abs(observed.getOffset().getTotalSeconds()) > 14 * 3600)
                        return unavailable();
                    OffsetDateTime now = OffsetDateTime.now(clock);
                    int failures = json.path("consecutiveFailures").asInt();
                    // hardcode-ok: Q-340/Q-416：0..100是健康状态计数协议范围，非失败阈值。
                    if (observed.isAfter(now) || failures < 0 || failures > 100)
                        return unavailable();
                    boolean attempted = json.path("restartAttempted").asBoolean();
                    boolean succeeded = json.path("restartSucceeded").asBoolean();
                    boolean blocked = json.path("restartBlocked").asBoolean();
                    if (succeeded && (!attempted || !status.equals("UP"))
                            || status.equals("UP") && (blocked || failures != 0))
                        return unavailable();
                    if (observed.isBefore(now.minusMinutes(age)))
                        return new HealthMonitorView(
                                "STALE",
                                observed,
                                failures,
                                json.path("restartAttempted").asBoolean(),
                                json.path("restartSucceeded").asBoolean(),
                                json.path("restartBlocked").asBoolean(),
                                true,
                                false);
                    return new HealthMonitorView(
                            status,
                            observed,
                            failures,
                            json.path("restartAttempted").asBoolean(),
                            json.path("restartSucceeded").asBoolean(),
                            json.path("restartBlocked").asBoolean(),
                            json.path("alarmRequired").asBoolean(),
                            false);
                } finally {
                    child.destroyForcibly();
                    child.getInputStream().close();
                    output.cancel(true);
                }
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return unavailable();
        } catch (Exception ex) {
            // 规格：Q-284；原始路径、身份、PowerShell输出及异常不得回显。
            return unavailable();
        } finally {
            if (process != null) process.destroyForcibly();
        }
    }

    private HealthMonitorView unavailable() {
        return new HealthMonitorView("UNAVAILABLE", null, 0, false, false, false, true, false);
    }
}
