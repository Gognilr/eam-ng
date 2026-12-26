package com.plant.eam.asset.app;

import com.plant.eam.asset.api.EquipmentApi;
import com.plant.eam.asset.api.LocationApi;
import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.iam.api.CurrentUserApi;
import com.plant.eam.print.api.LabelFields;
import com.plant.eam.print.api.LabelPdfRenderer.Label;
import com.plant.eam.print.api.LabelPdfRenderer.Template;
import com.plant.eam.print.spi.LabelDataProvider;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** B01 §3.6、Q-674。通用打印、异步线程和私有文件均走原对象的按编号读取。 */
@Configuration(proxyBeanMethods = false)
class AssetLabelProviders {
    private final CurrentUserApi users;
    private final PermissionApi permissions;
    private final ObjectMapper mapper;
    private final LabelFields fields;

    AssetLabelProviders(
            CurrentUserApi users,
            PermissionApi permissions,
            ObjectMapper mapper,
            LabelFields fields) {
        this.users = users;
        this.permissions = permissions;
        this.mapper = mapper;
        this.fields = fields;
    }

    @Bean
    LabelDataProvider equipmentLabels(EquipmentApi equipment) {
        return provider(
                "EQUIPMENT",
                Template.EQUIP_LABEL,
                "asset:equipment:view",
                id -> AssetLabelPdf.label(equipment.get(id)));
    }

    @Bean
    LabelDataProvider locationLabels(LocationApi locations) {
        return provider(
                "ASSET_LOCATION",
                Template.LOC_LABEL,
                "asset:location:view",
                id -> AssetLabelPdf.label(locations.get(id)));
    }

    private LabelDataProvider provider(
            String type, Template template, String view, Function<UUID, Label> read) {
        return new LabelDataProvider() {
            public String docType() {
                return type;
            }

            public Template template() {
                return template;
            }

            public void requirePermission(UUID actor) {
                var current = permissions.authorities(actor);
                if (!current.contains("asset:label:print")
                        || !current.contains(view)
                        || !actor.equals(users.current().id()))
                    throw new BizException(CommonErrors.ACCESS_DENIED);
            }

            public JsonNode model(UUID id) {
                UUID actor = users.current().id();
                requirePermission(actor);
                var model = fields.model(template, read.apply(id));
                requirePermission(actor);
                return mapper.valueToTree(model);
            }
        };
    }
}
