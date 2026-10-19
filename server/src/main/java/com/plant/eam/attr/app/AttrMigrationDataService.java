package com.plant.eam.attr.app;

import com.plant.eam.attr.api.*;
import com.plant.eam.attr.domain.AttrErrors;
import com.plant.eam.attr.spi.MigrationPlan;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
@NoDataScope(reason = "Q-523：仅锁attr自有模板/版本/真实任务，核后台实际创建人；数据集完整WRITE由资产拥有方校验")
public class AttrMigrationDataService implements AttrMigrationDataApi {
    // hardcode-ok: 迁移结构固定包含来源与目标两个不同模板版本，不是业务阈值。
    private static final int VERSION_PAIR_SIZE = 2;
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public AttrMigrationDataService(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public AttrMigrationDataRef require(MigrationPlan plan, UUID actor, boolean execution) {
        return read(plan, actor, execution, null);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void verifyCompletion(MigrationPlan plan, AttrMigrationDataRef expected) {
        if (expected == null || expected.migrationId() == null) throw denied();
        var actual = read(plan, expected.actorId(), true, expected.migrationId());
        if (!Objects.equals(expected.fromDefinitionHash(), actual.fromDefinitionHash())
                || !Objects.equals(expected.toDefinitionHash(), actual.toDefinitionHash()))
            throw new BizException(AttrErrors.TEMPLATE_STATE_CONFLICT);
        if (!expected.equals(actual)) throw changed();
    }

    private AttrMigrationDataRef read(
            MigrationPlan plan, UUID actor, boolean execution, UUID completionId) {
        identity(actor, execution);
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) throw denied();
        if (plan == null
                || plan.templateId() == null
                || plan.fromVersionId() == null
                || plan.toVersionId() == null
                || plan.fromVersionId().equals(plan.toVersionId())
                || !"EQUIP_CLASS".equals(plan.targetKind())) throw changed();
        var templates =
                jdbc.query(
                        "select target_kind,target_ref,enabled from sys.attr_template where id=? for share",
                        (rs, n) ->
                                new Target(
                                        rs.getString("target_kind"),
                                        rs.getString("target_ref"),
                                        rs.getBoolean("enabled")),
                        plan.templateId());
        identity(actor, execution);
        if (templates.size() != 1
                || !templates.getFirst().enabled()
                || !"EQUIP_CLASS".equals(templates.getFirst().kind())
                || !Objects.equals(plan.targetRef(), templates.getFirst().ref())) throw changed();
        var versions =
                jdbc.query(
                        "select id,status,definition::text from sys.attr_template_version where template_id=? and (id=? or id=?) order by id for share",
                        (rs, n) ->
                                new Version(
                                        rs.getObject("id", UUID.class),
                                        rs.getString("status"),
                                        mapper.readTree(rs.getString("definition"))),
                        plan.templateId(),
                        plan.fromVersionId(),
                        plan.toVersionId());
        identity(actor, execution);
        if (versions.size() != VERSION_PAIR_SIZE) throw changed();
        var from =
                versions.stream()
                        .filter(v -> v.id().equals(plan.fromVersionId()))
                        .findFirst()
                        .orElseThrow(this::changed);
        var to =
                versions.stream()
                        .filter(v -> v.id().equals(plan.toVersionId()))
                        .findFirst()
                        .orElseThrow(this::changed);
        if (!Set.of("PUBLISHED", "RETIRED").contains(from.status())
                || !"PUBLISHED".equals(to.status())) throw changed();
        var operations = plan.mapping() == null ? null : plan.mapping().get("operations");
        if (operations == null || !operations.isArray() || operations.size() != 1) throw changed();
        var operation = operations.get(0);
        String source = text(operation, "from"), destination = text(operation, "to");
        if (!"RENAME_FIELD".equals(text(operation, "type"))
                || source == null
                || destination == null
                || !source.matches("^[a-z][A-Za-z0-9]*$")
                || !destination.matches("^[a-z][A-Za-z0-9]*$")
                || source.equals(destination)) throw changed();
        String oldType = fieldType(from.definition(), source),
                newType = fieldType(to.definition(), destination);
        if (oldType == null || !oldType.equals(newType)) throw changed();
        UUID migrationId = null, verifiedActor = actor;
        Integer affectedCount = null;
        if (execution) {
            var jobs =
                    jdbc.query(
                            "select id,created_by,status,affected_count,done_count from sys.attr_migration where template_id=? and from_version_id=? and to_version_id=? and created_by=? and mapping=cast(? as jsonb) and (status='RUNNING' or (id=? and status='DONE')) for share",
                            (rs, n) ->
                                    new Job(
                                            rs.getObject("id", UUID.class),
                                            rs.getObject("created_by", UUID.class),
                                            rs.getString("status"),
                                            rs.getObject("affected_count", Integer.class),
                                            rs.getObject("done_count", Integer.class)),
                            plan.templateId(),
                            plan.fromVersionId(),
                            plan.toVersionId(),
                            actor,
                            mapper.writeValueAsString(plan.mapping()),
                            completionId);
            identity(actor, true);
            if (jobs.size() != 1
                    || !actor.equals(jobs.getFirst().actor())
                    || (completionId != null && !completionId.equals(jobs.getFirst().id())))
                throw denied();
            var job = jobs.getFirst();
            if (job.affectedCount() == null
                    || job.affectedCount() < 0
                    || ("DONE".equals(job.status())
                            && !job.affectedCount().equals(job.doneCount()))) throw changed();
            migrationId = job.id();
            verifiedActor = job.actor();
            affectedCount = job.affectedCount();
        }
        identity(actor, execution);
        return new AttrMigrationDataRef(
                plan.templateId(),
                plan.fromVersionId(),
                plan.toVersionId(),
                templates.getFirst().ref(),
                source,
                destination,
                oldType,
                migrationId,
                verifiedActor,
                affectedCount,
                definitionHash(from.definition()),
                definitionHash(to.definition()));
    }

    /** Q-524：PG JSONB读出的完整定义冻结，覆盖映射字段以外的分区、名称、单位等。 */
    private String definitionHash(JsonNode definition) {
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(mapper.writeValueAsBytes(definition)));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("模板定义摘要算法不可用", error);
        }
    }

    private String fieldType(JsonNode definition, String code) {
        if (definition == null || !definition.isObject() || !definition.path("fields").isArray())
            return null;
        String result = null;
        for (var field : definition.path("fields"))
            if (code.equals(text(field, "code"))) {
                if (result != null) throw changed();
                result = text(field, "type");
            }
        return result;
    }

    private String text(JsonNode node, String field) {
        var value = node == null ? null : node.get(field);
        return value != null && value.isTextual() ? value.asString() : null;
    }

    private void identity(UUID actor, boolean execution) {
        if (actor == null) throw denied();
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null) {
            if (execution) return;
            throw new BizException(CommonErrors.AUTHENTICATION_REQUIRED);
        }
        if (!auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal p)
                || !actor.equals(p.userId())) throw denied();
    }

    private BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }

    private BizException changed() {
        return new BizException(AttrErrors.MIGRATION_MAPPING_INVALID, "迁移版本、状态或字段映射不一致");
    }

    private record Target(String kind, String ref, boolean enabled) {}

    private record Version(UUID id, String status, JsonNode definition) {}

    private record Job(
            UUID id, UUID actor, String status, Integer affectedCount, Integer doneCount) {}
}
