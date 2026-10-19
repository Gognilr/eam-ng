package com.plant.eam.ops.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.plant.eam.ops.app.MigrationSnapshotQueryService;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.output.ValidateResult;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.info.BuildProperties;

class AC_OPS_005_MigrationSnapshotFailureTest {
    @Test
    @DisplayName("AC-OPS-005 校验异常失败关闭且查询仅使用启动快照，不泄露内部诊断")
    void validationFailureIsCachedWithoutDiagnostics() {
        var flyway = mock(Flyway.class);
        when(flyway.validateWithResult()).thenThrow(new IllegalStateException("jdbc:secret-path"));
        var service = new MigrationSnapshotQueryService(flyway, builds());
        service.run(null);
        var snapshot = service.snapshot();
        assertThat(snapshot.validationSuccessful()).isFalse();
        assertThat(snapshot.migrations()).isEmpty();
        assertThat(snapshot.toString()).doesNotContain("jdbc:", "secret-path");
        assertThat(service.snapshot()).isSameAs(snapshot);
        verify(flyway, times(1)).validateWithResult();
    }

    @Test
    @DisplayName("AC-OPS-005 缺少构建元数据不伪造版本或构建标识")
    void absentBuildIdentityRemainsAbsent() {
        var flyway = mock(Flyway.class);
        var validation =
                new ValidateResult(
                        null, null, null, false, 0, java.util.List.of(), java.util.List.of());
        when(flyway.validateWithResult()).thenReturn(validation);
        var info = mock(org.flywaydb.core.api.MigrationInfoService.class);
        when(flyway.info()).thenReturn(info);
        when(info.applied()).thenReturn(new org.flywaydb.core.api.MigrationInfo[0]);
        var service = new MigrationSnapshotQueryService(flyway, builds());
        service.run(null);
        assertThat(service.snapshot().artifactVersion()).isNull();
        assertThat(service.snapshot().buildId()).isNull();
        assertThat(service.snapshot().validationSuccessful()).isFalse();
    }

    @SuppressWarnings("unchecked")
    private ObjectProvider<BuildProperties> builds() {
        return mock(ObjectProvider.class);
    }
}
