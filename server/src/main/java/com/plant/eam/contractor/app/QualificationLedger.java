package com.plant.eam.contractor.app;

import static com.plant.eam.contractor.app.ContractorAccess.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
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
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
@NoDataScope(reason = "仅向已核权的业务来源按精确单位和人员配对提供资格事实，定时任务仅清到期影像")
public class QualificationLedger
        implements ContractorQualificationApi, com.plant.eam.contractor.api.ViolationBalanceApi {
    private final JdbcTemplate db;
    private final ContractorAccess gate;
    private final OrgQueryApi org;
    private final CertificateTypeApi types;
    private final RuleMatchesApi rules;
    private final ParamApi params;
    private final AuditApi audit;
    private final NotifyApi notify;
    private final org.springframework.context.ApplicationEventPublisher events;

    public QualificationLedger(
            JdbcTemplate db,
            ContractorAccess gate,
            OrgQueryApi org,
            CertificateTypeApi types,
            RuleMatchesApi rules,
            ParamApi params,
            AuditApi audit,
            NotifyApi notify,
            org.springframework.context.ApplicationEventPublisher events) {
        this.db = db;
        this.gate = gate;
        this.org = org;
        this.types = types;
        this.rules = rules;
        this.params = params;
        this.audit = audit;
        this.notify = notify;
        this.events = events;
    }

    void restrict(UUID company, UUID person, String reason) {
        events.publishEvent(
                new com.plant.eam.contractor.api.QualificationRestricted(company, person, reason));
    }

    boolean listed(UUID company, UUID person) {
        return Boolean.TRUE.equals(
                db.queryForObject(
                        """
            select exists(select 1 from contractor.blacklist where company_id=?
                and (person_id is null or person_id=?) and lifted_at is null and (until_on is null or until_on>=?))
            """,
                        Boolean.class,
                        company,
                        person,
                        gate.day()));
    }

    boolean expired(UUID company) {
        return Boolean.TRUE.equals(
                db.queryForObject(
                        """
            select exists(select 1 from contractor.credential c where c.company_id=? and kind='COMPANY' and critical
            and valid_to<? and not exists(select 1 from contractor.credential n where n.company_id=c.company_id
                and n.kind='COMPANY' and n.type_code=c.type_code and n.critical and ? between n.valid_from and n.valid_to))
            """,
                        Boolean.class,
                        company,
                        gate.day(),
                        gate.day()));
    }

    boolean usable(UUID company, boolean admission) {
        return db
                        .query(
                                """
            select linked_org_id,owner_org_id from contractor.company where id=? and enabled and not suspended
            and valid_from<=? and (valid_to is null or valid_to>?)
            and ((not ? and credit_code is null) or admitted_until>=?)
            """,
                                (r, n) -> {
                                    var linked = r.getObject(1, UUID.class);
                                    return (linked == null
                                                    || "ACTIVE".equals(org.unit(linked).status()))
                                            && "ACTIVE"
                                                    .equals(
                                                            org.unit(r.getObject(2, UUID.class))
                                                                    .status());
                                },
                                company,
                                gate.now(),
                                gate.now(),
                                admission,
                                gate.day())
                        .stream()
                        .anyMatch(Boolean.TRUE::equals)
                && !listed(company, null)
                && !expired(company);
    }

    boolean canTrain(UUID company, UUID person) {
        return usable(company, true)
                && !listed(company, person)
                && Boolean.TRUE.equals(
                        db.queryForObject(
                                """
            select exists(select 1 from contractor.ext_person where id=? and company_id=?
            and face is not null and consent_id is not null)
            """,
                                Boolean.class,
                                person,
                                company));
    }

    public Evidence check(UUID company, UUID person) {
        var data =
                db
                        .queryForList(
                                "select * from contractor.ext_person where id=? and company_id=?",
                                person,
                                company)
                        .stream()
                        .findFirst()
                        .orElseThrow(ContractorAccess::absent);
        boolean blocked = listed(company, person) || Boolean.TRUE.equals(data.get("suspended"));
        int generation = (int) data.get("generation");
        var until =
                db.queryForObject(
                        "select admitted_until from contractor.company where id=?",
                        LocalDate.class,
                        company);
        var allowed = types.certificates().stream().map(CertificateTypeApi.Type::code).toList();
        var certs = new HashSet<String>();
        boolean insured = false;
        for (var row :
                db.queryForList(
                        """
            select kind,type_code from contractor.credential where person_id=? and company_id=? and ? between valid_from and valid_to
            """,
                        person,
                        company,
                        gate.day())) {
            if ("INSURANCE".equals(row.get("kind"))) insured = true;
            else if (allowed.contains(row.get("type_code")))
                certs.add((String) row.get("type_code"));
        }
        var levels =
                db.queryForList(
                        """
            select distinct s.entry_type||':'||s.level from contractor.training_record t
            join contractor.exam_scheme s on s.id=t.scheme_id
            where t.company_id=? and t.person_id=? and t.generation=? and t.passed and t.valid_to>=? and s.enabled
            """,
                        String.class,
                        company,
                        person,
                        generation,
                        gate.day());
        return new Evidence(
                !blocked
                        && data.get("face") != null
                        && data.get("consent_id") != null
                        && usable(company, true),
                blocked,
                insured,
                Set.copyOf(certs),
                Set.copyOf(levels),
                generation,
                until);
    }

    public void attendance(UUID company, UUID person, boolean cleared) {
        if (!cleared) {
            entered(company, person, gate.day());
            return;
        }
        gate.lock(company, person);
        db.update(
                "update contractor.ext_person set cleared_on=?,updated_at=?,version=version+1 where id=?",
                gate.day(),
                gate.now(),
                person);
    }

    void entered(UUID company, UUID person, LocalDate date) {
        gate.lock(company, person);
        db.update(
                """
            update contractor.ext_person set last_entry=greatest(last_entry,?),
            cleared_on=case when cleared_on>=? then cleared_on else null end,
            updated_at=?,version=version+1 where id=?
            """,
                date,
                date,
                gate.now(),
                person);
    }

    private static List<?> values(Object value) {
        if (value == null) throw conflict();
        return value instanceof List<?> list ? list : List.of(value);
    }

    @org.springframework.beans.factory.annotation.Autowired
    private ObjectProvider<DictionaryApi> behaviors;

    static int score(Optional<RuleMatchesApi.Matches> policy, Object fallback) {
        if (policy.isPresent() && policy.get().rows().size() != 1) throw conflict();
        Object raw = policy.isPresent() ? policy.get().rows().getFirst().get("points") : fallback;
        if (!(raw instanceof Number number)) throw conflict();
        try {
            int points = new java.math.BigDecimal(number.toString()).intValueExact();
            valid(points > 0);
            return points;
        } catch (ArithmeticException ex) {
            throw conflict();
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public int confirmed(
            UUID company,
            UUID person,
            UUID source,
            String category,
            String level,
            String behavior) {
        valid("BEHAVIOR".equals(category) && level != null && source != null && behavior != null);
        if (!gate.person(person, true).equals(company)) throw absent();
        var earlier =
                db.query(
                        """
            select company_id,person_id,behavior_code,hazard_level,points,reversed_at
            from contractor.violation where source_id=? for update
            """,
                        (q, n) -> {
                            if (!company.equals(q.getObject(1, UUID.class))
                                    || !person.equals(q.getObject(2, UUID.class))
                                    || !behavior.equals(q.getString(3))
                                    || !level.equals(q.getString(4))
                                    || q.getObject(6) != null) throw conflict();
                            return q.getInt(5);
                        },
                        source);
        if (!earlier.isEmpty()) return earlier.getFirst();
        var item = behaviors.getObject().requireEnabledForReference("VIOLATION_BEHAVIOR", behavior);
        var match =
                rules.matchingRows(
                        "CTR_VIOLATION_POINTS",
                        new Facts(
                                Map.of(
                                        "hazard.category",
                                        category,
                                        "hazard.level",
                                        level,
                                        "hazard.behaviorCode",
                                        behavior)));
        int points = score(match, item.extra().get("points"));
        violation(company, person, source, points);
        if (db.update(
                        """
            update contractor.violation set behavior_code=?,hazard_level=?,score_rule_id=?
            where company_id=? and person_id=? and source_id=? and behavior_code is null and reversed_at is null
            """,
                        behavior,
                        level,
                        match.map(RuleMatchesApi.Matches::versionId).orElse(null),
                        company,
                        person,
                        source)
                != 1) throw conflict();
        return points;
    }

    public void requirePair(UUID company, UUID person) {
        if (!gate.person(person, false).equals(company)) throw absent();
    }

    public boolean matches(UUID company, UUID person, UUID source, int points, boolean reversed) {
        requirePair(company, person);
        return !db.queryForList(
                        """
            select id from contractor.violation where company_id=? and person_id=? and source_id=? and points=?
            and (reversed_at is not null)=?
            """,
                        UUID.class,
                        company,
                        person,
                        source,
                        points,
                        reversed)
                .isEmpty();
    }

    public void reverse(UUID company, UUID person, UUID source, int points) {
        if (!gate.person(person, true).equals(company)) throw absent();
        if (db.update(
                        """
            update contractor.violation set reversed_at=?,reversed_by=? where company_id=? and person_id=?
              and source_id=? and points=? and reversed_at is null
            """,
                        gate.now(),
                        gate.actor(),
                        company,
                        person,
                        source,
                        points)
                > 0) gate.log("violation.reverse", source);
        if (!matches(company, person, source, points, true)) throw conflict();
    }

    public void violation(UUID company, UUID person, UUID source, int points) {
        valid(source != null && points > 0);
        db.queryForObject(
                "select id from contractor.company where id=? for update", UUID.class, company);
        gate.lock(company, person);
        int year = gate.day().getYear();
        if (db.update(
                        """
            insert into contractor.violation(company_id,person_id,source_id,points,period)
            values(?,?,?,?,?) on conflict(source_id) do nothing
            """,
                        company,
                        person,
                        source,
                        points,
                        year)
                == 0) {
            if (db.queryForList(
                            "select id from contractor.violation where source_id=? and company_id=? and person_id=? and points=?",
                            UUID.class,
                            source,
                            company,
                            person,
                            points)
                    .isEmpty()) throw conflict();
            return;
        }
        db.update(
                "update contractor.ext_person set generation=generation+1,updated_at=?,version=version+1 where id=?",
                gate.now(),
                person);
        var sums =
                db.queryForMap(
                        """
            select sum(points) filter(where person_id=?) as personal,sum(points) as total from contractor.violation
            where company_id=? and period=? and reversed_at is null
            """,
                        person,
                        company,
                        year);
        var decision =
                rules.matchingRows(
                        "CTR_VIOLATION_ACTION",
                        new Facts(
                                Map.of(
                                        "person.periodPoints",
                                        sums.get("personal"),
                                        "company.periodPoints",
                                        sums.get("total"))));
        Set<String> actions = new LinkedHashSet<>();
        if (decision.isEmpty()) {
            long individual = ((Number) sums.get("personal")).longValue();
            long total = ((Number) sums.get("total")).longValue();
            if (individual >= params.requiredInteger("contractor.person-retrain-points"))
                actions.add("PERSON:SUSPEND");
            if (individual >= params.requiredInteger("contractor.person-blacklist-points"))
                actions.add("PERSON:BLACKLIST");
            if (total >= params.requiredInteger("contractor.company-suspend-points"))
                actions.add("COMPANY:SUSPEND");
            if (total >= params.requiredInteger("contractor.company-blacklist-points"))
                actions.add("COMPANY:BLACKLIST");
        } else {
            for (var row : decision.get().rows()) {
                var targets = values(row.get("target"));
                var effects = values(row.get("action"));
                if (targets.size() != 1 || effects.isEmpty()) throw conflict();
                for (var action : effects) actions.add(targets.getFirst() + ":" + action);
            }
            db.update(
                    "update contractor.violation set rule_id=? where source_id=?",
                    decision.get().versionId(),
                    source);
        }
        for (String disposition : actions) {
            switch (disposition) {
                case "PERSON:RETRAIN" -> {
                    /* 本次违章已更新培训轮次 */
                }
                case "PERSON:SUSPEND" ->
                        db.update(
                                "update contractor.ext_person set suspended=true,version=version+1,updated_at=? where id=?",
                                gate.now(),
                                person);
                case "COMPANY:SUSPEND" ->
                        db.update(
                                "update contractor.company set suspended=true,version=version+1,updated_at=? where id=?",
                                gate.now(),
                                company);
                case "PERSON:BLACKLIST", "COMPANY:BLACKLIST" -> {
                    var subject = "PERSON:BLACKLIST".equals(disposition) ? person : null;
                    int months = params.requiredInteger("contractor.blacklist-months");
                    valid(months >= 0);
                    db.update(
                            """
                        update contractor.blacklist set lifted_at=?,lift_reason='到期解除',updated_at=?,version=version+1
                        where company_id=? and person_id is not distinct from ? and lifted_at is null and until_on<?
                        """,
                            gate.now(),
                            gate.now(),
                            company,
                            subject,
                            gate.day());
                    db.update(
                            """
                        insert into contractor.blacklist(company_id,person_id,source,reason,until_on) values(?,?,'POINTS','年度记分处置',?)
                        on conflict do nothing
                        """,
                            company,
                            subject,
                            months == 0 ? null : gate.day().plusMonths(months).minusDays(1));
                }
                default -> throw conflict();
            }
        }
        restrict(company, person, "RETRAIN");
        if (actions.stream().anyMatch(value -> value.startsWith("COMPANY:")))
            restrict(company, null, "COMPANY_POINTS");
        if (audit.log(
                        new AuditCommand(
                                "BUSINESS",
                                "contractor.violation.record",
                                "contractor",
                                null,
                                person,
                                null,
                                null,
                                "违章重新培训",
                                Map.of("sourceId", source)))
                == null) throw conflict();
    }

    @org.springframework.scheduling.annotation.Scheduled(
            cron = "0 0 1 * * *",
            zone = "Asia/Shanghai")
    public void expire() {
        db.queryForList(
                        """
            update contractor.company c set suspended=true,updated_at=?,version=version+1
            where not suspended and exists(select 1 from contractor.credential d where d.company_id=c.id and d.kind='COMPANY'
            and d.critical and d.valid_to<? and not exists(select 1 from contractor.credential n where n.company_id=c.id
            and n.kind='COMPANY' and n.critical and n.type_code=d.type_code and ? between n.valid_from and n.valid_to))
            returning c.id
            """,
                        UUID.class,
                        gate.now(),
                        gate.day(),
                        gate.day())
                .forEach(id -> restrict(id, null, "CREDENTIAL_EXPIRED"));
        db.query(
                """
            update contractor.blacklist set lifted_at=?,lift_reason='到期解除',updated_at=?,version=version+1
            where lifted_at is null and until_on<? returning id
            """,
                r -> {
                    audit.log(
                            new AuditCommand(
                                    "BUSINESS",
                                    "contractor.blacklist.expire",
                                    "contractor",
                                    null,
                                    r.getObject(1, UUID.class),
                                    null,
                                    null,
                                    "限制到期",
                                    Map.of()));
                },
                gate.now(),
                gate.now(),
                gate.day());
        db.query(
                "select id,created_by,valid_to from contractor.credential where valid_to between ? and ?",
                r -> {
                    var id = r.getObject(1, UUID.class);
                    if (db.update(
                                    "insert into contractor.reminder(credential_id,due) values(?,?) on conflict do nothing",
                                    id,
                                    r.getObject(3, LocalDate.class))
                            == 1)
                        notify.publish(
                                new NotifyCommand(
                                        r.getObject(2, UUID.class),
                                        "contractor.cert.expiring",
                                        "WARNING",
                                        "有证照即将到期",
                                        "请在准入档案中复核。",
                                        null,
                                        null));
                },
                gate.day(),
                gate.day().plusDays(1));
    }

    @org.springframework.scheduling.annotation.Scheduled(
            cron = "0 0 3 * * *",
            zone = "Asia/Shanghai")
    public void purge() {
        int months = params.requiredInteger("contractor.face-retention-months");
        db.query(
                "select id,cleared_on,last_entry from contractor.ext_person where cleared_on is not null and face is not null for update",
                r -> {
                    if (ContractorQualificationApi.purgeDue(
                            r.getObject(2, LocalDate.class),
                            r.getObject(3, LocalDate.class),
                            gate.day(),
                            months)) {
                        UUID id = r.getObject(1, UUID.class);
                        if (db.queryForObject(
                                """
                    select exists(select 1 from contractor.pass where person_id=? and status='VALID')
                        or exists(select 1 from contractor.presence where person_id=? and inside)
                    """,
                                Boolean.class,
                                id,
                                id)) return;
                        db.update(
                                "update contractor.training_record set photo=null,version=version+1 where person_id=?",
                                id);
                        db.update(
                                "update contractor.ext_person set face=null,updated_at=?,version=version+1 where id=?",
                                gate.now(),
                                id);
                        audit.log(
                                new AuditCommand(
                                        "BUSINESS",
                                        "contractor.face.purge",
                                        "contractor",
                                        null,
                                        id,
                                        null,
                                        null,
                                        "清退影像到期清理",
                                        Map.of()));
                    }
                });
    }
}
