package com.plant.eam.sync.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.config.domain.ConfigErrors;
import com.plant.eam.iam.security.TerminalContext;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.PostgresTestSupport;
import com.plant.eam.sync.app.SyncContracts.PullCommand;
import com.plant.eam.sync.app.SyncService;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

@DemoIntegrationTest
@DisplayName("AC-IAM-003 离线凭据有效时点由服务端配置并返回")
class AC_IAM_003_OfflineCredentialValidityTest extends PostgresTestSupport {

    @Autowired private SyncService syncService;

    @Autowired private JdbcTemplate jdbc;

    @Autowired private Clock clock;

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("共用终端响应按服务端配置返回凭据期限与会话空闲时长")
    void sharedTerminalReturnsServerConfiguredCredentialExpiry() {
        Fixture fixture = fixture("SHARED");
        String priorOfflineHours = parameterValue("iam.shared-device.offline-hours");
        String priorIdleMinutes = parameterValue("iam.shared-device.idle-minutes");
        try {
            setParameter("iam.shared-device.offline-hours", "12");
            setParameter("iam.shared-device.idle-minutes", "7");
            authenticate(fixture);
            OffsetDateTime startedAt = OffsetDateTime.now(clock);

            var result = syncService.pull(new PullCommand("1.0.0", Map.of(), Map.of(), Set.of()));

            OffsetDateTime finishedAt = OffsetDateTime.now(clock);
            assertThat(result.credentialsValidUntil())
                    .isBetween(startedAt.plusHours(12), finishedAt.plusHours(12));
            assertThat(result.sharedSessionIdleSeconds()).isEqualTo(420L);
            assertThat(result.credentials()).extracting("userId").contains(fixture.userId());
        } finally {
            setParameter("iam.shared-device.offline-hours", priorOfflineHours);
            setParameter("iam.shared-device.idle-minutes", priorIdleMinutes);
        }
    }

    @Test
    @DisplayName("个人终端不下发共用终端时长，也不读取共用终端参数")
    void personalTerminalDoesNotReceiveOfflineCredentialExpiry() {
        Fixture fixture = fixture("PERSONAL");
        String priorOfflineHours = parameterValue("iam.shared-device.offline-hours");
        String priorIdleMinutes = parameterValue("iam.shared-device.idle-minutes");
        try {
            setParameter("iam.shared-device.offline-hours", "invalid");
            setParameter("iam.shared-device.idle-minutes", "invalid");
            authenticate(fixture);

            var result = syncService.pull(new PullCommand("1.0.0", Map.of(), Map.of(), Set.of()));

            assertThat(result.credentialsValidUntil()).isNull();
            assertThat(result.sharedSessionIdleSeconds()).isNull();
            assertThat(result.credentials()).isEmpty();
        } finally {
            setParameter("iam.shared-device.offline-hours", priorOfflineHours);
            setParameter("iam.shared-device.idle-minutes", priorIdleMinutes);
        }
    }

    @Test
    @DisplayName("共用终端非正离线有效期或空闲参数拒绝同步且不写成功时间")
    void rejectsNonPositiveSharedPolicyWithoutRecordingSync() {
        Fixture fixture = fixture("SHARED");
        authenticate(fixture);
        for (String code :
                List.of("iam.shared-device.offline-hours", "iam.shared-device.idle-minutes")) {
            String prior = parameterValue(code);
            try {
                for (String value : List.of("0", "-1")) {
                    setParameter(code, value);
                    assertThatThrownBy(
                                    () ->
                                            syncService.pull(
                                                    new PullCommand(
                                                            "1.0.0", Map.of(), Map.of(), Set.of())))
                            .isInstanceOf(IllegalStateException.class);
                    assertThat(
                                    jdbc.queryForObject(
                                            "select last_sync_at from sys.iam_device where id = ?",
                                            OffsetDateTime.class,
                                            fixture.deviceId()))
                            .isNull();
                }
            } finally {
                setParameter(code, prior);
            }
        }
    }

    @Test
    @DisplayName("共用终端参数格式无效按配置错误拒绝且不写成功时间")
    void rejectsMalformedSharedPolicyWithoutRecordingSync() {
        Fixture fixture = fixture("SHARED");
        authenticate(fixture);
        for (String code :
                List.of("iam.shared-device.offline-hours", "iam.shared-device.idle-minutes")) {
            String prior = parameterValue(code);
            try {
                setParameter(code, "invalid");
                assertThatThrownBy(
                                () ->
                                        syncService.pull(
                                                new PullCommand(
                                                        "1.0.0", Map.of(), Map.of(), Set.of())))
                        .isInstanceOf(BizException.class)
                        .satisfies(
                                error ->
                                        assertThat(((BizException) error).code())
                                                .isEqualTo(
                                                        ConfigErrors.INVALID_PARAMETER_FORMAT
                                                                .code()));
                assertThat(
                                jdbc.queryForObject(
                                        "select last_sync_at from sys.iam_device where id = ?",
                                        OffsetDateTime.class,
                                        fixture.deviceId()))
                        .isNull();
            } finally {
                setParameter(code, prior);
            }
        }
    }

    @Test
    @DisplayName("共用终端缺少任一策略参数时拒绝同步且不写成功时间")
    void rejectsMissingSharedPolicyWithoutRecordingSync() {
        Fixture fixture = fixture("SHARED");
        authenticate(fixture);
        for (String code :
                List.of("iam.shared-device.offline-hours", "iam.shared-device.idle-minutes")) {
            String renamed = code + "-missing-fixture";
            jdbc.update("update sys.cfg_param set code = ? where code = ?", renamed, code);
            try {
                assertThatThrownBy(
                                () ->
                                        syncService.pull(
                                                new PullCommand(
                                                        "1.0.0", Map.of(), Map.of(), Set.of())))
                        .isInstanceOf(BizException.class)
                        .satisfies(
                                error ->
                                        assertThat(((BizException) error).code())
                                                .isEqualTo(
                                                        ConfigErrors.REQUIRED_PARAMETER_MISSING
                                                                .code()));
                assertThat(
                                jdbc.queryForObject(
                                        "select last_sync_at from sys.iam_device where id = ?",
                                        OffsetDateTime.class,
                                        fixture.deviceId()))
                        .isNull();
            } finally {
                jdbc.update("update sys.cfg_param set code = ? where code = ?", code, renamed);
            }
        }
    }

    private Fixture fixture(String mode) {
        String typeCode = "T" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        jdbc.update(
                "insert into sys.org_type (id, code, name) values (?, ?, ?)",
                UUID.randomUUID(),
                typeCode,
                typeCode);
        UUID orgId = UUID.randomUUID();
        String orgCode = "U" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        jdbc.update(
                "insert into sys.org_unit (id, parent_id, path, depth, code, name, type_code, status) values (?, null, ?, 1, ?, ?, ?, 'ACTIVE')",
                orgId,
                "/" + orgId + "/",
                orgCode,
                orgCode,
                typeCode);
        UUID personId = UUID.randomUUID();
        String employeeNo = "E" + personId.toString().replace("-", "").substring(0, 12);
        jdbc.update(
                "insert into sys.org_person (id, emp_no, name, person_type, org_unit_id, status) values (?, ?, ?, 'EMPLOYEE', ?, 'ACTIVE')",
                personId,
                employeeNo,
                employeeNo,
                orgId);
        UUID userId = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now(clock);
        jdbc.update(
                "insert into sys.iam_user (id, created_at, updated_at, version, username, person_id, user_type, status, password_hash, password_changed_at, must_change_password, failed_count, pin_hash, qr_token_sha, card_uid_sha, card_uid_salt) values (?, ?, ?, 0, ?, ?, 'INTERNAL', 'ACTIVE', 'test-placeholder', ?, false, 0, ?, ?, ?, ?)",
                userId,
                now,
                now,
                "user-" + employeeNo,
                personId,
                now,
                "pin-hash-" + employeeNo,
                "1".repeat(64),
                "2".repeat(64),
                "3".repeat(32));
        UUID deviceId = UUID.randomUUID();
        String deviceNo = "TERM-" + deviceId.toString().substring(0, 8);
        String kind = "SHARED".equals(mode) ? "EX_PAD" : "PHONE";
        UUID ownerOrgId = "SHARED".equals(mode) ? orgId : null;
        UUID ownerUserId = "PERSONAL".equals(mode) ? userId : null;
        jdbc.update(
                "insert into sys.iam_device (id, device_no, name, device_kind, mode, owner_org_id, owner_user_id, status) values (?, ?, ?, ?, ?, ?, ?, 'ACTIVE')",
                deviceId,
                deviceNo,
                deviceNo,
                kind,
                mode,
                ownerOrgId,
                ownerUserId);
        return new Fixture(
                deviceId, deviceNo, kind, mode, ownerOrgId, ownerUserId, orgId, personId, userId);
    }

    private void authenticate(Fixture fixture) {
        TerminalContext terminal =
                new TerminalContext(
                        fixture.deviceId(),
                        fixture.deviceNo(),
                        fixture.deviceKind(),
                        fixture.mode(),
                        fixture.ownerOrgId(),
                        fixture.ownerUserId(),
                        "ACTIVE",
                        "f".repeat(64));
        UsernamePasswordAuthenticationToken authentication =
                new UsernamePasswordAuthenticationToken(
                        new UserPrincipal(
                                fixture.userId(),
                                fixture.personId(),
                                fixture.orgId(),
                                "user-" + fixture.userId(),
                                false,
                                List.of()),
                        null,
                        List.of());
        authentication.setDetails(terminal);
        SecurityContextHolder.getContext().setAuthentication(authentication);
    }

    private String parameterValue(String code) {
        return jdbc.queryForObject(
                "select value from sys.cfg_param where code = ?", String.class, code);
    }

    private void setParameter(String code, String value) {
        jdbc.update("update sys.cfg_param set value = ? where code = ?", value, code);
    }

    private record Fixture(
            UUID deviceId,
            String deviceNo,
            String deviceKind,
            String mode,
            UUID ownerOrgId,
            UUID ownerUserId,
            UUID orgId,
            UUID personId,
            UUID userId) {}
}
