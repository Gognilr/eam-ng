package com.plant.eam.contractor.app;

import static com.plant.eam.contractor.app.ContractorAccess.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.audit.spi.FieldSignatureIdentityPort;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.contractor.api.ProjectAdmissionApi;
import com.plant.eam.iam.api.*;
import com.plant.eam.lifecycle.api.*;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.rule.api.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.*;
import tools.jackson.databind.*;

@Service
@Transactional
@NoDataScope(reason = "按当前任职和动作权限逐件核对原件范围，系统回执仅按绑定来源和持久化版本办理")
public class ProjectAdmission implements ProjectAdmissionApi, FieldSignatureIdentityPort {
    private final JdbcTemplate db;
    private final ContractorAccess access;
    private final GateAccess guard;
    private final AccessLedger grants;
    private final GateStation station;
    private final EntryDesk entries;
    private final QualificationLedger roster;
    private final MaterialLedger materials;
    private final ObjectProvider<SignatureApi> signatures;
    private final CurrentUserApi current;

    public ProjectAdmission(
            JdbcTemplate db,
            ContractorAccess access,
            GateAccess guard,
            AccessLedger grants,
            GateStation station,
            EntryDesk entries,
            QualificationLedger roster,
            MaterialLedger materials,
            ObjectProvider<SignatureApi> signatures,
            CurrentUserApi current) {
        this.db = db;
        this.access = access;
        this.guard = guard;
        this.grants = grants;
        this.station = station;
        this.entries = entries;
        this.roster = roster;
        this.materials = materials;
        this.signatures = signatures;
        this.current = current;
    }

    public boolean visible(UUID company) {
        return access.has("company:view") && access.allowed(company, false);
    }

    public Company company(UUID id) {
        access.company(id, false);
        return db
                .query(
                        "select name,suspended from contractor.company where id=? for share",
                        (r, n) ->
                                new Company(
                                        id,
                                        r.getString(1),
                                        roster.usable(id, true),
                                        r.getBoolean(2)),
                        id)
                .stream()
                .findFirst()
                .orElseThrow(ContractorAccess::absent);
    }

    public boolean eligible(UUID person, UUID company, UUID location) {
        if (!company.equals(access.person(person, false))) throw absent();
        return roster.usable(company, true) && station.canWork(person, location, Set.of());
    }

    public Machine machine(UUID pass, UUID line, UUID company) {
        access.require("material:view");
        var row = guard.row(GateAccess.MATERIAL, pass, false);
        if (!guard.visible(GateAccess.MATERIAL, row, false)
                || !company.equals(row.get("company_id"))
                || !"EXTERNAL".equals(row.get("nature"))) throw absent();
        return materials.lines(pass).stream()
                .filter(l -> line.equals(l.id()))
                .map(
                        l ->
                                new Machine(
                                        pass,
                                        line,
                                        l.name(),
                                        l.serial(),
                                        l.received(),
                                        l.remaining()))
                .findFirst()
                .orElseThrow(ContractorAccess::absent);
    }

    public Identity inspect(String code, UUID company, UUID location) {
        access.device();
        access.require("pass:view");
        if (!"EX_PAD".equals(current.current().deviceKind())
                || !access.has("gate:operate") && !access.has("pass:issue")) throw absent();
        var pass =
                db
                        .queryForList(
                                "select * from contractor.pass where token=? for share",
                                GateAccess.token(code, "EAM1:PASS:"))
                        .stream()
                        .findFirst()
                        .orElseThrow(ContractorAccess::absent);
        var row = guard.row(GateAccess.ENTRY, (UUID) pass.get("entry_id"), false);
        if (!guard.visible(GateAccess.ENTRY, row, false)
                || !company.equals(row.get("company_id"))
                || !grants.validPass(pass, row)
                || !entries.requirement(row).canBeWorker()
                || !entries.original(row).input().locations().contains(location)) throw absent();
        var badge = station.badge(pass, row, true);
        if (!"CONSTRUCTION".equals(badge.entryType())
                || !"VALID".equals(badge.status())
                || badge.photo() == null
                || !eligible(badge.personId(), company, location)) throw absent();
        return new Identity(
                badge.id(),
                badge.version(),
                badge.personId(),
                badge.name(),
                badge.photo(),
                badge.entryId(),
                company,
                location);
    }

    private record Witness(UUID pass, int version, UUID person, UUID company, UUID location)
            implements TransactionSynchronization {}

    public UUID sign(
            String code,
            UUID pass,
            int version,
            UUID person,
            UUID company,
            UUID location,
            UUID project,
            UUID image,
            UUID ink) {
        var currentPass = inspect(code, company, location);
        if (!pass.equals(currentPass.pass())
                || !person.equals(currentPass.person())
                || version != currentPass.version()) throw absent();
        TransactionSynchronizationManager.registerSynchronization(
                new Witness(pass, version, person, company, location));
        return signatures
                .getObject()
                .sign(
                        new SignRequest(
                                "PROJECT",
                                project,
                                "PRJ_FIELD",
                                "PASS_QR",
                                null,
                                code,
                                image,
                                ink,
                                false));
    }

    public Person verifyPass(String code) {
        var proof =
                TransactionSynchronizationManager.getSynchronizations().stream()
                        .filter(Witness.class::isInstance)
                        .map(Witness.class::cast)
                        .findFirst()
                        .orElseThrow(ContractorAccess::absent);
        var record = inspect(code, proof.company(), proof.location());
        if (!proof.pass().equals(record.pass())
                || record.version() != proof.version()
                || !record.person().equals(proof.person())) throw absent();
        return new Person(record.person(), record.name());
    }

    public UUID signPermit(
            String code,
            UUID pass,
            int version,
            UUID person,
            UUID company,
            UUID location,
            UUID permit,
            UUID image,
            UUID ink) {
        var badge = inspect(code, company, location);
        if (!badge.pass().equals(pass)
                || !badge.person().equals(person)
                || badge.version() != version) throw absent();
        TransactionSynchronizationManager.registerSynchronization(
                new Witness(pass, version, person, company, location));
        return signatures
                .getObject()
                .sign(
                        new SignRequest(
                                "PERMIT",
                                permit,
                                "PERMIT_FIELD",
                                "PASS_QR",
                                null,
                                code,
                                image,
                                ink,
                                false));
    }
}
