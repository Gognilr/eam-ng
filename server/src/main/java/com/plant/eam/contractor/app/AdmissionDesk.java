package com.plant.eam.contractor.app;

import static com.plant.eam.contractor.app.ContractorAccess.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.SensitiveFieldApi;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.contractor.api.ContractorQualificationApi;
import com.plant.eam.file.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.knowledge.api.*;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.rule.api.*;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
@Transactional
@NoDataScope(reason = "每次按单位属地和专业校验当前读写范围，附属人员及凭证按父子关系再检")
public class AdmissionDesk {
    private final JdbcTemplate db;
    private final ContractorAccess gate;
    private final QualificationLedger ledger;
    private final CertificateTypeApi types;
    private final SensitiveFieldApi cipher;
    private final DictionaryApi dict;
    private final FileApi files;
    private final OrgUnitVisibleReferenceApi units;
    private final RuleEngine rules;
    private final ApprovalService approval;
    private final ParamApi params;
    private final ObjectMapper json;

    public AdmissionDesk(
            JdbcTemplate db,
            ContractorAccess gate,
            QualificationLedger ledger,
            CertificateTypeApi types,
            SensitiveFieldApi cipher,
            DictionaryApi dict,
            FileApi files,
            OrgUnitVisibleReferenceApi units,
            RuleEngine rules,
            ApprovalService approval,
            ParamApi params,
            ObjectMapper json) {
        this.db = db;
        this.gate = gate;
        this.ledger = ledger;
        this.types = types;
        this.cipher = cipher;
        this.dict = dict;
        this.files = files;
        this.units = units;
        this.rules = rules;
        this.approval = approval;
        this.params = params;
        this.json = json;
    }

    public record CompanyForm(
            @NotBlank @Size(max = 200) String name,
            @NotNull UUID ownerOrgId,
            @NotBlank String specialty,
            UUID linkedOrgId,
            @Pattern(regexp = "[0-9A-Z]{18}") @NotBlank String creditCode,
            @NotBlank String tags,
            @NotBlank String contact,
            @NotNull OffsetDateTime validFrom,
            OffsetDateTime validTo,
            Integer version) {
        public String toString() {
            return "单位档案";
        }
    }

    public record Company(
            UUID id,
            String name,
            UUID ownerOrgId,
            String specialty,
            UUID linkedOrgId,
            String creditCode,
            String tags,
            OffsetDateTime validFrom,
            OffsetDateTime validTo,
            LocalDate admittedUntil,
            boolean admitted,
            boolean blocked,
            int version,
            List<String> availableActions) {}

    public record Person(
            UUID id,
            String name,
            String identityMask,
            ContractorQualificationApi.Evidence evidence,
            List<String> availableActions) {}

    public record CredentialForm(
            UUID personId,
            @NotBlank String kind,
            @NotBlank String typeCode,
            @NotBlank String number,
            @NotBlank String issuer,
            @NotNull LocalDate validFrom,
            @NotNull LocalDate validTo,
            boolean critical,
            UUID fileId) {
        public String toString() {
            return "证照资料";
        }
    }

    public record Credential(
            UUID id,
            UUID personId,
            String kind,
            String typeCode,
            String issuer,
            LocalDate validFrom,
            LocalDate validTo,
            boolean critical,
            UUID fileId) {}

    public record Assessment(
            @Min(1) @Max(5) int safety,
            @Min(1) @Max(5) int quality,
            @Min(1) @Max(5) int progress,
            @NotBlank String note) {}

    public record Restriction(UUID personId, @NotBlank String reason, LocalDate untilOn) {}

    public record Block(
            UUID id,
            UUID personId,
            String reason,
            String source,
            LocalDate untilOn,
            String liftReason,
            List<String> availableActions) {}

    public record Review(
            UUID id,
            UUID companyId,
            String status,
            LocalDate validTo,
            OffsetDateTime createdAt,
            String original) {}

    public record Dossier(
            Company company,
            List<Person> persons,
            List<Credential> credentials,
            List<Block> restrictions,
            List<Assessment> evaluations,
            List<Review> admissions) {}

    public record AdmissionRequest(@NotNull Integer version) {}

    public record Identity(String number) {
        public String toString() {
            return "受控显号";
        }
    }

    public List<Company> companies() {
        gate.require("company:view");
        return db
                .queryForList("select id from contractor.company order by name,id", UUID.class)
                .stream()
                .filter(id -> gate.allowed(id, false))
                .map(this::company)
                .toList();
    }

    public List<CertificateTypeApi.Type> types() {
        gate.require("person:view");
        return types.certificates();
    }

    private Company company(UUID id) {
        gate.company(id, false);
        var actions = new ArrayList<String>();
        boolean blocked = ledger.listed(id, null);
        if (gate.allowed(id, true)) {
            if (gate.has("company:edit")) {
                actions.addAll(List.of("evaluate", "credential"));
                if (db.queryForList(
                                "select id from contractor.company_admission where company_id=? and status='REVIEWING'",
                                UUID.class,
                                id)
                        .isEmpty()) {
                    actions.add("edit");
                    if (!blocked) actions.add("submit");
                }
            }
            if (gate.has("person:view") && gate.has("person:edit")) actions.add("enroll");
            if (gate.has("blacklist:edit") && !blocked) actions.add("blacklist");
        }
        return db.query(
                        "select * from contractor.company where id=?",
                        (r, n) ->
                                new Company(
                                        id,
                                        r.getString("name"),
                                        r.getObject("owner_org_id", UUID.class),
                                        r.getString("specialty_code"),
                                        r.getObject("linked_org_id", UUID.class),
                                        r.getString("credit_code"),
                                        r.getString("tags"),
                                        r.getObject("valid_from", OffsetDateTime.class),
                                        r.getObject("valid_to", OffsetDateTime.class),
                                        r.getObject("admitted_until", LocalDate.class),
                                        ledger.usable(id, true),
                                        blocked,
                                        r.getInt("version"),
                                        actions),
                        id)
                .getFirst();
    }

    public Company save(UUID id, CompanyForm input) {
        var actor = gate.require("company:edit");
        gate.require("company:view");
        valid(input.validTo() == null || input.validTo().isAfter(input.validFrom()));
        if (!gate.permits(input.ownerOrgId(), input.specialty(), true)
                || !gate.permits(input.ownerOrgId(), input.specialty(), false)) throw absent();
        units.lockActiveVisible(input.ownerOrgId());
        if (input.linkedOrgId() != null) units.lockActiveVisible(input.linkedOrgId());
        var contact = cipher.protect(input.contact()).encrypted();
        if (id == null) {
            id =
                    db.queryForObject(
                            """
                insert into contractor.company(name,owner_org_id,specialty_code,linked_org_id,credit_code,tags,contact_cipher,
                valid_from,valid_to,enabled,created_at,created_by,updated_at,updated_by)
                values(?,?,?,?,?,?,?,?,?,true,?,?,?,?) returning id
                """,
                            UUID.class,
                            input.name(),
                            input.ownerOrgId(),
                            input.specialty(),
                            input.linkedOrgId(),
                            input.creditCode(),
                            input.tags(),
                            contact,
                            input.validFrom(),
                            input.validTo(),
                            gate.now(),
                            actor,
                            gate.now(),
                            actor);
        } else {
            gate.company(id, true);
            var current = company(id);
            if (!current.availableActions().contains("edit")
                    || !Objects.equals(current.version(), input.version())) throw conflict();
            if (current.creditCode() != null && !current.creditCode().equals(input.creditCode()))
                throw conflict();
            if (!Objects.equals(input.ownerOrgId(), current.ownerOrgId())
                    || !input.specialty().equals(current.specialty())) throw conflict();
            db.update(
                    """
                update contractor.company set name=?,linked_org_id=?,credit_code=?,tags=?,contact_cipher=?,valid_from=?,
                valid_to=?,admitted_until=null,updated_at=?,updated_by=?,version=version+1 where id=?
                """,
                    input.name(),
                    input.linkedOrgId(),
                    input.creditCode(),
                    input.tags(),
                    contact,
                    input.validFrom(),
                    input.validTo(),
                    gate.now(),
                    actor,
                    id);
        }
        ledger.restrict(id, null, "COMPANY_REVISION");
        gate.log("company.saved", id);
        return company(id);
    }

    public Dossier dossier(UUID id) {
        var company = company(id);
        boolean people = gate.has("person:view");
        var persons =
                people
                        ? db.query(
                                "select id,name,identity_mask from contractor.ext_person where company_id=? order by name",
                                (r, n) -> {
                                    var key = r.getObject(1, UUID.class);
                                    var evidence = ledger.check(id, key);
                                    var actions = new ArrayList<String>();
                                    if (gate.has("pii:reveal")) actions.add("reveal");
                                    if (gate.allowed(id, true)) {
                                        if (gate.has("person:edit")) actions.add("credential");
                                        if (!ledger.listed(id, key) && gate.has("blacklist:edit"))
                                            actions.add("blacklist");
                                        if (gate.has("exam:proctor") && ledger.canTrain(id, key))
                                            actions.add("exam");
                                    }
                                    return new Person(
                                            key, r.getString(2), r.getString(3), evidence, actions);
                                },
                                id)
                        : List.<Person>of();
        var credentials =
                db.query(
                        """
            select id,person_id,kind,type_code,issuer,valid_from,valid_to,critical,file_id from contractor.credential
            where company_id=? and (person_id is null or ?) order by valid_to desc
            """,
                        (r, n) ->
                                new Credential(
                                        r.getObject(1, UUID.class),
                                        r.getObject(2, UUID.class),
                                        r.getString(3),
                                        r.getString(4),
                                        r.getString(5),
                                        r.getObject(6, LocalDate.class),
                                        r.getObject(7, LocalDate.class),
                                        r.getBoolean(8),
                                        r.getObject(9, UUID.class)),
                        id,
                        people);
        var blocks =
                db.query(
                        "select * from contractor.blacklist where company_id=? and (person_id is null or ?) order by created_at desc",
                        (r, n) ->
                                new Block(
                                        r.getObject("id", UUID.class),
                                        r.getObject("person_id", UUID.class),
                                        r.getString("reason"),
                                        r.getString("source"),
                                        r.getObject("until_on", LocalDate.class),
                                        r.getString("lift_reason"),
                                        r.getObject("lifted_at") == null
                                                        && gate.has("blacklist:edit")
                                                        && gate.allowed(id, true)
                                                ? List.of("lift")
                                                : List.of()),
                        id,
                        people);
        var evaluations =
                db.query(
                        "select safety,quality,progress,note from contractor.evaluation where company_id=? order by created_at desc",
                        (r, n) ->
                                new Assessment(
                                        r.getInt(1), r.getInt(2), r.getInt(3), r.getString(4)),
                        id);
        var reviews =
                db.query(
                        "select * from contractor.company_admission where company_id=? order by created_at desc",
                        (r, n) ->
                                new Review(
                                        r.getObject("id", UUID.class),
                                        id,
                                        r.getString("status"),
                                        r.getObject("valid_to", LocalDate.class),
                                        r.getObject("created_at", OffsetDateTime.class),
                                        r.getString("original")),
                        id);
        return new Dossier(company, persons, credentials, blocks, evaluations, reviews);
    }

    public UUID evaluate(UUID id, Assessment form) {
        var user = gate.require("company:edit");
        gate.company(id, true);
        db.update(
                "insert into contractor.evaluation(company_id,safety,quality,progress,note,created_by) values(?,?,?,?,?,?)",
                id,
                form.safety(),
                form.quality(),
                form.progress(),
                form.note(),
                user);
        gate.log("company.evaluated", id);
        return id;
    }

    public UUID credential(UUID id, CredentialForm input) {
        gate.company(id, true);
        valid(!input.validTo().isBefore(input.validFrom()));
        if (input.personId() == null) {
            gate.require("company:edit");
            valid("COMPANY".equals(input.kind()) && input.fileId() != null);
            dict.requireEnabledForReference("COMPANY_CERT", input.typeCode());
            if (!company(id).availableActions().contains("edit")) throw conflict();
            db.update(
                    "update contractor.company set version=version+1,admitted_until=null,updated_at=?,updated_by=? where id=?",
                    gate.now(),
                    gate.actor(),
                    id);
        } else {
            gate.require("person:edit");
            gate.require("person:view");
            gate.lock(id, input.personId());
            if ("CERT".equals(input.kind())) {
                var type =
                        types().stream()
                                .filter(t -> t.code().equals(input.typeCode()))
                                .findFirst()
                                .orElseThrow(ContractorAccess::absent);
                valid(!type.attachmentRequired() || input.fileId() != null);
            } else
                valid(
                        "INSURANCE".equals(input.kind())
                                && Set.of("WORK_INJURY", "ACCIDENT").contains(input.typeCode()));
        }
        var key =
                db.queryForObject(
                        """
            insert into contractor.credential(company_id,person_id,kind,type_code,number_cipher,issuer,valid_from,valid_to,critical,file_id,created_by)
            values(?,?,?,?,?,?,?,?,?,?,?) returning id
            """,
                        UUID.class,
                        id,
                        input.personId(),
                        input.kind(),
                        input.typeCode(),
                        cipher.protect(input.number()).encrypted(),
                        input.issuer(),
                        input.validFrom(),
                        input.validTo(),
                        input.critical(),
                        input.fileId(),
                        gate.actor());
        if (input.fileId() != null)
            files.attachPrivate(input.fileId(), "CTR_CREDENTIAL", key, "QUALIFICATION");
        if (input.personId() == null) ledger.restrict(id, null, "CREDENTIAL_REVISION");
        gate.log("credential.created", key);
        return key;
    }

    public Identity reveal(UUID id) {
        gate.require("pii:reveal");
        gate.person(id, false);
        gate.log("person.reveal", id);
        return new Identity(
                cipher.decrypt(
                        db.queryForObject(
                                "select identity_cipher from contractor.ext_person where id=?",
                                String.class,
                                id)));
    }

    public UUID blacklist(UUID id, Restriction form) {
        var actor = gate.require("blacklist:edit");
        gate.company(id, true);
        if (form.personId() != null) {
            gate.require("person:view");
            gate.lock(id, form.personId());
        }
        valid(form.untilOn() == null || !form.untilOn().isBefore(gate.day()));
        if (db.update(
                        """
            insert into contractor.blacklist(company_id,person_id,reason,source,until_on,created_by)
            values(?,?,?,'MANUAL',?,?) on conflict do nothing
            """,
                        id,
                        form.personId(),
                        form.reason(),
                        form.untilOn(),
                        actor)
                != 1) throw conflict();
        ledger.restrict(id, form.personId(), "BLACKLIST");
        gate.log("blacklist.created", form.personId() == null ? id : form.personId());
        return id;
    }

    public UUID lift(UUID key, Restriction input) {
        var actor = gate.require("blacklist:edit");
        var id =
                db
                        .queryForList(
                                "select company_id from contractor.blacklist where id=? and person_id is not distinct from ?::uuid",
                                UUID.class,
                                key,
                                input.personId())
                        .stream()
                        .findFirst()
                        .orElseThrow(ContractorAccess::absent);
        gate.company(id, true);
        if (input.personId() != null) gate.require("person:view");
        if (db.update(
                        "update contractor.blacklist set lifted_at=?,lift_reason=?,updated_by=?,updated_at=?,version=version+1 where id=? and lifted_at is null",
                        gate.now(),
                        input.reason(),
                        actor,
                        gate.now(),
                        key)
                != 1) throw conflict();
        gate.log("blacklist.lift", key);
        return key;
    }

    public UUID submit(UUID id, AdmissionRequest request) {
        var actor = gate.require("company:edit");
        gate.company(id, true);
        var data = dossier(id);
        var company = data.company();
        if (!company.availableActions().contains("submit")
                || company.version() != request.version()
                || company.creditCode() == null
                || ledger.expired(id)
                || company.validFrom().isAfter(gate.now())
                || company.validTo() != null && !company.validTo().isAfter(gate.now()))
            throw conflict();
        var certs =
                data.credentials().stream()
                        .filter(
                                c ->
                                        c.personId() == null
                                                && c.fileId() != null
                                                && !c.validFrom().isAfter(gate.day())
                                                && !c.validTo().isBefore(gate.day()))
                        .toList();
        if (certs.isEmpty()) throw conflict();
        var key =
                db.queryForObject(
                        """
            insert into contractor.company_admission(company_id,company_version,original,status,valid_months,created_by)
            values(?,?,?::jsonb,'REVIEWING',?,?) returning id
            """,
                        UUID.class,
                        id,
                        company.version(),
                        json.writeValueAsString(Map.of("company", company, "credentials", certs)),
                        params.requiredInteger("contractor.admission-months"),
                        actor);
        var rule = "CTR_ADMISSION_FLOW";
        var version = rules.pin(List.of(rule)).get(rule);
        Map<String, Object> facts =
                Map.of(
                        "admission.kind",
                        data.admissions().stream().anyMatch(a -> "APPROVED".equals(a.status()))
                                ? "REVIEW"
                                : "FIRST",
                        "company.tags",
                        company.tags());
        var flow =
                rules.evaluateAndLog(rule, version, new Facts(facts), "CONTRACTOR_ADMISSION", key)
                        .outputs()
                        .get("flowCode");
        if (!(flow instanceof String code) || code.isBlank()) throw conflict();
        var instance =
                approval.start(
                        new StartApproval(
                                "CONTRACTOR_ADMISSION",
                                key,
                                key.toString(),
                                "承包商准入",
                                "APPROVAL",
                                code,
                                facts,
                                actor));
        db.update(
                "update contractor.company_admission set instance_id=?,rule_id=? where id=?",
                instance,
                version,
                key);
        gate.log("admission.submitted", key);
        return key;
    }

    public UUID admission(UUID id) {
        var company =
                db
                        .queryForList(
                                "select company_id from contractor.company_admission where id=?",
                                UUID.class,
                                id)
                        .stream()
                        .findFirst()
                        .orElseThrow(ContractorAccess::absent);
        gate.company(company, false);
        return company;
    }
}
