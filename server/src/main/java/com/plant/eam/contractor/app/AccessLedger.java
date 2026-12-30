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
import com.plant.eam.contractor.domain.AccessControlAdapter;
import com.plant.eam.contractor.domain.GateRules;
import com.plant.eam.iam.api.*;
import com.plant.eam.integration.api.*;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.rule.api.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
@Transactional
@NoDataScope(reason = "按当前办理人、单据属地和专业复核范围，后台动作只用锁定的原件")
public class AccessLedger {
    private final JdbcTemplate db;
    private final ContractorAccess access;
    private final GateAccess guard;
    private final EntryDesk entries;
    private final IntegrationModeApi integration;
    private final ObjectProvider<IntegrationGateway> gateway;
    private final List<AccessControlAdapter> adapters;
    private final ObjectMapper json;
    private final ContractorQualificationApi qualifications;

    public AccessLedger(
            JdbcTemplate db,
            ContractorAccess access,
            GateAccess guard,
            EntryDesk entries,
            IntegrationModeApi integration,
            ObjectProvider<IntegrationGateway> gateway,
            List<AccessControlAdapter> adapters,
            ObjectMapper json,
            ContractorQualificationApi qualifications) {
        this.db = db;
        this.access = access;
        this.guard = guard;
        this.entries = entries;
        this.integration = integration;
        this.gateway = gateway;
        this.adapters = adapters;
        this.json = json;
        this.qualifications = qualifications;
    }

    static final String CODE = "ACCESS_CONTROL";

    IntegrationModeApi.Mode settings() {
        return integration.mode(CODE);
    }

    AccessControlAdapter adapter() {
        var config = settings();
        String mode = config.enabled() ? config.mode() : "NONE";
        return adapters.stream()
                .filter(a -> a.mode().equals(mode))
                .findFirst()
                .orElseThrow(ContractorAccess::conflict);
    }

    boolean manual() {
        return GateRules.manual(adapter().mode(), settings().status());
    }

    void sync(UUID id) {
        var pass = db.queryForMap("select * from contractor.pass where id=? for update", id);
        var parent = guard.row(GateAccess.ENTRY, (UUID) pass.get("entry_id"), false);
        var person = (UUID) pass.get("person_id");
        var end = GateAccess.date(pass, "valid_to");
        boolean desired =
                GateRules.current(
                        (String) pass.get("status"),
                        GateAccess.date(pass, "valid_from"),
                        end,
                        access.day());
        var adapter = adapter();
        for (var zone : entries.original(parent).zones()) {
            var grant =
                    db.queryForList(
                            """
                insert into contractor.access_grant(pass_id,person_id,location_id,group_code,desired,valid_to,state)
                values(?,?,?,?,?,?,?) on conflict(pass_id,location_id) do update set desired=excluded.desired,
                valid_to=excluded.valid_to,state=excluded.state,updated_at=current_timestamp,
                version=contractor.access_grant.version+1,receipt_at=null,outbox_id=null
                where contractor.access_grant.desired<>excluded.desired or contractor.access_grant.valid_to<>excluded.valid_to
                   or (contractor.access_grant.state in ('MANUAL','EXPORT_PENDING') and contractor.access_grant.state<>excluded.state)
                returning id
                """,
                            UUID.class,
                            id,
                            person,
                            zone.locationId(),
                            zone.groupCode(),
                            desired,
                            end,
                            adapter.pending());
            if (!grant.isEmpty() && adapter.automatic()) queue(grant.getFirst());
        }
    }

    void queue(UUID grant) {
        var out =
                gateway.getObject()
                        .enqueue(
                                new IntegrationEnqueueCommand(
                                        CODE,
                                        "ACCESS_CHANGE",
                                        UUID.randomUUID().toString(),
                                        json.valueToTree(Map.of("grantId", grant)),
                                        null,
                                        null));
        db.update(
                "update contractor.access_grant set outbox_id=?,state='PENDING',updated_at=? where id=?",
                out,
                access.now(),
                grant);
    }

    void invalidate(UUID id, String state, String reason) {
        if (db.update(
                        """
            update contractor.pass set status=?,reason=?,version=version+1,updated_at=? where id=?
            and (status='VALID' or (?='REVOKED' and status<>'REVOKED'))
            """,
                        state,
                        reason,
                        access.now(),
                        id,
                        state)
                == 1) {
            sync(id);
            guard.audit("pass.invalidated", null, id);
        }
    }

    boolean validPass(Map<String, Object> pass, Map<String, Object> row) {
        if (!"ACTIVE".equals(row.get("status"))
                || !GateRules.current(
                        (String) pass.get("status"),
                        GateAccess.date(pass, "valid_from"),
                        GateAccess.date(pass, "valid_to"),
                        access.day())) return false;
        return entries.eligible(row, (UUID) pass.get("person_id"));
    }

    private void recheck(UUID passId) {
        var pass = db.queryForMap("select * from contractor.pass where id=? for update", passId);
        if (!"VALID".equals(pass.get("status"))) return;
        var entry = guard.row(GateAccess.ENTRY, (UUID) pass.get("entry_id"), false);
        if (access.day().isAfter(GateAccess.date(pass, "valid_to")))
            invalidate(passId, "EXPIRED", "超过准入期限");
        else if (!entries.eligible(entry, (UUID) pass.get("person_id")))
            invalidate(passId, "REVOKED", "当前资格不再满足");
        else sync(passId);
    }

    @EventListener
    public void restrict(QualificationRestricted event) {
        for (var id :
                db.queryForList(
                        """
            select p.id from contractor.pass p join contractor.entry_permit e on p.entry_id=e.id
            where e.company_id=? and (?::uuid is null or p.person_id=?) and p.status='VALID' order by p.id
            """,
                        UUID.class,
                        event.companyId(),
                        event.personId(),
                        event.personId())) recheck(id);
    }

    @Scheduled(cron = "0 */10 * * * *", zone = "Asia/Shanghai")
    public void refresh() {
        for (var row :
                db.queryForList(
                        "select * from contractor.entry_permit where status='ACTIVE' and valid_to<? for update",
                        access.day())) {
            UUID id = (UUID) row.get("id");
            entries.status(id, "EXPIRED", null);
            guard.alert(
                    "entry.expired",
                    GateAccess.ENTRY,
                    id,
                    (UUID) row.get("created_by"),
                    "许可过期，请办理清退");
        }
        for (var pass :
                db.queryForList(
                        "select id from contractor.pass where status='VALID' order by id",
                        UUID.class)) recheck(pass);
        if (adapter().automatic()) {
            for (var grant :
                    db.queryForList(
                            """
                select id from contractor.access_grant where state in ('MANUAL','EXPORT_PENDING') order by id for update
                """,
                            UUID.class)) queue(grant);
        }
        for (var row :
                db.queryForList(
                        """
            select e.id,e.created_by,p.created_by issuer from contractor.entry_permit e join contractor.pass p on p.entry_id=e.id
            join contractor.presence x on x.pass_id=p.id where x.inside and (p.status<>'VALID' or p.valid_to<?)
            """,
                        access.day())) {
            guard.notifyDuty(
                    "presence:view", "entry.expired-inside", (UUID) row.get("id"), "准入失效仍在场，请核查");
            for (var key : List.of("created_by", "issuer"))
                guard.alert(
                        "entry.expired-inside",
                        GateAccess.ENTRY,
                        (UUID) row.get("id"),
                        (UUID) row.get(key),
                        "准入失效仍在场，请核查");
        }
        for (var id :
                db.queryForList(
                        "select id from contractor.entry_permit where status='TRAINING' order by id",
                        UUID.class)) entries.advance(id);
    }

    @EventListener
    public void connection(IntegrationStatusChanged change) {
        if (!CODE.equals(change.integrationCode())) return;
        if ("DOWN".equals(change.status())) {
            for (var row :
                    db.queryForList(
                            "select distinct created_by,entry_id from contractor.pass where status='VALID'")) {
                guard.alert(
                        "access.degraded",
                        GateAccess.ENTRY,
                        (UUID) row.get("entry_id"),
                        (UUID) row.get("created_by"),
                        "门禁不可用，已切换扫码");
                guard.notifyDuty(
                        "access:config",
                        "access.degraded",
                        (UUID) row.get("entry_id"),
                        "门禁不可用，已切换扫码");
            }
        } else if ("OK".equals(change.status()) && adapter().automatic()) {
            for (var id :
                    db.queryForList(
                            "select id from contractor.access_grant where state='PENDING' order by id for update",
                            UUID.class)) queue(id);
        }
    }

    LocalDate expected(UUID person, String group) {
        var dates = new ArrayList<LocalDate>();
        for (var pass :
                db.queryForList(
                        """
            select p.* from contractor.access_grant g join contractor.pass p on g.pass_id=p.id
            join contractor.access_group z on z.location_id=g.location_id and z.group_code=g.group_code and z.enabled
            where g.desired and g.person_id=? and g.group_code=? order by p.id
            """,
                        person,
                        group)) {
            var row = guard.row(GateAccess.ENTRY, (UUID) pass.get("entry_id"), false);
            if (validPass(pass, row)) dates.add(GateAccess.date(pass, "valid_to"));
        }
        return GateRules.end(dates).orElse(null);
    }
}
