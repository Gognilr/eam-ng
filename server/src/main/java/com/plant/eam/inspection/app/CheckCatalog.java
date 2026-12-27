package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.api.InspectionModel.*;
import static com.plant.eam.inspection.app.InspectionAccess.*;

import com.plant.eam.common.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.inspection.domain.CheckRules;

import org.springframework.stereotype.*;

import java.time.*;
import java.util.*;

@Component
class CheckCatalog {
    private final DictionaryApi dictionaries;

    CheckCatalog(DictionaryApi dictionaries) {
        this.dictionaries = dictionaries;
    }

    private Severity level(DictionaryItemView value) {
        var configured = value.extra().get("defaultLevel");
        if (configured == null) return null;
        try {
            return Severity.valueOf(configured.toString());
        } catch (IllegalArgumentException e) {
            throw CheckRules.invalid();
        }
    }

    private List<InspectionOption> choices(List<DictionaryTypeView> all, String type) {
        return all.stream()
                .filter(t -> type.equals(t.code()))
                .flatMap(t -> t.items().stream())
                .filter(DictionaryItemView::enabled)
                .map(
                        v ->
                                new InspectionOption(
                                        v.code(),
                                        v.name(),
                                        "INSP_PHENOMENON".equals(type) ? level(v) : null))
                .toList();
    }

    CheckOptions options() {
        var all = dictionaries.all();
        return new CheckOptions(
                choices(all, "INSP_METHOD"), choices(all, "UNIT"), choices(all, "INSP_PHENOMENON"));
    }

    private DictionaryItemView ref(String type, String code, boolean lock) {
        return lock
                ? dictionaries.requireEnabledForReference(type, code)
                : dictionaries.item(type, code).orElseThrow(CheckRules::invalid);
    }

    List<Long> validate(CheckDefinition item, boolean lock) {
        CheckRules.validate(item);
        if (!item.enabled()) return List.of();
        var versions = new ArrayList<Long>();
        if (item.unitCode() != null) versions.add(ref("UNIT", item.unitCode(), lock).syncSeq());
        if (item.methodCode() != null)
            versions.add(ref("INSP_METHOD", item.methodCode(), lock).syncSeq());
        for (var phenomenon : item.phenomena()) {
            var v = ref("INSP_PHENOMENON", phenomenon.code(), lock);
            if (phenomenon.level() == null && level(v) == null) throw CheckRules.invalid();
            versions.add(v.syncSeq());
        }
        return List.copyOf(versions);
    }
}
