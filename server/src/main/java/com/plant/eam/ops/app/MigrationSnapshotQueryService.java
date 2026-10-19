package com.plant.eam.ops.app;

import com.plant.eam.ops.api.MigrationSnapshotView;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.List;
import org.flywaydb.core.Flyway;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.info.BuildProperties;
import org.springframework.stereotype.Service;

@Service
public class MigrationSnapshotQueryService implements ApplicationRunner {
    private final Flyway flyway;
    private final ObjectProvider<BuildProperties> builds;
    private volatile MigrationSnapshotView snapshot =
            new MigrationSnapshotView(null, null, false, List.of());

    public MigrationSnapshotQueryService(Flyway flyway, ObjectProvider<BuildProperties> builds) {
        this.flyway = flyway;
        this.builds = builds;
    }

    @Override
    public void run(ApplicationArguments args) {
        // 规格：P4 7.3 / Q-267；迁移完成后缓存，HTTP 查询不得借用 owner 连接。
        var build = builds.getIfAvailable();
        var version = build == null ? null : build.getVersion();
        var buildId =
                build == null || build.getTime() == null
                        ? null
                        : DateTimeFormatter.ISO_INSTANT.format(build.getTime());
        try {
            var validation = flyway.validateWithResult();
            var migrations =
                    Arrays.stream(flyway.info().applied())
                            .map(
                                    item ->
                                            new MigrationSnapshotView.Migration(
                                                    item.getVersion() == null
                                                            ? null
                                                            : item.getVersion().toString(),
                                                    item.getScript(),
                                                    item.getChecksum(),
                                                    !item.getState().isFailed()))
                            .toList();
            snapshot =
                    new MigrationSnapshotView(
                            version, buildId, validation.validationSuccessful, migrations);
        } catch (RuntimeException exception) {
            // 不把 Flyway 内部诊断、路径或连接信息暴露给客户端或日志。
            snapshot = new MigrationSnapshotView(version, buildId, false, List.of());
        }
    }

    public MigrationSnapshotView snapshot() {
        return snapshot;
    }
}
