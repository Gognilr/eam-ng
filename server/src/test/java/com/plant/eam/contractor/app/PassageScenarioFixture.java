package com.plant.eam.contractor.app;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.common.api.*;
import com.plant.eam.contractor.api.*;
import com.plant.eam.contractor.app.GateForms.*;
import com.plant.eam.contractor.domain.*;
import com.plant.eam.integration.api.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.*;

public abstract class PassageScenarioFixture extends AuthzScenarioSupport {
    @Autowired Clock clock;
    @Autowired FileContentApi files;
    @Autowired SensitiveFieldApi cipher;
    @Autowired QualificationLedger qualifications;
    @Autowired ContractorAccess identity;
    @Autowired GateAccess guard;
    @Autowired List<AccessControlAdapter> adapters;
    private final UUID company = UUID.randomUUID(),
            person = UUID.randomUUID(),
            area = UUID.randomUUID();
    private final IntegrationGateway gateway = mock(IntegrationGateway.class);
    private final IntegrationModeApi mode = mock(IntegrationModeApi.class);
    private final EntryDesk entries = mock(EntryDesk.class);
    private AccessLedger ledger;
    private GateStation station;
    private UUID entry, pass, owner, actor;
    private String group;
    private OffsetDateTime now;

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(T value) {
        ObjectProvider<T> result = mock(ObjectProvider.class);
        when(result.getObject()).thenReturn(value);
        when(result.getIfUnique()).thenReturn(value);
        return result;
    }

    @BeforeEach
    protected void setup() {
        var users = createDemoUsers();
        actor = users.authorUserId();
        owner = users.authorOrgId();
        now = OffsetDateTime.now(clock).minusSeconds(10);
        group = "G-" + area;
        authzJdbc.update(
                """
            insert into contractor.company(id,name,owner_org_id,specialty_code,valid_from,enabled,created_at,updated_at,created_by,updated_by,admitted_until)
            values(?,'虚构门卫单位',?,'S-A','2023-01-01',true,current_timestamp,current_timestamp,?,?,'2099-01-01')
            """,
                company,
                owner,
                actor,
                actor);
        var consent =
                authzJdbc.queryForObject(
                        """
            insert into contractor.consent(company_id,notice_id,notice,ink,device_id,used_at,created_by)
            values(?,?,'虚构告知',?,?,current_timestamp,?) returning id
            """,
                        UUID.class,
                        company,
                        UUID.randomUUID(),
                        files.encrypt(new byte[] {1}),
                        UUID.randomUUID(),
                        actor);
        var id = cipher.protect("虚构证件" + person);
        authzJdbc.update(
                """
            insert into contractor.ext_person(id,company_id,name,identity_hash,identity_cipher,identity_mask,consent_id,face,created_by)
            values(?,?,'虚构门卫场景人员',?,?,?,?,?,?)
            """,
                person,
                company,
                id.hash(),
                id.encrypted(),
                id.masked(),
                consent,
                files.encrypt(new byte[] {2}),
                actor);
        authzJdbc.update(
                """
            insert into contractor.access_group(location_id,owner_org_id,location_name,group_code,key_area,enabled)
            values(?,?,'虚构区域',?,false,true)
            """,
                area,
                owner,
                group);
        when(mode.mode("ACCESS_CONTROL"))
                .thenReturn(new IntegrationModeApi.Mode(true, "ICC_API", "OK"));
        when(gateway.enqueue(any())).thenAnswer(call -> UUID.randomUUID());
        when(entries.original(anyMap()))
                .thenReturn(new Original(null, List.of(new Zone(area, "虚构区域", group, false))));
        when(entries.eligible(anyMap(), eq(person))).thenReturn(true);
        ledger =
                new AccessLedger(
                        authzJdbc,
                        identity,
                        guard,
                        entries,
                        mode,
                        provider(gateway),
                        adapters,
                        objectMapper,
                        qualifications);
        station =
                new GateStation(
                        authzJdbc,
                        identity,
                        guard,
                        entries,
                        null,
                        ledger,
                        files,
                        qualifications,
                        null,
                        objectMapper);
        pass = issue();
    }

    private UUID issue() {
        entry =
                authzJdbc.queryForObject(
                        """
            insert into contractor.entry_permit(doc_no,owner_org_id,specialty_code,status,company_id,entry_type,purpose,valid_from,valid_to,original,leader_required,created_by)
            values(?,?,'S-A','ACTIVE',?,'CONSTRUCTION','虚构','2023-01-01','2099-01-01','{}',false,?) returning id
            """,
                        UUID.class,
                        UUID.randomUUID().toString(),
                        owner,
                        company,
                        actor);
        return authzJdbc.queryForObject(
                """
            insert into contractor.pass(entry_id,person_id,status,valid_from,valid_to,created_by,created_at)
            values(?,?,'VALID','2023-01-01','2099-01-01',?,?) returning id
            """,
                UUID.class,
                entry,
                person,
                actor,
                now.minusDays(1));
    }

    private IntegrationMessage message(UUID badge) {
        return authzJdbc.queryForObject(
                "select id,outbox_id from contractor.access_grant where pass_id=?",
                (r, n) ->
                        new IntegrationMessage(
                                r.getObject(2, UUID.class),
                                "ACCESS_CONTROL",
                                "ACCESS_CHANGE",
                                "test",
                                objectMapper.valueToTree(
                                        Map.of("grantId", r.getObject(1, UUID.class))),
                                null,
                                null,
                                1,
                                now),
                badge);
    }

    protected final void verifyTwoBadges() {
        var port = mock(IccPort.class);
        var bridge =
                new IccBridge(
                        authzJdbc,
                        provider(ledger),
                        provider(station),
                        provider(port),
                        provider(guard),
                        provider(files),
                        objectMapper,
                        clock);
        var context =
                new IntegrationExecutionContext("ACCESS_CONTROL", true, "ICC_API", null, null);
        var other = issue();
        ledger.sync(pass);
        ledger.sync(other);
        var initial = message(pass);
        // 桥接层返回前会清空原数组。进入端口时检查内容，返回后再验证同一数组已清零。
        var delivered = new AtomicReference<byte[]>();
        when(port.apply(
                        eq(context),
                        eq(initial.id()),
                        eq(person),
                        eq(group),
                        any(),
                        any(),
                        org.mockito.AdditionalMatchers.aryEq(new byte[] {2})))
                .thenAnswer(
                        call -> {
                            byte[] received = call.getArgument(6);
                            assertThat(received).containsExactly((byte) 2);
                            delivered.set(received);
                            return true;
                        });
        assertThat(bridge.deliver(context, initial).success()).isTrue();
        assertThat(bridge.deliver(context, initial).success()).isTrue();
        verify(port, times(1))
                .apply(
                        eq(context),
                        eq(initial.id()),
                        eq(person),
                        eq(group),
                        eq(LocalDate.of(2099, 1, 1)),
                        eq("虚构门卫场景人员"),
                        same(delivered.get()));
        assertThat(delivered.get()).containsExactly((byte) 0);
        ledger.invalidate(pass, "REVOKED", "清退");
        assertThat(ledger.expected(person, group)).isNotNull();
        ledger.invalidate(other, "REVOKED", "撤证");
        assertThat(ledger.expected(person, group)).isNull();
        assertThat(station.isInside(person)).isFalse();
    }

    protected final void verifyOutage() {
        ledger.sync(pass);
        var previous = message(pass);
        when(mode.mode("ACCESS_CONTROL"))
                .thenReturn(new IntegrationModeApi.Mode(true, "ICC_API", "DOWN"));
        assertThat(ledger.manual()).isTrue();
        ledger.invalidate(pass, "REVOKED", "限制");
        when(mode.mode("ACCESS_CONTROL"))
                .thenReturn(new IntegrationModeApi.Mode(true, "ICC_API", "OK"));
        ledger.connection(new IntegrationStatusChanged("ACCESS_CONTROL", "DOWN", "OK", now));
        assertThat(ledger.manual()).isFalse();
        assertThat(message(pass).id()).isNotEqualTo(previous.id());
        verify(gateway, times(3)).enqueue(any());
        assertThat(ledger.expected(person, group)).isNull();
    }

    protected final void verifyReplay() {
        var event = new GateEvent("A" + pass, pass, area, "虚构门岗", "IN", now);
        station.accept("ICC", event, null);
        station.accept("ICC", event, null);
        ledger.invalidate(pass, "REVOKED", "限制");
        assertThat(station.isInside(person)).isTrue();
        station.accept(
                "ICC",
                new GateEvent("B" + pass, pass, area, "虚构门岗", "OUT", now.plusSeconds(2)),
                null);
        station.accept(
                "ICC",
                new GateEvent("C" + pass, pass, area, "虚构门岗", "IN", now.minusHours(1)),
                null);
        assertThat(station.isInside(person)).isFalse();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from contractor.access_event where person_id=?",
                                Integer.class,
                                person))
                .isEqualTo(3);
        assertThatThrownBy(
                        () ->
                                station.accept(
                                        "ICC",
                                        new GateEvent("A" + pass, pass, area, "虚构门岗", "OUT", now),
                                        null))
                .isInstanceOf(BizException.class);
    }
}
