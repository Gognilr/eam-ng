package com.plant.eam.maint.app;

import static com.plant.eam.maint.app.WorkOrderService.*;

import com.plant.eam.approval.api.ApproverMatchApi;
import com.plant.eam.audit.api.*;
import com.plant.eam.audit.spi.HistoricalSignableContentProvider;
import com.plant.eam.authz.api.DataScopeChecker;
import com.plant.eam.maint.spi.WorkEvidence.*;
import com.plant.eam.maint.spi.WorkFactSource.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.*;
import tools.jackson.databind.*;

/** 原审批策略只解析本级候选人。WO_ACCEPT 声明限合格结论。 */
@Component
class WorkSignatures implements HistoricalSignableContentProvider {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final DataScopeChecker scope;
    private final ApproverMatchApi candidates;
    private final ObjectProvider<SignatureApi> signatures;
    private final Clock clock;

    WorkSignatures(
            JdbcTemplate db,
            ObjectMapper json,
            DataScopeChecker scope,
            ApproverMatchApi candidates,
            ObjectProvider<SignatureApi> signatures,
            Clock clock) {
        this.db = db;
        this.json = json;
        this.scope = scope;
        this.candidates = candidates;
        this.signatures = signatures;
        this.clock = clock;
    }

    private record Signing(UUID id, JsonNode body) implements TransactionSynchronization {}

    public String docType() {
        return "WO";
    }

    public JsonNode signableContent(UUID id, String purpose) {
        if (!"WO_ACCEPT".equals(purpose)
                || !TransactionSynchronizationManager.isSynchronizationActive()) return null;
        return TransactionSynchronizationManager.getSynchronizations().stream()
                .filter(Signing.class::isInstance)
                .map(Signing.class::cast)
                .filter(x -> x.id().equals(id))
                .map(Signing::body)
                .findFirst()
                .orElse(null);
    }

    public void requireSigningAllowed(UUID id, String purpose) {
        scope.requireWrite("WO", id);
        if (signableContent(id, purpose) == null) throw denied();
    }

    public JsonNode signedContent(UUID id, String purpose, UUID signature) {
        if (!"WO_ACCEPT".equals(purpose)) return null;
        scope.requireRead("WO", id);
        return db
                .query(
                        "select content::text from maint.wo_signed_acceptance where wo_id=? and signature_id=?",
                        (r, n) -> json.readTree(r.getString(1)),
                        id,
                        signature)
                .stream()
                .findFirst()
                .orElse(null);
    }

    private JsonNode target(UUID id, int version, UUID actor) {
        return db
                .query(
                        """
                select a.completion_id,a.rule_id,l.level_no,l.snapshot::text,x.command::text,f.command::text,
                  w.equipment_id,w.installation_id,w.owner_org_id,w.specialty_code,w.location_id,w.applicant_id
                from maint.work_order w join maint.wo_acceptance_round a on a.wo_id=w.id
                join maint.wo_execution x on x.id=a.completion_id and x.wo_id=w.id and x.actor=w.executor_id
                join maint.wo_execution f on f.completion_id=x.id and f.wo_id=w.id and f.action='feedback'
                    and f.version=x.version+1 and f.actor<>x.actor
                join maint.wo_acceptance_level l on l.completion_id=x.id and l.level_no=?-f.version+1
                where w.id=? and w.executor_id<>? and a.rule_id::text=w.pinned->>'MAINT_ACCEPT'
                  and a.round_no=(select max(round_no) from maint.wo_acceptance_round where wo_id=w.id)
                  and (w.version=? and w.status='PENDING_ACCEPTANCE' or w.version=?+1 and exists(
                    select 1 from maint.wo_execution y where y.wo_id=w.id and y.version=w.version
                      and y.action='accept' and y.completion_id=x.id and y.actor=?))
                  and l.level_no-1=(select count(*) from maint.wo_acceptance_result b join maint.wo_execution v
                    on v.id=b.execution_id and v.action='accept' and v.completion_id=x.id
                    where b.wo_id=w.id and b.wo_version<=? and b.wo_version=f.version+b.level_no)
                """,
                        (r, n) -> {
                            var level = json.readTree(r.getString(4));
                            var strategies = level.path("approvers");
                            if (!level.path("signatureRequired").asBoolean(false)
                                    || !strategies.isArray()
                                    || strategies.isEmpty()) return null;
                            var facts =
                                    Map.<String, Object>of(
                                            "wo.ownerOrgId",
                                            r.getObject(9, UUID.class),
                                            "equipment.specialtyCode",
                                            r.getString(10),
                                            "wo.locationId",
                                            r.getObject(11, UUID.class),
                                            "wo.applicantId",
                                            r.getObject(12, UUID.class));
                            if (!candidates.matches(actor, strategies, facts)) return null;
                            return json.createObjectNode()
                                    .put("wo", id.toString())
                                    .put("version", version)
                                    .put("actor", actor.toString())
                                    .put("completion", r.getString(1))
                                    .put("rule", r.getString(2))
                                    .put("level", r.getInt(3))
                                    .put("equipment", r.getString(7))
                                    .put("installation", r.getString(8))
                                    .put("snapshot", r.getString(4))
                                    .put("repair", r.getString(5))
                                    .put("feedback", r.getString(6));
                        },
                        version,
                        id,
                        actor,
                        version,
                        version,
                        actor,
                        version)
                .stream()
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(null);
    }

    boolean eligible(State state, UUID actor) {
        return "PENDING_ACCEPTANCE".equals(state.status())
                && target(state.id(), state.version(), actor) != null;
    }

    void sign(
            State state,
            UUID actor,
            WorkCommand command,
            List<Integer> ratings,
            String credential) {
        scope.requireWrite("WO", state.id());
        if (!WorkExecution.validRatings(ratings) || blank(credential) || blank(command.reason()))
            throw bad();
        var current = target(state.id(), state.version(), actor);
        if (current == null) throw absent();
        var body = json.createObjectNode();
        body.set("target", current);
        body.set("command", json.valueToTree(command));
        body.set("ratings", json.valueToTree(ratings));
        TransactionSynchronizationManager.registerSynchronization(new Signing(state.id(), body));
        var signature =
                signatures
                        .getObject()
                        .sign(
                                new SignRequest(
                                        "WO",
                                        state.id(),
                                        "WO_ACCEPT",
                                        "PASSWORD",
                                        credential,
                                        null,
                                        null,
                                        null,
                                        true));
        if (signature == null) throw missing("本人有效签名");
        db.update(
                """
                insert into maint.wo_signed_acceptance(signature_id,wo_id,wo_version,actor,signed_at,content)
                values(?,?,?,?,?,?::jsonb)
                """,
                signature,
                state.id(),
                state.version(),
                actor,
                OffsetDateTime.now(clock),
                body.toString());
    }

    Optional<Fact> read(Kind kind, Check c) {
        if (!"accept".equals(c.action()) || !(kind == Kind.ACCEPTOR || kind == Kind.SIGN_OFF))
            return Optional.empty();
        scope.requireWrite("WO", c.order());
        var current = target(c.order(), c.version(), c.actor());
        if (current == null
                || !c.equipment().toString().equals(current.path("equipment").asText())
                || !c.acceptanceRule().toString().equals(current.path("rule").asText()))
            return Optional.empty();
        return db
                .query(
                        """
                select signature_id,signed_at,content::text from maint.wo_signed_acceptance
                where wo_id=? and wo_version=? and actor=?
                """,
                        (r, n) -> {
                            var body = json.readTree(r.getString(3));
                            if (!body.path("target").equals(current)
                                    || c.command() != null
                                            && !body.path("command").equals(c.command()))
                                return null;
                            var id = r.getObject(1, UUID.class);
                            var scores =
                                    Arrays.asList(
                                            json.treeToValue(
                                                    body.path("ratings"), Integer[].class));
                            var ref =
                                    new Reference(
                                            id,
                                            r.getObject(2, OffsetDateTime.class).toInstant(),
                                            Instant.MAX);
                            return new Fact(
                                    kind,
                                    c,
                                    ref,
                                    kind == Kind.ACCEPTOR
                                            ? new Confirmed()
                                            : new SignOff(id, scores));
                        },
                        c.order(),
                        c.version(),
                        c.actor())
                .stream()
                .filter(Objects::nonNull)
                .findFirst();
    }
}
