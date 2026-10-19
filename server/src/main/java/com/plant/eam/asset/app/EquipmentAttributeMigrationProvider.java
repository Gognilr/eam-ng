package com.plant.eam.asset.app;

import com.plant.eam.attr.api.*;
import com.plant.eam.attr.spi.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

@Component
@NoDataScope(reason = "Q-521/523：自有设备/型号完整旧版本集，真实预览身份或attr运行任务创建人回执，固定权限/当前逐条WRITE，全批锁/审计及提交前完整回读")
public class EquipmentAttributeMigrationProvider implements AttrMigrationProvider {
    private final JdbcTemplate jdbc;
    private final AttrMigrationDataApi metadata;
    private final AttrTemplateApi templates;
    private final PermissionApi permissions;
    private final UserScopeApi scopes;
    private final List<DocScopeApi> ownership;
    private final AuditApi audit;
    private final Clock clock;
    private final ObjectMapper mapper;

    public EquipmentAttributeMigrationProvider(
            JdbcTemplate jdbc,
            AttrMigrationDataApi metadata,
            AttrTemplateApi templates,
            PermissionApi permissions,
            UserScopeApi scopes,
            List<DocScopeApi> ownership,
            AuditApi audit,
            Clock clock,
            ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.metadata = metadata;
        this.templates = templates;
        this.permissions = permissions;
        this.scopes = scopes;
        this.ownership = List.copyOf(ownership);
        this.audit = audit;
        this.clock = clock;
        this.mapper = mapper;
    }

    @Override
    public String targetKind() {
        return "EQUIP_CLASS";
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public MigrationImpact preview(MigrationPlan input, UUID actor) {
        var context = context(input, actor, false);
        var batch = rows(context.plan().fromVersionId(), false);
        authorize(context, batch);
        var examples = new ArrayList<MigrationExample>();
        for (var row : batch) {
            converted(context, row);
            var value = values(row);
            if (examples.isEmpty() && value != null && value.has(context.receipt().fromField())) {
                var source = value.get(context.receipt().fromField()).deepCopy();
                examples.add(
                        new MigrationExample(
                                context.receipt().fromField(),
                                context.receipt().toField(),
                                source,
                                source.deepCopy()));
            }
        }
        verifyPreview(context, batch);
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void beforeCommit(boolean readOnly) {
                        verifyPreview(context, batch);
                    }
                });
        return new MigrationImpact(batch.size(), examples);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void migrate(MigrationPlan input, UUID actor) {
        var context = context(input, actor, true);
        // Q-523：冻结两个完整根参数数据集，避免只锁已查到行而遗漏新的旧版本记录。
        jdbc.execute("lock table asset.equipment,asset.model in share row exclusive mode");
        var batch = rows(context.plan().fromVersionId(), true);
        if (context.receipt().affectedCount() == null
                || batch.size() != context.receipt().affectedCount()) throw conflict();
        authorize(context, batch);
        var values = new ArrayList<JsonNode>();
        for (var row : batch) values.add(converted(context, row));
        if (!batch.equals(rows(context.plan().fromVersionId(), true))) throw conflict();
        authorize(context, batch);
        OffsetDateTime at = OffsetDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
        var frozen = new ArrayList<Row>();
        for (int index = 0; index < batch.size(); index++) {
            var row = batch.get(index);
            var value = values.get(index);
            String json = value == null ? null : mapper.writeValueAsString(value);
            int changed =
                    row.model()
                            ? jdbc.update(
                                    "update asset.model set common_attrs=cast(? as jsonb),attr_version_id=?,updated_at=?,updated_by=?,version=version+1 where id=? and version=? and attr_version_id=?",
                                    json,
                                    context.plan().toVersionId(),
                                    at,
                                    actor,
                                    row.id(),
                                    row.snapshot().path("version").intValue(),
                                    context.plan().fromVersionId())
                            : jdbc.update(
                                    "update asset.equipment set attrs=cast(? as jsonb),attr_version_id=?,updated_at=?,updated_by=?,version=version+1 where id=? and version=? and attr_version_id=?",
                                    json,
                                    context.plan().toVersionId(),
                                    at,
                                    actor,
                                    row.id(),
                                    row.snapshot().path("version").intValue(),
                                    context.plan().fromVersionId());
            if (changed != 1) throw conflict();
            var current = one(row);
            expectedWrite(context, row, current, value, at);
            frozen.add(current);
        }
        verifyExecution(context, frozen);
        String name = principalName();
        for (var row : frozen) {
            check(context);
            if (audit.log(
                            new AuditCommand(
                                    "BUSINESS",
                                    "asset.attribute.migrated",
                                    "asset",
                                    row.model() ? "ASSET_MODEL" : "EQUIPMENT",
                                    row.id(),
                                    actor,
                                    name,
                                    "迁移顶层属性字段编码",
                                    Map.of(
                                            "templateId",
                                            context.plan().templateId(),
                                            "fromVersionId",
                                            context.plan().fromVersionId(),
                                            "toVersionId",
                                            context.plan().toVersionId(),
                                            "fromField",
                                            context.receipt().fromField(),
                                            "toField",
                                            context.receipt().toField())))
                    == null) throw new BizException(CommonErrors.INTERNAL_ERROR);
        }
        verifyExecution(context, frozen);
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void beforeCommit(boolean readOnly) {
                        verifyExecution(context, frozen);
                    }
                });
    }

    private Context context(MigrationPlan input, UUID actor, boolean execution) {
        if (input == null
                || input.mapping() == null
                || actor == null
                || !TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) throw denied();
        var plan =
                new MigrationPlan(
                        input.templateId(),
                        input.fromVersionId(),
                        input.toVersionId(),
                        input.targetKind(),
                        input.targetRef(),
                        input.mapping().deepCopy());
        var marker = principal();
        if (!execution && marker == null)
            throw new BizException(CommonErrors.AUTHENTICATION_REQUIRED);
        if (marker != null && !actor.equals(marker)) throw denied();
        var provisional = new Context(plan, actor, marker, null);
        check(provisional);
        var receipt = metadata.require(plan, actor, execution);
        check(provisional);
        if (receipt == null
                || !actor.equals(receipt.actorId())
                || !plan.templateId().equals(receipt.templateId())
                || !plan.fromVersionId().equals(receipt.fromVersionId())
                || !plan.toVersionId().equals(receipt.toVersionId())
                || !Objects.equals(plan.targetRef(), receipt.targetRef())
                || (execution && receipt.migrationId() == null)
                || (!execution && receipt.migrationId() != null)) throw denied();
        return new Context(plan, actor, marker, receipt);
    }

    private List<Row> rows(UUID version, boolean write) {
        var rows = new ArrayList<Row>();
        if (write) {
            rows.addAll(
                    jdbc.query(
                            "select to_jsonb(e)::text as snapshot,c.code,c.domain_code,c.specialty_code from asset.equipment e join asset.equip_class c on c.id=e.class_id where e.attr_version_id=? order by e.id for update of e for share of c",
                            (rs, n) -> row(false, rs),
                            version));
            rows.addAll(
                    jdbc.query(
                            "select to_jsonb(m)::text as snapshot,c.code,c.domain_code,c.specialty_code from asset.model m join asset.equip_class c on c.id=m.class_id where m.attr_version_id=? order by m.id for update of m for share of c",
                            (rs, n) -> row(true, rs),
                            version));
        } else {
            rows.addAll(
                    jdbc.query(
                            "select to_jsonb(e)::text as snapshot,c.code,c.domain_code,c.specialty_code from asset.equipment e join asset.equip_class c on c.id=e.class_id where e.attr_version_id=? order by e.id for share of e,c",
                            (rs, n) -> row(false, rs),
                            version));
            rows.addAll(
                    jdbc.query(
                            "select to_jsonb(m)::text as snapshot,c.code,c.domain_code,c.specialty_code from asset.model m join asset.equip_class c on c.id=m.class_id where m.attr_version_id=? order by m.id for share of m,c",
                            (rs, n) -> row(true, rs),
                            version));
        }
        return List.copyOf(rows);
    }

    private Row row(boolean model, java.sql.ResultSet rs) throws java.sql.SQLException {
        var json = (ObjectNode) mapper.readTree(rs.getString("snapshot"));
        return new Row(
                model,
                UUID.fromString(json.path("id").asString()),
                json,
                rs.getString("code"),
                rs.getString("domain_code"),
                rs.getString("specialty_code"));
    }

    private Row one(Row expected) {
        var found =
                expected.model()
                        ? jdbc.query(
                                "select to_jsonb(m)::text as snapshot,c.code,c.domain_code,c.specialty_code from asset.model m join asset.equip_class c on c.id=m.class_id where m.id=?",
                                (rs, n) -> row(true, rs),
                                expected.id())
                        : jdbc.query(
                                "select to_jsonb(e)::text as snapshot,c.code,c.domain_code,c.specialty_code from asset.equipment e join asset.equip_class c on c.id=e.class_id where e.id=?",
                                (rs, n) -> row(false, rs),
                                expected.id());
        if (found.size() != 1) throw conflict();
        return found.getFirst();
    }

    private void authorize(Context context, List<Row> batch) {
        check(context);
        for (var row : batch) {
            String permission = row.model() ? "asset:model:edit" : "asset:equipment:edit",
                    type = row.model() ? "ASSET_CLASS" : "EQUIPMENT";
            if (!permissions.has(context.actor(), permission)) throw denied();
            check(context);
            int matches = 0;
            for (var provider : ownership) {
                if (type.equals(provider.docType())) matches++;
                check(context);
            }
            if (matches != 1) throw denied();
            var scope = scopes.scopeOf(context.actor(), type, true);
            check(context);
            if (scope == null
                    || !context.actor().equals(scope.userId())
                    || !type.equals(scope.docType())) throw denied();
            UUID classification = UUID.fromString(row.snapshot().path("class_id").asString());
            if (!targetMatches(context.receipt().targetRef(), classification, row.classCode()))
                throw new IllegalArgumentException("记录分类与迁移模板绑定不一致");
            DocumentScope owned;
            if (row.model())
                owned =
                        new DocumentScope(
                                Set.of(), row.specialty(), row.domain(), false, true, true);
            else {
                var org = row.snapshot().get("owner_org_id");
                owned =
                        new DocumentScope(
                                org == null || org.isNull()
                                        ? Set.of()
                                        : Set.of(UUID.fromString(org.asString())),
                                row.snapshot().path("specialty_code").asString(),
                                row.snapshot().path("domain_code").asString(),
                                true,
                                true,
                                true);
            }
            if (!scope.includesDocument(row.model() ? classification : row.id(), owned, true))
                throw new BizException(CommonErrors.NOT_FOUND);
            if (!permissions.has(context.actor(), permission)) throw denied();
            check(context);
        }
    }

    private boolean targetMatches(String ref, UUID classId, String code) {
        if (ref == null) return true;
        try {
            var parsed = UUID.fromString(ref);
            if (ref.equalsIgnoreCase(parsed.toString())) return classId.equals(parsed);
        } catch (IllegalArgumentException ignored) {
            /* Q-476：存量分类编码绑定不自动改挂。 */
        }
        return ref.equals(code);
    }

    private JsonNode values(Row row) {
        var value = row.snapshot().get(row.model() ? "common_attrs" : "attrs");
        return value == null || value.isNull() ? null : value.deepCopy();
    }

    private JsonNode converted(Context context, Row row) {
        var result =
                EquipmentAttributeRename.apply(
                        context.receipt().fromField(), context.receipt().toField(), values(row));
        var validation =
                templates.validate(
                        context.plan().toVersionId(),
                        result == null ? mapper.createObjectNode() : result.deepCopy(),
                        row.model());
        check(context);
        if (validation == null || validation.valid() != validation.errors().isEmpty())
            throw denied();
        if (!validation.valid()) throw new IllegalArgumentException("转换后的参数不符合目标模板");
        return result;
    }

    private void expectedWrite(
            Context context, Row before, Row after, JsonNode value, OffsetDateTime at) {
        var expected = before.snapshot().deepCopy();
        var actual = after.snapshot().deepCopy();
        ((ObjectNode) expected)
                .remove(
                        List.of(
                                "attrs",
                                "common_attrs",
                                "attr_version_id",
                                "version",
                                "updated_at",
                                "updated_by",
                                "sync_seq"));
        ((ObjectNode) actual)
                .remove(
                        List.of(
                                "attrs",
                                "common_attrs",
                                "attr_version_id",
                                "version",
                                "updated_at",
                                "updated_by",
                                "sync_seq"));
        if (!expected.equals(actual)
                || before.model() != after.model()
                || !before.id().equals(after.id())
                || !Objects.equals(before.classCode(), after.classCode())
                || !Objects.equals(before.domain(), after.domain())
                || !Objects.equals(before.specialty(), after.specialty())
                || after.snapshot().path("version").intValue()
                        != before.snapshot().path("version").intValue() + 1
                || !context.plan()
                        .toVersionId()
                        .toString()
                        .equals(after.snapshot().path("attr_version_id").asString())
                || !context.actor()
                        .toString()
                        .equals(after.snapshot().path("updated_by").asString())
                || !at.toInstant()
                        .equals(
                                OffsetDateTime.parse(after.snapshot().path("updated_at").asString())
                                        .toInstant())
                || !Objects.equals(value, values(after))) throw conflict();
    }

    private void verifyPreview(Context context, List<Row> expected) {
        check(context);
        if (!context.receipt().equals(metadata.require(context.plan(), context.actor(), false)))
            throw conflict();
        check(context);
        var current = rows(context.plan().fromVersionId(), false);
        if (!expected.equals(current)) throw conflict();
        authorize(context, current);
        if (!expected.equals(rows(context.plan().fromVersionId(), false))) throw conflict();
        check(context);
    }

    private void verifyExecution(Context context, List<Row> expected) {
        check(context);
        metadata.verifyCompletion(context.plan(), context.receipt());
        check(context);
        if (!rows(context.plan().fromVersionId(), true).isEmpty()) throw conflict();
        var current = expected.stream().map(this::one).toList();
        if (!expected.equals(current)) throw conflict();
        authorize(context, current);
        for (var row : current) convertedValidation(context, row);
        if (!expected.equals(expected.stream().map(this::one).toList())
                || !rows(context.plan().fromVersionId(), true).isEmpty()) throw conflict();
        check(context);
    }

    private void convertedValidation(Context context, Row row) {
        var value = values(row);
        var validation =
                templates.validate(
                        context.plan().toVersionId(),
                        value == null ? mapper.createObjectNode() : value,
                        row.model());
        check(context);
        if (validation == null || !validation.valid() || !validation.errors().isEmpty())
            throw conflict();
    }

    private void check(Context context) {
        if (!Objects.equals(context.principal(), principal())
                || !permissions.has(context.actor(), "sys:attr:publish")) throw denied();
        if (!Objects.equals(context.principal(), principal())) throw denied();
    }

    private UUID principal() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null) return null;
        if (!auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal user)
                || user.userId() == null) throw denied();
        return user.userId();
    }

    private String principalName() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getPrincipal() instanceof UserPrincipal p
                ? p.getUsername()
                : null;
    }

    private BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }

    private BizException conflict() {
        return new BizException(CommonErrors.VERSION_CONFLICT);
    }

    private record Context(
            MigrationPlan plan, UUID actor, UUID principal, AttrMigrationDataRef receipt) {}

    private record Row(
            boolean model,
            UUID id,
            ObjectNode snapshot,
            String classCode,
            String domain,
            String specialty) {}
}
