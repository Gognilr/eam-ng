package com.plant.eam.file.app;

import com.plant.eam.file.api.FileStorageCapacitySample;
import com.plant.eam.file.api.FileStorageMonitoringApi;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class FileStorageMonitoringService implements FileStorageMonitoringApi {
    // Q-416：协议形状/输入预算或已批准配置范围；不是参数默认值。
    private static final int PROTOCOL_PERCENT_MAX = 100;

    private final JdbcTemplate jdbc;
    private final Clock clock;

    public FileStorageMonitoringService(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Override
    @Transactional(readOnly = true)
    public List<FileStorageCapacitySample> sampleCapacity() {
        // 规格：P3 3.4 / Q-326；仅所属模块读取卷配置，跨模块只返回安全采样。
        var volumes =
                jdbc.query(
                        "select code,root_path,status,capacity_bytes,warn_percent from sys.file_volume order by code",
                        (rs, row) ->
                                new Volume(
                                        rs.getString("code"),
                                        rs.getString("root_path"),
                                        rs.getString("status"),
                                        rs.getObject("capacity_bytes", Long.class),
                                        rs.getObject("warn_percent", Integer.class)));
        return volumes.stream().map(this::sample).toList();
    }

    private FileStorageCapacitySample sample(Volume volume) {
        if ("OFFLINE".equals(volume.status())) return unavailable(volume, "OFFLINE");
        if (!("ONLINE".equals(volume.status()) || "READONLY".equals(volume.status()))
                // hardcode-ok: Q-326/Q-416：100为百分比数学上界，告警比例来自卷配置。
                || volume.warnPercent() == null
                || volume.warnPercent() < 1
                || volume.warnPercent() > PROTOCOL_PERCENT_MAX
                || (volume.capacity() != null && volume.capacity() <= 0)
                || volume.root() == null
                || volume.root().isBlank()) return unavailable(volume, "UNAVAILABLE");
        try {
            Path root = Path.of(volume.root());
            if (!root.isAbsolute()) return unavailable(volume, "UNAVAILABLE");
            root = root.normalize();
            // 不跟随任何已配置根的符号链接祖先；UNC/Windows重解析仍须真实环境实证。
            for (Path ancestor = root; ancestor != null; ancestor = ancestor.getParent()) {
                var attributes =
                        Files.readAttributes(
                                ancestor, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (!attributes.isDirectory()
                        || attributes.isSymbolicLink()
                        || attributes.isOther()) {
                    return unavailable(volume, "UNAVAILABLE");
                }
            }
            long used = 0;
            try (var paths = Files.walk(root)) {
                var iterator = paths.iterator();
                while (iterator.hasNext()) {
                    var attributes =
                            Files.readAttributes(
                                    iterator.next(),
                                    BasicFileAttributes.class,
                                    LinkOption.NOFOLLOW_LINKS);
                    if (attributes.isSymbolicLink() || attributes.isOther())
                        return unavailable(volume, "UNAVAILABLE");
                    if (attributes.isDirectory()) continue;
                    if (!attributes.isRegularFile() || attributes.size() < 0)
                        return unavailable(volume, "UNAVAILABLE");
                    used = Math.addExact(used, attributes.size());
                }
            }
            long actualCapacity = Files.getFileStore(root).getTotalSpace();
            long capacity = volume.capacity() == null ? actualCapacity : volume.capacity();
            if (actualCapacity <= 0 || capacity <= 0) return unavailable(volume, "UNAVAILABLE");
            return new FileStorageCapacitySample(
                    volume.code(),
                    "AVAILABLE",
                    used,
                    capacity,
                    volume.warnPercent(),
                    OffsetDateTime.now(clock));
        } catch (IOException
                | UncheckedIOException
                | SecurityException
                | ArithmeticException
                | InvalidPathException ex) {
            // 不能把任意一个文件读取失败当零字节或沿用旧正常值，不记录异常路径。
            return unavailable(volume, "UNAVAILABLE");
        }
    }

    private FileStorageCapacitySample unavailable(Volume volume, String state) {
        return new FileStorageCapacitySample(
                volume.code(), state, null, null, volume.warnPercent(), OffsetDateTime.now(clock));
    }

    private record Volume(
            String code, String root, String status, Long capacity, Integer warnPercent) {}
}
