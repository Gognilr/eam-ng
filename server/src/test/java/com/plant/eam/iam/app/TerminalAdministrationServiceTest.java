package com.plant.eam.iam.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.api.SensitiveFieldApi;
import com.plant.eam.config.api.ParamApi;
import com.plant.eam.iam.api.CurrentUser;
import com.plant.eam.iam.api.CurrentUserApi;
import com.plant.eam.iam.api.UserQueryApi;
import com.plant.eam.iam.app.TerminalAdministrationService.IssueEnrollmentCode;
import com.plant.eam.iam.app.TerminalAdministrationService.RegisterDevice;
import com.plant.eam.org.api.OrgQueryApi;
import java.sql.ResultSet;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

@DisplayName("终端登记与注册码状态流转")
class TerminalAdministrationServiceTest {

    private static final String LOCK_DEVICE_SQL =
            "select id, device_no, name, device_kind, mode, owner_org_id, owner_user_id, model, android_version, app_version, nfc_supported, status, enrolled_at, last_seen_at, last_sync_at, version, remark from sys.iam_device where id = ? for update";

    @Test
    @DisplayName("终端类型和模式组合不符合 P1 3.4 时拒绝登记")
    void rejectsUnsupportedDeviceModeCombination() {
        Fixture fixture = new Fixture("", "PENDING_ENROLL", 0);

        assertThatThrownBy(
                        () ->
                                fixture.service.register(
                                        new RegisterDevice(
                                                "PHONE-1",
                                                "普通手机",
                                                "PHONE",
                                                "SHARED",
                                                UUID.randomUUID(),
                                                null,
                                                null,
                                                null,
                                                false,
                                                null)))
                .isInstanceOf(BizException.class)
                .extracting(exception -> ((BizException) exception).code())
                .isEqualTo(CommonErrors.VALIDATION_FAILED.code());
        verify(fixture.jdbc, never()).update(anyString(), any(Object[].class));
    }

    @Test
    @DisplayName("注册码明文只返回一次，数据库只保存摘要且响应推进版本")
    void returnsOneTimeEnrollmentPayloadAndStoresOnlyHash() {
        UUID deviceId = UUID.fromString("0192c20a-7b7d-7000-8000-000000000031");
        Fixture fixture = new Fixture(deviceId, "PENDING_ENROLL", 3);
        when(fixture.parameters.requiredInteger("iam.device.enroll-code-hours")).thenReturn(24);
        when(fixture.sensitive.protect(anyString()))
                .thenReturn(new SensitiveFieldApi.ProtectedValue("unused", "hmac-only", "masked"));
        doReturn(1).when(fixture.jdbc).update(anyString(), any(Object[].class));

        var result = fixture.service.issueEnrollmentCode(deviceId, new IssueEnrollmentCode(3));

        assertThat(result.payload()).startsWith("EAM1:ENROLL:https://eam.intra.example/mobile:");
        assertThat(result.expiresAt())
                .isEqualTo(Instant.parse("2026-10-02T00:00:00Z").atOffset(ZoneOffset.UTC));
        assertThat(result.version()).isEqualTo(4);
        String sql =
                "update sys.iam_device set enroll_code_hmac = ?, enroll_expires_at = ?, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and status = 'PENDING_ENROLL' and version = ?";
        verify(fixture.jdbc)
                .update(
                        eq(sql),
                        eq("hmac-only"),
                        any(java.time.OffsetDateTime.class),
                        any(java.time.OffsetDateTime.class),
                        eq(fixture.actorId),
                        eq(deviceId),
                        eq(3));
    }

    @Test
    @DisplayName("待清除设备进入 WIPE_PENDING 并撤销令牌，不删除终端或证书记录")
    void wipeRequestRetainsTerminalAndCertificateHistory() {
        UUID deviceId = UUID.fromString("0192c20a-7b7d-7000-8000-000000000032");
        Fixture fixture = new Fixture(deviceId, "ACTIVE", 5);
        doReturn(1).when(fixture.jdbc).update(anyString(), any(Object[].class));

        fixture.service.requestWipe(deviceId, new TerminalAdministrationService.VersionCommand(5));

        verify(fixture.jdbc)
                .update(
                        eq(
                                "update sys.iam_device set status = 'WIPE_PENDING', wipe_requested_at = ?, updated_at = ?, updated_by = ?, version = version + 1 where id = ? and version = ?"),
                        any(java.time.OffsetDateTime.class),
                        any(java.time.OffsetDateTime.class),
                        eq(fixture.actorId),
                        eq(deviceId),
                        eq(5));
        verify(fixture.jdbc)
                .update(
                        eq(
                                "update sys.iam_app_token set revoked_at = ?, revoke_reason = 'DEVICE_WIPE_PENDING', updated_at = ?, version = version + 1 where device_id = ? and revoked_at is null"),
                        any(java.time.OffsetDateTime.class),
                        any(java.time.OffsetDateTime.class),
                        eq(deviceId));
        verify(fixture.jdbc, never())
                .update(org.mockito.ArgumentMatchers.startsWith("delete "), any(Object[].class));
    }

    private static final class Fixture {
        final UUID actorId = UUID.fromString("0192c20a-7b7d-7000-8000-000000000033");
        final JdbcTemplate jdbc = mock(JdbcTemplate.class);
        final SensitiveFieldApi sensitive = mock(SensitiveFieldApi.class);
        final ParamApi parameters = mock(ParamApi.class);
        final CurrentUserApi currentUser = mock(CurrentUserApi.class);
        final TerminalAdministrationService service;

        Fixture(String ignored, String status, int version) {
            this(UUID.fromString("0192c20a-7b7d-7000-8000-000000000034"), status, version);
        }

        Fixture(UUID deviceId, String status, int version) {
            when(currentUser.current())
                    .thenReturn(new CurrentUser(actorId, "operator", null, null, false, List.of()));
            doAnswer(
                            invocation -> {
                                @SuppressWarnings("unchecked")
                                RowMapper<Object> mapper = invocation.getArgument(1);
                                ResultSet row = mock(ResultSet.class);
                                when(row.getObject("id", UUID.class)).thenReturn(deviceId);
                                when(row.getString("device_no")).thenReturn("TERM-1");
                                when(row.getString("name")).thenReturn("Terminal");
                                when(row.getString("device_kind")).thenReturn("EX_PAD");
                                when(row.getString("mode")).thenReturn("SHARED");
                                when(row.getString("status")).thenReturn(status);
                                when(row.getInt("version")).thenReturn(version);
                                return List.of(((RowMapper<Object>) mapper).mapRow(row, 0));
                            })
                    .when(jdbc)
                    .query(eq(LOCK_DEVICE_SQL), any(RowMapper.class), eq(deviceId));
            service =
                    new TerminalAdministrationService(
                            jdbc,
                            mock(OrgQueryApi.class),
                            mock(UserQueryApi.class),
                            sensitive,
                            parameters,
                            currentUser,
                            mock(AuditApi.class),
                            Clock.fixed(Instant.parse("2026-10-01T00:00:00Z"), ZoneOffset.UTC),
                            mock(Ids.class),
                            "https://eam.intra.example/mobile/");
        }
    }
}
