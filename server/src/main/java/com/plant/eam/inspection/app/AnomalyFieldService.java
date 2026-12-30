package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.api.AnomalyModel.*;
import static com.plant.eam.inspection.app.AnomalyStore.*;
import static com.plant.eam.inspection.app.InspectionAccess.*;

import com.plant.eam.asset.api.LocationApi;
import com.plant.eam.common.PageResult;
import com.plant.eam.file.api.FileApi;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
public class AnomalyFieldService {
    private final InspectionAccess access;
    private final AnomalyAccess visibility;
    private final FieldAccess field;
    private final CheckCatalog catalog;
    private final CheckItemStore items;
    private final LocationApi locations;
    private final FileApi files;
    private final AnomalyQueryService query;

    AnomalyFieldService(
            InspectionAccess access,
            AnomalyAccess visibility,
            FieldAccess field,
            CheckCatalog catalog,
            CheckItemStore items,
            LocationApi locations,
            FileApi files,
            AnomalyQueryService query) {
        this.access = access;
        this.visibility = visibility;
        this.field = field;
        this.catalog = catalog;
        this.items = items;
        this.locations = locations;
        this.files = files;
        this.query = query;
    }

    public AnomalyTarget target(String code, boolean location, boolean mobile) {
        var user = access.require(REPORT);
        if (mobile ? field.verified(null) != user : user.deviceId() != null) throw denied();
        if (code == null || code.isBlank()) throw bad();
        Target t;
        String name;
        List<AnomalyItem> choices;
        if (location) {
            var l = locations.byTag(code.strip()).orElseThrow(InspectionAccess::missing);
            if (l.effectiveOwnerOrgId() == null || !"ACTIVE".equals(l.status())) throw missing();
            t = new Target(null, l.id(), l.unitId(), l.effectiveOwnerOrgId(), null, null);
            name = l.name();
            choices = List.of();
        } else {
            var e = access.equipment.byCode(code.strip()).orElseThrow(InspectionAccess::missing);
            if (e.ownerOrgId() == null) throw missing();
            t =
                    new Target(
                            e.id(),
                            e.locationId(),
                            e.unitId(),
                            e.ownerOrgId(),
                            e.specialtyCode(),
                            e.domainCode());
            name = e.name();
            if (!visibility.target(null, t, true)) throw missing();
            choices =
                    items.local(e.id()).stream()
                            .filter(i -> i.item().enabled())
                            .map(
                                    i ->
                                            new AnomalyItem(
                                                    i.id(),
                                                    i.version(),
                                                    i.item().name(),
                                                    i.item().points()))
                            .toList();
        }
        if (!visibility.target(null, t, true)) throw missing();
        var result =
                new AnomalyTarget(
                        t.equipment(),
                        t.location(),
                        code.strip(),
                        name,
                        choices,
                        catalog.options().phenomena());
        if (access.require(REPORT) != user || mobile && field.verified(null) != user)
            throw denied();
        return result;
    }

    public PageResult<AnomalySummary> list(UUID equipmentId, String status, int page, int size) {
        var actor = field.verified(null);
        var result =
                query.list(
                        null,
                        null,
                        equipmentId,
                        null,
                        null,
                        status,
                        null,
                        null,
                        null,
                        null,
                        page,
                        size);
        if (actor != field.verified(null)) throw denied();
        return result;
    }

    public AnomalyDetail detail(UUID key) {
        var actor = field.verified(null);
        var detail = query.detail(key);
        if (actor != field.verified(null)) throw denied();
        return detail;
    }

    public AnomalyThumbnail photo(UUID key, UUID photo) {
        var actor = field.verified(null);
        var d = query.detail(key);
        if (d.occurrences().stream().noneMatch(o -> o.photoIds().contains(photo))
                && d.history().stream().noneMatch(h -> h.photoIds().contains(photo)))
            throw missing();
        var data = files.content(photo, true);
        if (data.mimeType() == null || !data.mimeType().startsWith("image/")) throw missing();
        if (actor != field.verified(null) || access.require(VIEW) != actor) throw denied();
        return new AnomalyThumbnail(
                data.mimeType(), Base64.getEncoder().encodeToString(data.content()));
    }
}
