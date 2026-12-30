package com.plant.eam.pm.app;

import static com.plant.eam.pm.app.PmStore.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.knowledge.api.ReadCampaignApi;
import com.plant.eam.maint.api.*;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.pm.api.PmModel.*;
import com.plant.eam.rule.api.*;
import com.plant.eam.schedule.api.*;
import com.plant.eam.search.api.*;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
@NoDataScope(reason = "按当前任职、动作权限、所属范围与实物逐条核验，后台仅处理已绑定来源")
public class Procedures
        implements com.plant.eam.knowledge.spi.ProcedureReadingSource,
                com.plant.eam.search.spi.BatchSearchSourceProvider {
    private final PmStore s;
    private final AssetReferenceLockApi assets;
    private final ObjectProvider<ReviewGate> review;
    private final ObjectProvider<SearchIndexApi> search;
    private final ObjectProvider<ReadCampaignApi> reading;
    private final PermissionApi rights;

    public Procedures(
            PmStore s,
            AssetReferenceLockApi assets,
            ObjectProvider<ReviewGate> review,
            ObjectProvider<SearchIndexApi> search,
            ObjectProvider<ReadCampaignApi> reading,
            PermissionApi rights) {
        this.rights = rights;
        this.s = s;
        this.assets = assets;
        this.review = review;
        this.search = search;
        this.reading = reading;
    }

    public Row draft(Procedure input) {
        var actor = s.require("proc:edit");
        var c = assets.lockClass(input.classification(), true);
        check(
                input.steps().stream()
                        .allMatch(
                                v ->
                                        v.lower() == null
                                                || v.upper() == null
                                                || v.lower().compareTo(v.upper()) <= 0));
        var row =
                s.add(
                        "PROC",
                        new Owner(s.own().org(), c.specialtyCode(), c.domainCode(), null, null),
                        c.id(),
                        null,
                        input.work().title(),
                        "DRAFT",
                        input,
                        input.effective(),
                        null,
                        null,
                        actor);
        s.guard(row, true);
        return row;
    }

    public Row act(UUID id, String action, PmAction input) {
        var actor =
                s.require(
                        "submit".equals(action) || "copy".equals(action)
                                ? "proc:edit"
                                : "proc:publish");
        var row = s.get("PROC", id, !"copy".equals(action));
        expect(row.version() == input.version());
        var doc = s.body(row, Procedure.class);
        return switch (action) {
            case "copy" -> {
                check(input.target() != null && input.date() != null);
                yield draft(
                        new Procedure(
                                input.target(),
                                doc.work(),
                                input.date(),
                                doc.cycle(),
                                doc.steps(),
                                doc.scope()));
            }
            case "submit" ->
                    review.getObject()
                            .submit(
                                    row,
                                    "PM_PROC_FLOW",
                                    Map.of(
                                            "procedure.specialtyCode",
                                            row.owner().specialty(),
                                            "version.isFirst",
                                            s.rows("PROC", row.parent()).stream()
                                                    .noneMatch(
                                                            v ->
                                                                    v.is("PUBLISHED")
                                                                            || v.is("RETIRED"))));
            case "retire" -> {
                expect(row.is("PUBLISHED"));
                yield s.state(row, "RETIRED", actor);
            }
            case "announce" -> {
                expect(row.is("PUBLISHED") && input.date() != null);
                var audience =
                        new ReadCampaignApi.Audience(
                                false,
                                null,
                                input.target(),
                                input.target() == null ? row.owner().specialty() : null,
                                null);
                var delivery =
                        reading.getObject()
                                .start(
                                        new ReadCampaignApi.Start(
                                                "PROC", id, audience, input.date(), true));
                yield s.move(row, row.status(), null, delivery, actor, "announce");
            }
            default -> throw bad();
        };
    }

    public Optional<Row> applicable(UUID classification, String level) {
        return s.rows("PROC", classification).stream()
                .filter(
                        v ->
                                v.is("PUBLISHED")
                                        && !v.start().isAfter(s.today())
                                        && s.body(v, Procedure.class).work().level().equals(level))
                .findFirst();
    }

    public Optional<Row> forOrder(UUID actor, UUID classification, String level) {
        var row = applicable(classification, level);
        row.ifPresent(
                v -> {
                    if (!s.has(actor, "proc:view")
                            || !s.allows(actor, "PROC", v.id(), v.owner(), false)) throw absent();
                });
        return row;
    }

    public void activate(Row row) {
        if (!row.is("SCHEDULED") || row.start().isAfter(s.today())) return;
        s.mutex("PROC/" + row.parent());
        var current = s.raw("PROC", row.id(), true);
        if (!current.is("SCHEDULED") || current.version() != row.version()) return;
        expect(
                s.active(row.author())
                        && s.has(row.author(), "proc:edit")
                        && s.allows(row.author(), "PROC", row.id(), row.owner(), true));
        applicable(row.parent(), s.body(row, Procedure.class).work().level())
                .ifPresent(v -> s.state(v, "RETIRED", null));
        var published = s.state(row, "PUBLISHED", null);
        search.getObject().upsert(index(published));
        s.notice(published, "proc:view", "proc.published", "规程已发布", row.author());
    }

    public Optional<Original> readable(UUID user, UUID id) {
        if (!s.active(user) || !s.has(user, "proc:view")) return Optional.empty();
        return s.rows("PROC", null).stream()
                .filter(
                        v ->
                                v.id().equals(id)
                                        && (v.is("PUBLISHED") || v.is("RETIRED"))
                                        && !v.start().isAfter(s.today())
                                        && s.allows(user, "PROC", id, v.owner(), false))
                .map(v -> new Original(v.title(), "/pm/proc/" + id))
                .findFirst();
    }

    public Row original(UUID id) {
        var actor = s.require("proc:view");
        var row = s.get("PROC", id, false);
        if (readable(actor, id).isEmpty()
                && !s.has(actor, "proc:edit")
                && !s.has(actor, "proc:publish")) throw absent();
        return row;
    }

    public String docType() {
        return "PROC";
    }

    public SearchGroup group() {
        return SearchGroup.DOCUMENT;
    }

    public Optional<String> detailRoute(UUID id) {
        return Optional.of("/pm/proc/" + id);
    }

    private SearchDocument index(Row row) {
        var value = s.body(row, Procedure.class);
        var text =
                value.steps().stream()
                        .map(
                                v ->
                                        v.section()
                                                + " "
                                                + v.text()
                                                + " "
                                                + Objects.toString(v.standard(), ""))
                        .collect(java.util.stream.Collectors.joining(" "));
        return new SearchDocument(
                "PROC", row.id(), row.title(), text, null, null, null, "PUBLIC", row.created());
    }

    public Collection<SearchDocument> documents() {
        if (!rights.has(s.actor(), "sys:search:admin")) throw denied();
        return s.rows("PROC", null).stream()
                .filter(v -> v.is("PUBLISHED"))
                .map(this::index)
                .toList();
    }

    public Map<UUID, SearchDocument> readableDocuments(UUID actor, Set<UUID> ids) {
        if (!actor.equals(s.actor())) return Map.of();
        var result = new HashMap<UUID, SearchDocument>();
        for (var id : ids)
            if (readable(actor, id).isPresent()) {
                var row = s.get("PROC", id, false);
                if (row.is("PUBLISHED")) result.put(id, index(row));
            }
        return result;
    }
}
