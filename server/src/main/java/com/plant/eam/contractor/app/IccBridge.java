package com.plant.eam.contractor.app;

import static com.plant.eam.contractor.app.ContractorAccess.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.contractor.api.*;
import com.plant.eam.contractor.app.GateForms.*;
import com.plant.eam.contractor.domain.GateRules;
import com.plant.eam.contractor.domain.IccPort;
import com.plant.eam.iam.api.*;
import com.plant.eam.integration.api.*;
import com.plant.eam.integration.spi.*;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.rule.api.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
@Transactional
@NoDataScope(reason = "只处理经集成平台校验的入站记录、原发件箱索引和授权差异，不向调用方提供名单")
public class IccBridge
        implements IntegrationMessageHandler, ConnectionTester, InboundMessageHandler, Reconciler {
    private final JdbcTemplate db;
    private final ObjectProvider<AccessLedger> ledger;
    private final ObjectProvider<GateStation> station;
    private final ObjectProvider<IccPort> ports;
    private final ObjectProvider<GateAccess> guard;
    private final ObjectProvider<FileContentApi> binary;
    private final ObjectMapper json;
    private final Clock clock;

    public IccBridge(
            JdbcTemplate db,
            ObjectProvider<AccessLedger> ledger,
            ObjectProvider<GateStation> station,
            ObjectProvider<IccPort> ports,
            ObjectProvider<GateAccess> guard,
            ObjectProvider<FileContentApi> binary,
            ObjectMapper json,
            Clock clock) {
        this.db = db;
        this.ledger = ledger;
        this.station = station;
        this.ports = ports;
        this.guard = guard;
        this.binary = binary;
        this.json = json;
        this.clock = clock;
    }

    public String integrationCode() {
        return "ACCESS_CONTROL";
    }

    public String messageType() {
        return "ACCESS_CHANGE";
    }

    public String operation() {
        return "ACCESS_EVENT";
    }

    public IntegrationConnectionResult test(IntegrationExecutionContext context) {
        var ok = ports.getIfUnique() != null && ports.getObject().test(context);
        return new IntegrationConnectionResult(ok, json.valueToTree(Map.of("connected", ok)));
    }

    public IntegrationDeliveryResult deliver(
            IntegrationExecutionContext context, IntegrationMessage message) {
        var service = ledger.getObject();
        UUID id = UUID.fromString(message.payload().path("grantId").asText());
        var row = db.queryForMap("select * from contractor.access_grant where id=? for update", id);
        var person = (UUID) row.get("person_id");
        var group = (String) row.get("group_code");
        boolean stale =
                !message.id().equals(row.get("outbox_id")) || !"PENDING".equals(row.get("state"));
        boolean ok = stale;
        if (!stale
                && context.enabled()
                && "ICC_API".equals(context.mode())
                && ports.getIfUnique() != null) {
            var info =
                    db.queryForMap(
                            "select name,face from contractor.ext_person where id=? and consent_id is not null for update",
                            person);
            var until = service.expected(person, group);
            byte[] face =
                    until == null ? null : binary.getObject().decrypt((byte[]) info.get("face"));
            try {
                ok =
                        ports.getObject()
                                .apply(
                                        context,
                                        message.id(),
                                        person,
                                        group,
                                        until,
                                        until == null ? null : (String) info.get("name"),
                                        face);
            } finally {
                if (face != null) Arrays.fill(face, (byte) 0);
            }
            if (ok)
                db.update(
                        """
                update contractor.access_grant set state=?,receipt_at=?,updated_at=?,version=version+1
                where id=? and outbox_id=?
                """,
                        until == null
                                ? "REVOKED"
                                : (boolean) row.get("desired") ? "PUSHED" : "RETAINED",
                        OffsetDateTime.now(clock),
                        OffsetDateTime.now(clock),
                        id,
                        message.id());
        }
        return new IntegrationDeliveryResult(
                ok,
                json.valueToTree(Map.of("grant", id)),
                json.valueToTree(Map.of("superseded", stale)),
                null);
    }

    public void handle(IntegrationExecutionContext context, tools.jackson.databind.JsonNode body) {
        if (!context.enabled() || !"ICC_API".equals(context.mode())) throw conflict();
        station.getObject().accept("ICC", json.treeToValue(body, GateEvent.class), null);
    }

    @Scheduled(cron = "0 * * * * *")
    public void pull() {
        if (ports.getIfUnique() == null || !ledger.getObject().adapter().automatic()) return;
        var since =
                db.queryForObject(
                        """
            select max(a.event_at) from contractor.access_event a join contractor.access_receipt r on r.id=a.id where r.source='ICC'
            """,
                        OffsetDateTime.class);
        for (var event : ports.getObject().pull(since))
            station.getObject().accept("ICC", event, null);
    }

    public IntegrationReconciliationResult reconcile(IntegrationExecutionContext context) {
        if (!context.enabled() || !"ICC_API".equals(context.mode()))
            return new IntegrationReconciliationResult(
                    List.of(), json.valueToTree(Map.of("automatic", false)));
        var port = ports.getIfUnique();
        if (port == null) throw conflict();
        var actual = port.grants(context);
        var expected = new HashMap<String, LocalDate>();
        var service = ledger.getObject();
        for (var row :
                db.queryForList(
                        "select distinct person_id,group_code from contractor.access_grant")) {
            UUID person = (UUID) row.get("person_id");
            String code = (String) row.get("group_code");
            var end = service.expected(person, code);
            if (end != null) expected.put(person + ":" + code, end);
        }
        var diff = GateRules.differences(expected, actual);
        var result = new ArrayList<tools.jackson.databind.JsonNode>();
        db.update(
                "update contractor.access_diff set resolved_at=? where resolved_at is null",
                OffsetDateTime.now(clock));
        for (var key : diff) {
            var parts = key.split(":", 2);
            UUID person = UUID.fromString(parts[0]);
            String group = parts[1];
            var id =
                    db.queryForObject(
                            """
                insert into contractor.access_diff(person_id,group_code,expected,actual) values(?,?,?,?) returning id
                """,
                            UUID.class,
                            person,
                            group,
                            expected.get(key),
                            actual.get(key));
            result.add(json.valueToTree(Map.of("difference", id)));
            for (var row :
                    db.queryForList(
                            """
                select distinct p.created_by,p.entry_id from contractor.pass p join contractor.access_grant g on p.id=g.pass_id
                where g.person_id=? and g.group_code=?
                """,
                            person,
                            group)) {
                guard.getObject()
                        .alert(
                                "access.recon-diff",
                                GateAccess.ENTRY,
                                (UUID) row.get("entry_id"),
                                (UUID) row.get("created_by"),
                                "门禁实际授权与准入不一致");
                guard.getObject()
                        .notifyDuty(
                                "access:config",
                                "access.recon-diff",
                                (UUID) row.get("entry_id"),
                                "门禁实际授权与准入不一致");
            }
        }
        return new IntegrationReconciliationResult(
                result, json.valueToTree(Map.of("count", diff.size())));
    }
}
