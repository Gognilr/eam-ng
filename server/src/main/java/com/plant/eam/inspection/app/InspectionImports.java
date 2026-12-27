package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.api.InspectionModel.*;
import static com.plant.eam.inspection.app.InspectionAccess.*;
import static com.plant.eam.inspection.app.InspectionImportSheet.*;

import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.imports.*;
import com.plant.eam.common.security.*;
import com.plant.eam.inspection.domain.CheckRules;

import jakarta.validation.Validator;

import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.*;
import org.springframework.transaction.*;
import org.springframework.transaction.support.*;

import java.time.*;
import java.util.*;
import java.util.function.Supplier;

@Configuration(proxyBeanMethods = false)
class InspectionImports {
    @Bean
    ImportDef inspectionItemImport(InspectionImportAccess source) {
        return new Sheet(ITEMS, "子类巡检检查项", source);
    }

    @Bean
    ImportDef inspectionPointImport(InspectionImportAccess source) {
        return new Sheet(POINTS, "巡检打卡点", source);
    }

    @Bean
    ImportDef inspectionRouteImport(InspectionImportAccess source) {
        return new Sheet(ROUTES_SHEET, "巡检路线及设备", source);
    }

    private record Sheet(String code, String name, InspectionImportAccess source)
            implements ImportDef, ImportIssueReview {
        public List<ImportParam> params() {
            return List.of();
        }

        public List<ImportColumn> columns(Map<String, Object> params) {
            return InspectionImportSheet.columns(code);
        }

        public List<String> requiredPermissions() {
            return switch (code) {
                case ITEMS -> List.of(STD, "asset:class:view");
                case POINTS -> List.of(ROUTES, "asset:location:view");
                default ->
                        List.of(
                                ROUTES,
                                "asset:location:view",
                                "asset:equipment:view",
                                "sys:org:view");
            };
        }

        public List<String> uniqueKey() {
            return ITEMS.equals(code) ? List.of("classId", "code") : List.of("code");
        }

        public List<String> dependsOn() {
            return switch (code) {
                case ITEMS -> List.of();
                case POINTS -> List.of("T04_LOCATION");
                default -> List.of(POINTS, "T07_EQUIPMENT");
            };
        }

        public List<String> duplicateKeys(ImportRow r, ImportContext context) {
            var keys = new ArrayList<String>();
            var id = text(r, "id");
            if (id != null) keys.add("id:" + id.toLowerCase(Locale.ROOT));
            if (text(r, "code") != null)
                keys.add(
                        ImportFingerprint.of(
                                code,
                                Objects.toString(text(r, "classId"), "").toLowerCase(Locale.ROOT),
                                text(r, "code")));
            return keys;
        }

        public RowResult validate(ImportRow row, ImportContext ctx) {
            return source.validate(this, row, ctx);
        }

        public UpsertResult upsert(ImportRow row, ImportContext ctx) {
            return prepareWrite(row, ctx).write().get();
        }

        public PreparedWrite prepareWrite(ImportRow row, ImportContext ctx) {
            if (!ctx.confirming()
                    || !TransactionSynchronizationManager.isActualTransactionActive()
                    || TransactionSynchronizationManager.isCurrentTransactionReadOnly())
                throw denied();
            return source.plan(this, row, ctx);
        }

        public Review review(UUID actor, UUID job, String hash) {
            return source.review(actor, job, hash);
        }

        public ImportRow issueSource(ImportRow row, Map<String, Object> params) {
            return row;
        }

        public Review reviewIssues(UUID actor, List<ImportRow> sources) {
            return source.reviewIssues(this, actor, sources);
        }
    }

    @Component
    @NoDataScope(reason = "导入预检与确认重复校验当前主体、父范围和版本。回执只按本人、任务及来源摘要保存并复核结果归属")
    static class InspectionImportAccess {
        private final InspectionAccess access;
        private final CheckCatalog catalog;
        private final CheckItemStore store;
        private final CheckStandards checks;
        private final InspectionDirectory directory;
        private final Checkpoints points;
        private final InspectionTargets routes;
        private final InspectionReceipts receipts;
        private final JdbcTemplate db;
        private final Validator validator;
        private final TransactionTemplate preview;

        InspectionImportAccess(
                InspectionAccess access,
                CheckCatalog catalog,
                CheckItemStore store,
                CheckStandards checks,
                InspectionDirectory directory,
                Checkpoints points,
                InspectionTargets routes,
                InspectionReceipts receipts,
                JdbcTemplate db,
                Validator validator,
                PlatformTransactionManager manager) {
            this.access = access;
            this.catalog = catalog;
            this.store = store;
            this.checks = checks;
            this.directory = directory;
            this.points = points;
            this.routes = routes;
            this.receipts = receipts;
            this.db = db;
            this.validator = validator;
            this.preview = new TransactionTemplate(manager);
            preview.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            preview.setReadOnly(true);
        }

        private void authorize(Sheet def, UUID actor) {
            for (var permission : def.requiredPermissions())
                if (!actor.equals(access.require(permission).userId())) throw denied();
        }

        RowResult validate(Sheet def, ImportRow row, ImportContext ctx) {
            authorize(def, ctx.operatorId());
            try {
                return preview.execute(status -> plan(def, row, ctx).checked());
            } catch (BizException | IllegalArgumentException | ArithmeticException e) {
                return new RowResult(
                        List.of(new ImportFieldError(null, "请核对巡检字段、引用、原编号、版本及可维护范围")));
            }
        }

        private record Saved(UUID id, int version) {}

        private void existing(
                String type,
                UUID id,
                Integer version,
                String expectedCode,
                boolean lock,
                List<Object> evidence) {
            if (id == null) return;
            if (lock) directory.lock(type, id);
            directory.check(type, id, true);
            if (type.equals(POINT)) {
                var p = points.get(id);
                if (p.version() != version || !p.code().equals(expectedCode)) throw changed();
                evidence.add(p);
            } else {
                var r = routes.route(id);
                if (r.version() != version || !r.code().equals(expectedCode)) throw changed();
                evidence.add(r);
            }
        }

        ImportDef.PreparedWrite plan(Sheet def, ImportRow row, ImportContext ctx) {
            authorize(def, ctx.operatorId());
            if (ctx.jobId() == null
                    || ctx.sourceHash() == null
                    || !row.values().containsKey("template_" + def.code() + "_v1")) throw bad();
            var body = InspectionImportSheet.body(def.code(), row);
            if (!validator.validate(body).isEmpty()) throw bad();
            UUID id = uuid(text(row, "id"));
            Integer expected = integer(row, "version");
            version(id, expected);
            var facts = new ArrayList<Object>();
            boolean lock = ctx.confirming();
            String type;
            UUID classId = uuid(text(row, "classId"));
            Supplier<Saved> command;
            if (body instanceof CheckWrite item) {
                type = CLASS;
                if (classId == null) throw bad();
                var leaf = access.classification(classId, lock, item.item().enabled());
                access.checker.requireWrite(CLASS, classId);
                facts.add(leaf.version());
                facts.add(catalog.validate(item.item(), lock));
                var same =
                        store.standards(classId).stream()
                                .filter(i -> i.item().code().equals(item.item().code()))
                                .findFirst()
                                .orElse(null);
                if ((same == null) != (id == null)
                        || same != null && (!same.id().equals(id) || same.version() != expected))
                    throw changed();
                command =
                        () -> {
                            var saved = checks.save(classId, true, id, item, null);
                            return new Saved(saved.id(), saved.version());
                        };
            } else if (body instanceof CheckpointWrite point) {
                type = POINT;
                existing(POINT, id, expected, point.code(), lock, facts);
                var loc = directory.location(point.locationId(), lock);
                if (!"ACTIVE".equals(loc.status())) throw bad();
                access.owner(POINT, loc.effectiveOwnerOrgId(), true);
                facts.add(loc.version());
                facts.add(loc.effectiveOwnerOrgId());
                if (id == null
                        && Boolean.TRUE.equals(
                                db.queryForObject(
                                        "select exists(select 1 from inspection.checkpoint where"
                                            + " code=?)",
                                        Boolean.class,
                                        point.code()))) throw changed();
                if (id != null
                        && points.get(id).bound()
                        && !points.get(id).locationId().equals(point.locationId())) throw changed();
                command =
                        () -> {
                            var saved = points.write(id, point, null);
                            return new Saved(saved.id(), saved.version());
                        };
            } else if (body instanceof RouteWrite route) {
                type = ROUTE;
                existing(ROUTE, id, expected, route.code(), lock, facts);
                if (id == null
                        && Boolean.TRUE.equals(
                                db.queryForObject(
                                        "select exists(select 1 from inspection.route where"
                                            + " code=?)",
                                        Boolean.class,
                                        route.code()))) throw changed();
                access.owner(ROUTE, route.ownerOrgId(), true);
                var owner = directory.org(route.ownerOrgId(), lock && route.enabled(), false);
                var team = directory.org(route.teamOrgId(), lock && route.enabled(), true);
                if (route.enabled()
                        && (!"ACTIVE".equals(owner.status())
                                || !"ACTIVE".equals(team.status())
                                || !"TEAM".equals(team.typeCode()))) throw bad();
                facts.add(owner.version());
                facts.add(team.version());
                for (var stop : route.points()) {
                    CheckRules.unique(stop.equipmentIds());
                    var point = points.read(stop.checkpointId(), false, lock && route.enabled());
                    if (route.enabled() && !point.enabled()) throw changed();
                    facts.add(point);
                    for (var e : stop.equipmentIds())
                        facts.add(
                                choice(
                                        lock
                                                ? access.locks.lockEquipment(e)
                                                : access.equipment.get(e)));
                }
                command =
                        () -> {
                            var saved = routes.writeRoute(id, route, null);
                            return new Saved(saved.id(), saved.version());
                        };
            } else throw bad();
            var result =
                    new RowResult(
                            List.of(),
                            id == null ? "CREATED" : "UPDATED",
                            receipts.hash(def.code(), classId, id, body, facts));
            return new ImportDef.PreparedWrite(
                    result,
                    () -> {
                        if (!lock) throw denied();
                        authorize(def, ctx.operatorId());
                        var saved = command.get();
                        written(
                                db.update(
                                        """
                                        insert into inspection.import_reference(job_id,actor_id,source_hash,doc_type,target_id,result_id)
                                        values(?,?,?,?,?,?)
                                        """,
                                        ctx.jobId(),
                                        ctx.operatorId(),
                                        ctx.sourceHash(),
                                        type,
                                        CLASS.equals(type) ? classId : saved.id(),
                                        saved.id()));
                        return new UpsertResult(
                                saved.id(),
                                id == null,
                                Map.of("id", saved.id().toString(), "version", saved.version()));
                    });
        }

        ImportDef.Review review(UUID actor, UUID job, String hash) {
            if (!actor.equals(access.actor().userId()))
                return new ImportDef.Review(false, Map.of());
            var rows =
                    db.query(
                            "select doc_type,target_id,source_hash from inspection.import_reference"
                                + " where job_id=? and actor_id=?",
                            (r, n) ->
                                    Map.entry(
                                            r.getString(1),
                                            Map.entry(r.getObject(2, UUID.class), r.getString(3))),
                            job,
                            actor);
            for (var row : rows) {
                String type = row.getKey();
                var id = row.getValue().getKey();
                if (!row.getValue().getValue().equals(hash)
                        || !(CLASS.equals(type)
                                ? access.checker.canRead(CLASS, id)
                                : directory.visible(type, id)))
                    return new ImportDef.Review(false, Map.of());
            }
            return new ImportDef.Review(true, Map.of());
        }

        ImportDef.Review reviewIssues(Sheet def, UUID actor, List<ImportRow> sources) {
            authorize(def, actor);
            try {
                for (var row : sources) {
                    UUID id = uuid(text(row, "id"));
                    if (ITEMS.equals(def.code())) {
                        UUID leaf = uuid(text(row, "classId"));
                        if (leaf == null
                                || !access.checker.canRead(CLASS, leaf)
                                || id != null
                                        && store.standards(leaf).stream()
                                                .noneMatch(i -> i.id().equals(id))) throw missing();
                    } else if (POINTS.equals(def.code())) {
                        UUID location = uuid(text(row, "locationId"));
                        if (location == null
                                || !access.checker.canRead("ASSET_LOCATION", location)
                                || id != null && !directory.visible(POINT, id)) throw missing();
                    } else {
                        var route = (RouteWrite) body(def.code(), row);
                        if (!validator.validate(route).isEmpty()
                                || id != null && !directory.visible(ROUTE, id)
                                || !access.checker.canRead("ORG_UNIT", route.ownerOrgId())
                                || !access.checker.canRead("ORG_UNIT", route.teamOrgId()))
                            throw missing();
                        for (var stop : route.points())
                            if (!directory.visiblePoint(stop.checkpointId())
                                    || !stop.equipmentIds().stream()
                                            .allMatch(e -> access.checker.canRead(EQUIP, e)))
                                throw missing();
                    }
                }
            } catch (BizException | IllegalArgumentException e) {
                return new ImportDef.Review(false, Map.of());
            }
            return new ImportDef.Review(true, Map.of());
        }
    }
}
