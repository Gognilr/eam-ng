package com.plant.eam.asset.app;

import com.plant.eam.asset.api.*;
import com.plant.eam.asset.domain.AssetErrors;
import com.plant.eam.asset.domain.EquipmentModelSelection;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import java.time.OffsetDateTime;
import java.util.*;
import java.util.function.Consumer;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Q-536/541：设备普通修改的主数据新引用协作入口，无独立HTTP。 */
@Service
@NoDataScope(
        reason =
                "Q-536/541：equipment:edit及父WRITE/version，叶ASSET_CLASS READ和拟归属WRITE前后核验；只锁asset自有主数据，域专业经拥有方契约")
public class EquipmentMasterReferenceService {
    // hardcode-ok: 主数据标准第5节固定三层分类，设备引用叶子类。
    private static final int LEAF_LEVEL = 3;
    private final JdbcTemplate jdbc;
    private final EquipmentStatusWriteGuard equipment;
    private final PermissionApi permissions;
    private final UserScopeApi scopes;
    private final DataScopeChecker access;
    private final List<DocScopeApi> ownership;
    private final ClassificationCatalogAvailability catalogs;
    private final ObjectMapper mapper;

    public EquipmentMasterReferenceService(
            JdbcTemplate jdbc,
            EquipmentStatusWriteGuard equipment,
            PermissionApi permissions,
            UserScopeApi scopes,
            DataScopeChecker access,
            List<DocScopeApi> ownership,
            ClassificationCatalogAvailability catalogs,
            ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.equipment = equipment;
        this.permissions = permissions;
        this.scopes = scopes;
        this.access = access;
        this.ownership = List.copyOf(ownership);
        this.catalogs = catalogs;
        this.mapper = mapper;
    }

    public record References(ClassificationRef classification, ModelView model) {}

    @Transactional(propagation = Propagation.MANDATORY)
    public References lockForEdit(
            UUID equipmentId, Integer version, UUID classId, UUID manufacturerId, UUID modelId) {
        UUID actor = equipment.lockForEdit(equipmentId, version).actorId();
        return select(
                actor,
                classId,
                manufacturerId,
                modelId,
                classification -> authorize(actor, equipmentId, classification));
    }

    /** Q-537/544：分类来源与既有编辑一致，在插入前按拟属地校验设备WRITE。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public References lockForCreate(
            UUID equipmentId, UUID ownerOrgId, UUID classId, UUID manufacturerId, UUID modelId) {
        UUID actor = actor();
        editor(actor);
        return select(
                actor,
                classId,
                manufacturerId,
                modelId,
                classification -> {
                    classAccess(actor, classification.id());
                    if (!actor.equals(
                            equipment.authorizeCreation(
                                    equipmentId,
                                    ownerOrgId,
                                    classification.specialtyCode(),
                                    classification.domainCode()))) throw denied();
                });
    }

    private References select(
            UUID actor,
            UUID classId,
            UUID manufacturerId,
            UUID modelId,
            Consumer<ClassificationRef> authorize) {
        if (classId == null || manufacturerId == null || modelId == null)
            throw new BizException(CommonErrors.BAD_REQUEST);
        classAccess(actor, classId);
        List<JsonNode> chain = chain(classId);
        for (var node : chain) {
            var locked =
                    single(
                            "select to_jsonb(c) from asset.equip_class c where id=? for share",
                            uuid(node, "id"));
            if (!node.equals(locked)) throw conflict();
            editor(actor);
        }
        JsonNode leaf = validateChain(chain, classId);
        var classification = classification(leaf);
        authorize.accept(classification);
        catalogs.requireEnabled(classification);
        authorize.accept(classification);
        JsonNode maker =
                single(
                        "select to_jsonb(m) from asset.manufacturer m where id=? for share",
                        manufacturerId);
        editor(actor);
        if (!maker.path("enabled").asBoolean())
            throw new BizException(AssetErrors.MANUFACTURER_ACTION_INVALID);
        JsonNode selected =
                single("select to_jsonb(m) from asset.model m where id=? for share", modelId);
        editor(actor);
        // 型号按实际所属分类核READ，再检查三项匹配，范围外不能泄漏混搭详情。
        classAccess(actor, uuid(selected, "class_id"));
        ModelView model = model(selected);
        EquipmentModelSelection.requireMatches(classId, manufacturerId, modelId, model);
        if (!model.enabled()) throw new BizException(AssetErrors.MODEL_ACTION_INVALID);
        Runnable verify =
                () -> {
                    authorize.accept(classification);
                    if (!chain.equals(chain(classId))) throw conflict();
                    validateChain(chain, classId);
                    if (!maker.equals(
                                    single(
                                            "select to_jsonb(m) from asset.manufacturer m where id=? for share",
                                            manufacturerId))
                            || !selected.equals(
                                    single(
                                            "select to_jsonb(m) from asset.model m where id=? for share",
                                            modelId))) throw conflict();
                    catalogs.requireEnabled(classification);
                    authorize.accept(classification);
                };
        verify.run();
        if (!TransactionSynchronizationManager.isSynchronizationActive()) throw denied();
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void beforeCommit(boolean readOnly) {
                        if (readOnly) throw denied();
                        verify.run();
                    }
                });
        return new References(classification, model);
    }

    private void classAccess(UUID actor, UUID id) {
        editor(actor);
        int count = 0;
        for (var provider : ownership) {
            if ("ASSET_CLASS".equals(provider.docType())) count++;
            editor(actor);
        }
        if (count != 1) throw denied();
        access.requireRead("ASSET_CLASS", id);
        editor(actor);
    }

    private void authorize(UUID actor, UUID parentId, ClassificationRef target) {
        editor(actor);
        var current = equipment.lockForAttachment(parentId);
        if (!actor.equals(current.actorId())) throw denied();
        classAccess(actor, target.id());
        var classScope = scope(actor, "ASSET_CLASS", false);
        if (!classScope.includesDocument(
                target.id(),
                new DocumentScope(
                        Set.of(), target.specialtyCode(), target.domainCode(), false, true, true),
                false)) throw missing();
        var row = current.equipment();
        var projected =
                new DocumentScope(
                        row.ownerOrgId() == null ? Set.of() : Set.of(row.ownerOrgId()),
                        target.specialtyCode(),
                        target.domainCode(),
                        true,
                        true,
                        true);
        if (!scope(actor, "EQUIPMENT", true).includesDocument(parentId, projected, true))
            throw missing();
        editor(actor);
    }

    private ScopeFilter scope(UUID actor, String type, boolean write) {
        var result = scopes.scopeOf(actor, type, write);
        editor(actor);
        if (result == null || !actor.equals(result.userId()) || !type.equals(result.docType()))
            throw denied();
        return result;
    }

    private List<JsonNode> chain(UUID id) {
        return jdbc.query(
                """
            with recursive chain as (
                select c.*,array[c.id] as visited from asset.equip_class c where c.id=?
                union all
                select p.*,ch.visited || p.id from asset.equip_class p join chain ch on p.id=ch.parent_id
                where not p.id=any(ch.visited)
            ) select to_jsonb(ch)-'visited' from chain ch order by level,id
            """,
                (rs, n) -> mapper.readTree(rs.getString(1)),
                id);
    }

    private JsonNode validateChain(List<JsonNode> chain, UUID id) {
        if (chain.isEmpty()) throw missing();
        var leaf = chain.getLast();
        if (!id.equals(uuid(leaf, "id")) || leaf.path("level").asInt() != LEAF_LEVEL)
            throw new BizException(AssetErrors.CLASSIFICATION_INPUT_INVALID);
        if (chain.size() != LEAF_LEVEL) throw treeInvalid();
        JsonNode parent = null;
        for (int i = 0; i < chain.size(); i++) {
            var row = chain.get(i);
            String path =
                    parent == null
                            ? "/" + uuid(row, "id") + "/"
                            : parent.path("path").asText() + uuid(row, "id") + "/";
            if (row.path("level").asInt() != i + 1
                    || !Objects.equals(
                            uuid(row, "parent_id"), parent == null ? null : uuid(parent, "id"))
                    || !path.equals(row.path("path").asText())
                    || !leaf.path("domain_code").equals(row.path("domain_code"))
                    || !leaf.path("specialty_code").equals(row.path("specialty_code")))
                throw treeInvalid();
            if (!row.path("enabled").asBoolean())
                throw new BizException(AssetErrors.CLASSIFICATION_ACTION_INVALID);
            parent = row;
        }
        return leaf;
    }

    private JsonNode single(String sql, Object... args) {
        var rows = jdbc.queryForList(sql, String.class, args);
        if (rows.size() != 1) throw missing();
        return mapper.readTree(rows.getFirst());
    }

    private ClassificationRef classification(JsonNode n) {
        return new ClassificationRef(
                uuid(n, "id"),
                uuid(n, "parent_id"),
                text(n, "path"),
                n.path("level").asInt(),
                text(n, "code"),
                text(n, "name"),
                text(n, "domain_code"),
                text(n, "specialty_code"),
                text(n, "tag_prefix"),
                text(n, "force_criticality"),
                text(n, "default_se_kind"),
                n.path("sort").asInt(),
                n.path("enabled").asBoolean(),
                n.path("version").asInt(),
                List.of());
    }

    private ModelView model(JsonNode n) {
        return new ModelView(
                uuid(n, "id"),
                uuid(n, "manufacturer_id"),
                text(n, "model_no"),
                uuid(n, "class_id"),
                n.get("common_attrs").isNull() ? null : n.get("common_attrs"),
                uuid(n, "attr_version_id"),
                text(n, "remark"),
                n.path("enabled").asBoolean(),
                n.path("version").asInt(),
                at(n, "created_at"),
                uuid(n, "created_by"),
                at(n, "updated_at"),
                uuid(n, "updated_by"),
                List.of());
    }

    private static String text(JsonNode n, String key) {
        return n.path(key).isNull() ? null : n.path(key).asText();
    }

    private static UUID uuid(JsonNode n, String key) {
        var value = text(n, key);
        return value == null ? null : UUID.fromString(value);
    }

    private static OffsetDateTime at(JsonNode n, String key) {
        var value = text(n, key);
        return value == null ? null : OffsetDateTime.parse(value);
    }

    private void editor(UUID actor) {
        if (!actor.equals(actor()) || !permissions.has(actor, "asset:equipment:edit"))
            throw denied();
        if (!actor.equals(actor())) throw denied();
    }

    private UUID actor() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal principal)
                || principal.userId() == null)
            throw new BizException(CommonErrors.AUTHENTICATION_REQUIRED);
        return principal.userId();
    }

    private static BizException missing() {
        return new BizException(CommonErrors.NOT_FOUND);
    }

    private static BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }

    private static BizException conflict() {
        return new BizException(CommonErrors.VERSION_CONFLICT);
    }

    private static BizException treeInvalid() {
        return new BizException(AssetErrors.CLASSIFICATION_TREE_INVALID);
    }
}
