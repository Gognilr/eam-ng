package com.plant.eam.asset.app;

import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.config.api.*;
import java.util.*;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/** Q-539/544：设备元数据字典校验，配置归属仍通过config API。 */
@Component
final class EquipmentMetadataValidator {
    private final DictionaryApi dictionary;

    EquipmentMetadataValidator(DictionaryApi dictionary) {
        this.dictionary = dictionary;
    }

    void validate(JsonNode before, JsonNode after) {
        if (changed(before, after, "asset_category_code")
                && text(after, "asset_category_code") != null)
            item("ASSET_CATEGORY", text(after, "asset_category_code"));
        boolean kind = changed(before, after, "se_kind_code"),
                catalog = changed(before, after, "se_catalog_code");
        boolean newlySpecial =
                !before.path("special_equipment").asBoolean()
                        && after.path("special_equipment").asBoolean();
        if (kind || newlySpecial) {
            String code = text(after, "se_kind_code");
            if (code == null) {
                if (after.path("special_equipment").asBoolean()) throw badRequest();
            } else if (item("SE_CATALOG", code).parentCode() != null) throw badRequest();
        }
        if ((catalog || kind || newlySpecial) && text(after, "se_catalog_code") != null) {
            String code = text(after, "se_catalog_code");
            var selected = item("SE_CATALOG", code);
            if (selected.parentCode() == null) throw badRequest();
            var seen = new HashSet<String>();
            while (selected.parentCode() != null) {
                if (!seen.add(selected.code())) throw badRequest();
                selected = item("SE_CATALOG", selected.parentCode());
            }
            if (!Objects.equals(selected.code(), text(after, "se_kind_code"))) throw badRequest();
            var catalogs =
                    dictionary.all().stream().filter(t -> "SE_CATALOG".equals(t.code())).toList();
            if (catalogs.size() != 1) throw denied();
            if (catalogs.getFirst().items().stream().anyMatch(i -> code.equals(i.parentCode())))
                throw badRequest();
        }
    }

    private DictionaryItemView item(String type, String code) {
        if (code == null || code.isBlank()) throw badRequest();
        var item = dictionary.requireEnabledForReference(type, code);
        if (item == null || !code.equals(item.code()) || !item.enabled()) throw denied();
        return item;
    }

    private static boolean changed(JsonNode a, JsonNode b, String field) {
        return !Objects.equals(a.get(field), b.get(field));
    }

    private static String text(JsonNode n, String key) {
        return n.path(key).isNull() || n.path(key).isMissingNode() ? null : n.path(key).asText();
    }

    private static BizException badRequest() {
        return new BizException(CommonErrors.BAD_REQUEST);
    }

    private static BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }
}
