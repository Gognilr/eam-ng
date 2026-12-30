package com.plant.eam.pm.scenario;

import static com.plant.eam.pm.scenario.AC_PM_014_ForecastTest.*;
import static org.mockito.Mockito.*;

import com.plant.eam.authz.api.*;
import com.plant.eam.config.api.ParamApi;
import com.plant.eam.iam.api.*;
import com.plant.eam.inspection.api.ConditionSeries;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.pm.app.*;
import com.plant.eam.support.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-PM-014 预测通知与接收范围")
class AC_PM_014_ForecastNoticeTest extends PostgresTestSupport {
    @Test
    void scopedRecipientsOnce(@Autowired JdbcTemplate db, @Autowired ParamApi parameters) {
        var users = mock(UserQueryApi.class);
        var org = mock(OrgQueryApi.class);
        var rights = mock(PermissionApi.class);
        var scopes = mock(UserScopeApi.class);
        var source = mock(ConditionSeries.class);
        var messages = mock(NotifyApi.class);
        var store = mock(PmStore.class);
        var service =
                new ForecastPeople(
                        source, store, users, org, parameters, rights, scopes, messages, db);
        var trace = line(12, i -> 80 + 5 * i);
        var id = UUID.randomUUID();
        var dept =
                new OrgUnitRef(
                        UUID.randomUUID(),
                        null,
                        "/",
                        1,
                        "TEST",
                        "模拟单位",
                        "TEST",
                        "ACTIVE",
                        1,
                        Set.of());
        var engineer = new PersonRef(UUID.randomUUID(), "专业", dept.id(), "ACTIVE");
        var officer = new PersonRef(UUID.randomUUID(), "属地", dept.id(), "ACTIVE");
        var revoked = new PersonRef(UUID.randomUUID(), "已撤权", dept.id(), "ACTIVE");
        var recipients = new HashMap<UUID, UUID>();
        for (var p : List.of(engineer, officer, revoked)) {
            var u = new UserRef(UUID.randomUUID(), p.id(), dept.id(), null, true);
            recipients.put(p.id(), u.id());
            when(users.userOfPerson(p.id())).thenReturn(Optional.of(u));
        }
        when(org.unitsWithTag(anyString())).thenReturn(List.of(dept));
        when(org.specialtyEngineers(trace.specialty(), dept.id()))
                .thenReturn(List.of(engineer, revoked));
        when(org.nearestWithType(eq(trace.owner()), anyString())).thenReturn(Optional.of(dept));
        when(org.personsWithDuty(eq(dept.id()), anyString()))
                .thenReturn(List.of(officer, engineer));
        when(store.now()).thenReturn(NOW.atOffset(java.time.ZoneOffset.UTC));
        when(store.active(any())).thenReturn(true);
        when(store.has(any(), eq("forecast:view"))).thenReturn(true);
        when(store.allows(any(), eq("FORECAST"), eq(id), any(), eq(false))).thenReturn(true);
        when(rights.has(any(), eq("inspection:record:view"))).thenReturn(true);
        when(scopes.canReadForDelivery(any(), eq("ASSET_LOCATION"), eq(trace.location())))
                .thenReturn(true);
        when(source.visibleForNotice(any(), any(), eq(trace))).thenReturn(true);
        when(source.visibleForNotice(eq(recipients.get(revoked.id())), eq(revoked.id()), eq(trace)))
                .thenReturn(false);
        service.notifyRaised(id, trace);
        service.notifyRaised(id, trace);
        for (var p : List.of(engineer, officer)) {
            verify(messages)
                    .publish(
                            argThat(
                                    c ->
                                            c.recipientId().equals(recipients.get(p.id()))
                                                    && id.equals(c.docId())
                                                    && "pm.forecast.raised".equals(c.eventCode())
                                                    && "WARNING".equals(c.category())));
        }
        verifyNoMoreInteractions(messages);
    }
}
