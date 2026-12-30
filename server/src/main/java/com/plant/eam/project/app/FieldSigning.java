package com.plant.eam.project.app;

import static com.plant.eam.project.app.ProjectStore.*;
import static com.plant.eam.project.domain.ProjectRules.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.contractor.api.ProjectAdmissionApi;
import com.plant.eam.iam.api.*;
import com.plant.eam.lifecycle.api.*;
import com.plant.eam.lifecycle.spi.ProjectTransfer.*;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.pm.api.*;
import com.plant.eam.project.api.*;
import com.plant.eam.project.api.ProjectModel.*;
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
public class FieldSigning implements com.plant.eam.audit.spi.HistoricalSignableContentProvider {
    private final JdbcTemplate db;
    private final ProjectAdmissionApi admission;
    private final ProjectStore s;
    private final ProjectChanges changes;
    private final ProjectReadiness site;
    private final ObjectMapper json;
    private final DataScopeChecker scope;

    public FieldSigning(
            JdbcTemplate db,
            ProjectAdmissionApi admission,
            ProjectStore s,
            ProjectChanges changes,
            ObjectMapper json,
            DataScopeChecker scope,
            ProjectReadiness site) {
        this.site = site;
        this.db = db;
        this.admission = admission;
        this.s = s;
        this.changes = changes;
        this.json = json;
        this.scope = scope;
    }

    private record ReviewSigning(UUID id, UUID actor, String purpose, JsonNode content)
            implements TransactionSynchronization {}

    @org.springframework.beans.factory.annotation.Autowired
    private ObjectProvider<SignatureApi> signing;

    public UUID signReview(ProjectFile f, String purpose, Object original, String credential) {
        var actor = s.require("PSSR_SIGN".equals(purpose) ? "pssr:manage" : "handover:manage");
        check(actor.deviceId() == null && credential != null && !credential.isBlank());
        var content =
                json.valueToTree(
                        Map.of(
                                "project",
                                f.id,
                                "version",
                                f.version,
                                "purpose",
                                purpose,
                                "original",
                                original));
        TransactionSynchronizationManager.registerSynchronization(
                new ReviewSigning(f.id, actor.id(), purpose, content));
        var signature =
                signing.getObject()
                        .sign(
                                new SignRequest(
                                        DOC,
                                        f.id,
                                        purpose,
                                        "PASSWORD",
                                        credential,
                                        null,
                                        null,
                                        null,
                                        true));
        expect(signature != null);
        db.update(
                "insert into project.review_signature(id,project_id,version,purpose,content,created_by,created_at) values(?,?,?,?,?::jsonb,?,?)",
                signature,
                f.id,
                f.version,
                purpose,
                s.encode(content),
                actor.id(),
                s.now());
        var status = signing.getObject().verify(signature);
        expect(
                status.valid()
                        && actor.id().equals(status.signerUserId())
                        && "REAUTH_INK".equals(status.level())
                        && purpose.equals(status.purpose()));
        return signature;
    }

    private record Signing(UUID project, JsonNode content) implements TransactionSynchronization {}

    public String docType() {
        return DOC;
    }

    public JsonNode signableContent(UUID id, String purpose) {
        if (("PSSR_SIGN".equals(purpose) || "PRJ_HANDOVER".equals(purpose))
                && TransactionSynchronizationManager.isSynchronizationActive())
            return TransactionSynchronizationManager.getSynchronizations().stream()
                    .filter(ReviewSigning.class::isInstance)
                    .map(ReviewSigning.class::cast)
                    .filter(
                            t ->
                                    t.id().equals(id)
                                            && t.purpose().equals(purpose)
                                            && s.actor().id().equals(t.actor()))
                    .map(ReviewSigning::content)
                    .findFirst()
                    .orElse(null);
        if (!"PRJ_FIELD".equals(purpose)
                || !TransactionSynchronizationManager.isSynchronizationActive()) return null;
        return TransactionSynchronizationManager.getSynchronizations().stream()
                .filter(Signing.class::isInstance)
                .map(Signing.class::cast)
                .filter(t -> t.project().equals(id))
                .map(Signing::content)
                .findFirst()
                .orElse(null);
    }

    public void requireSigningAllowed(UUID id, String purpose) {
        scope.requireWrite(DOC, id);
        if (signableContent(id, purpose) == null) throw denied();
    }

    public JsonNode signedContent(UUID id, String purpose, UUID signature) {
        scope.requireRead(DOC, id);
        if (!site.visible(s.get(id, false))) throw hidden();
        if ("PSSR_SIGN".equals(purpose) || "PRJ_HANDOVER".equals(purpose))
            return db
                    .query(
                            "select content from project.review_signature where id=? and project_id=? and purpose=?",
                            (r, n) -> json.readTree(r.getString(1)),
                            signature,
                            id,
                            purpose)
                    .stream()
                    .findFirst()
                    .orElse(null);
        if (!"PRJ_FIELD".equals(purpose)) return null;
        return db
                .query(
                        "select content from project.field_signature where id=? and project_id=?",
                        (r, n) -> json.readTree(r.getString(1)),
                        signature,
                        id)
                .stream()
                .findFirst()
                .orElse(null);
    }

    private record Target(UUID company, UUID location, Object original) {}

    private Target target(ProjectFile f, UUID id, UUID person) {
        if (f.status.equals("PREPARE")) {
            s.require("project:manage");
            var b =
                    f.briefings.stream()
                            .filter(
                                    v ->
                                            v.id().equals(id)
                                                    && v.revision() == f.reviews.size()
                                                    && v.attendees().contains(person)
                                                    && !v.signed().contains(person))
                            .findFirst()
                            .orElseThrow(ProjectStore::hidden);
            return new Target(b.company(), f.location, List.of(b, f.reviews.getLast()));
        }
        if (f.status.equals("EXECUTE") && f.changes.stream().anyMatch(v -> v.id().equals(id))) {
            s.require("change:apply");
            var v = ProjectChanges.change(f, id);
            expect(
                    v.kind().equals("VISA")
                            && person.equals(v.person())
                            && v.status().equals("DRAFT")
                            && v.signature() == null);
            return new Target(ProjectChanges.contract(f, v.contract()).company(), f.location, v);
        }
        s.require("project:manage");
        expect(Set.of("EXECUTE", "MID_ACCEPT").contains(f.status));
        var a =
                f.acceptance.stream()
                        .filter(
                                v ->
                                        id.equals(v.id())
                                                && person.equals(v.person())
                                                && v.signature() == null)
                        .findFirst()
                        .orElseThrow(ProjectStore::hidden);
        var item = ProjectSources.find(f, a.item());
        return new Target(a.company(), item.location(), List.of(a, item));
    }

    public ProjectAdmissionApi.Identity inspect(UUID id, UUID target, UUID person, String code) {
        var f = s.get(id, true);
        if (!site.visible(f)) throw hidden();
        var t = target(f, target, person);
        var info = admission.inspect(code, t.company(), t.location());
        if (!person.equals(info.person())) throw hidden();
        return info;
    }

    public UUID sign(UUID id, UUID op, FieldInk ink, String code) {
        var u = s.actor();
        if (!signable(
                u.deviceKind(),
                ink.matched(),
                ink.image() != null && ink.ink() != null,
                u.deviceId() != null)) throw denied();
        var f = s.get(id, true);
        if (!site.visible(f)) throw hidden();
        if (f.changes.stream().anyMatch(v -> v.id().equals(ink.target())))
            s.require("change:apply");
        else s.require("project:manage");
        var old = s.replay(op, id, "sign", ink);
        if (old != null) return old;
        expect(f.version == ink.version() && f.approval == null);
        var t = target(f, ink.target(), ink.person());
        var snapshot =
                json.valueToTree(
                        Map.of(
                                "project",
                                id,
                                "number",
                                f.number,
                                "content",
                                t.original(),
                                "intent",
                                ink,
                                "device",
                                u.deviceId(),
                                "witness",
                                u.id()));
        TransactionSynchronizationManager.registerSynchronization(new Signing(id, snapshot));
        var signature =
                admission.sign(
                        code,
                        ink.pass(),
                        ink.passVersion(),
                        ink.person(),
                        t.company(),
                        t.location(),
                        id,
                        ink.image(),
                        ink.ink());
        expect(signature != null);
        db.update(
                "insert into project.field_signature(id,project_id,target_id,person_id,created_by,created_at,content) values(?,?,?,?,?,?,?::jsonb)",
                signature,
                id,
                ink.target(),
                ink.person(),
                u.id(),
                s.now(),
                snapshot.toString());
        if (t.original() instanceof Variation v) {
            changes.update(
                    f,
                    v,
                    new Variation(
                            v.id(),
                            v.no(),
                            v.kind(),
                            v.note(),
                            v.amount(),
                            v.contract(),
                            v.person(),
                            signature,
                            v.moc(),
                            v.sourceVersion(),
                            v.status(),
                            v.instance(),
                            v.opinion()),
                    u.id());
        } else if (f.status.equals("PREPARE")) {
            f.briefings.replaceAll(
                    b -> {
                        if (!b.id().equals(ink.target())) return b;
                        var signed = new ArrayList<>(b.signed());
                        signed.add(ink.person());
                        return new Briefing(
                                b.id(),
                                b.revision(),
                                b.kind(),
                                b.content(),
                                b.company(),
                                b.attendees(),
                                signed,
                                b.presenter());
                    });
        } else
            f.acceptance.replaceAll(
                    a ->
                            !a.id().equals(ink.target())
                                    ? a
                                    : new Acceptance(
                                            a.id(),
                                            a.item(),
                                            a.kind(),
                                            a.result(),
                                            a.note(),
                                            a.company(),
                                            a.person(),
                                            signature,
                                            a.reviewer()));
        s.save(f, "sign", op, ink, u);
        return id;
    }
}
