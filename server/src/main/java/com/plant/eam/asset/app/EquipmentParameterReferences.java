package com.plant.eam.asset.app;

import static com.plant.eam.asset.app.EquipmentParameterQueryService.same;

import com.plant.eam.asset.api.EquipmentApi;
import com.plant.eam.asset.api.EquipmentParameterView.EquipmentParameterRow;
import com.plant.eam.asset.api.LocationApi;
import com.plant.eam.attr.api.EquipmentParameterApi.Field;
import com.plant.eam.attr.api.EquipmentParameterApi.Reference;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.security.DocScopeApi;
import com.plant.eam.file.api.FileApi;
import com.plant.eam.org.api.OrgQueryApi;
import java.util.*;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

/** Q-682：只展示独立获准的引用名称。历史保留资格不能代替当前查看权。 */
@Component
public class EquipmentParameterReferences {
    private final EquipmentApi equipment;
    private final LocationApi locations;
    private final OrgQueryApi org;
    private final FileApi files;
    private final PermissionApi permissions;
    private final UserScopeApi scopes;
    private final DataScopeChecker access;
    private final List<DocScopeApi> owners;

    public EquipmentParameterReferences(
            EquipmentApi equipment,
            LocationApi locations,
            OrgQueryApi org,
            FileApi files,
            PermissionApi permissions,
            UserScopeApi scopes,
            DataScopeChecker access,
            List<DocScopeApi> owners) {
        this.equipment = equipment;
        this.locations = locations;
        this.org = org;
        this.files = files;
        this.permissions = permissions;
        this.scopes = scopes;
        this.access = access;
        this.owners = List.copyOf(owners);
    }

    List<EquipmentParameterRow> resolve(
            Authentication auth, UUID actor, UUID parent, List<Field> fields) {
        var result = new ArrayList<EquipmentParameterRow>();
        Map<UUID, String> attachments = new HashMap<>();
        if (fields.stream().anyMatch(f -> f.reference() == Reference.FILE && !f.ids().isEmpty())) {
            same(auth);
            for (var file : files.forDocument("EQUIPMENT", parent))
                attachments.put(file.id(), file.originalName());
        }
        for (var field : fields) {
            same(auth);
            List<String> visible;
            if (field.reference() == null) visible = field.values();
            else if (field.reference() == Reference.FILE) {
                visible =
                        field.ids().stream()
                                .map(attachments::get)
                                .filter(Objects::nonNull)
                                .toList();
            } else {
                visible = new ArrayList<>();
                for (var id : field.ids()) {
                    var name = name(auth, actor, field.reference(), id);
                    if (name != null) visible.add(name);
                }
            }
            result.add(
                    new EquipmentParameterRow(
                            field.groupName(), field.name(), field.unit(), visible));
        }
        same(auth);
        return List.copyOf(result);
    }

    private String name(Authentication auth, UUID actor, Reference type, UUID id) {
        return switch (type) {
            case REF_EQUIPMENT -> {
                if (!visible(auth, actor, id, "asset:equipment:view", "EQUIPMENT")) yield null;
                var row = equipment.get(id);
                yield id.equals(row.id()) ? row.name() : null;
            }
            case REF_LOCATION -> {
                if (!visible(auth, actor, id, "asset:location:view", "ASSET_LOCATION")) yield null;
                var row = locations.get(id);
                yield id.equals(row.id()) ? row.name() : null;
            }
            case REF_ORG -> {
                if (!visible(auth, actor, id, "sys:org:view", "ORG_UNIT")) yield null;
                var row = org.unit(id);
                yield id.equals(row.id()) ? row.name() : null;
            }
            case REF_PERSON -> {
                if (!visible(auth, actor, id, "sys:person:view", "ORG_PERSON")) yield null;
                var row = org.person(id);
                yield id.equals(row.id()) ? row.name() : null;
            }
            case FILE -> throw new IllegalArgumentException("文件必须按本设备归属核验");
        };
    }

    private boolean visible(
            Authentication auth, UUID actor, UUID id, String permission, String type) {
        same(auth);
        if (auth.getAuthorities().stream().noneMatch(a -> permission.equals(a.getAuthority()))
                || !permissions.has(actor, permission)) return false;
        var providers = owners.stream().filter(owner -> type.equals(owner.docType())).toList();
        if (providers.size() != 1 || !access.canRead(type, id)) return false;
        // Q-500 与人员详情的组织过滤均不能由参与者身份替代。
        if ("EQUIPMENT".equals(type) || "ORG_PERSON".equals(type)) {
            var read = scopes.scopeOf(actor, type, false);
            var target = providers.getFirst().scopeOf(id);
            if (read == null
                    || !actor.equals(read.userId())
                    || !type.equals(read.docType())
                    || target.isEmpty()
                    || read.grants().stream()
                            .noneMatch(grant -> grant.includesDocument(target.get()))) return false;
        }
        same(auth);
        return true;
    }
}
