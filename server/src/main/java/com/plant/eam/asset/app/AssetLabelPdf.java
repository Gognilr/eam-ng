package com.plant.eam.asset.app;

import com.plant.eam.asset.api.EquipmentRef;
import com.plant.eam.asset.api.LocationRef;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.print.api.LabelPdfRenderer;
import com.plant.eam.print.api.LabelPdfRenderer.Label;
import com.plant.eam.print.api.LabelPdfRenderer.Paper;
import com.plant.eam.print.api.LabelPdfRenderer.Template;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.stereotype.Service;

/** B01 §3.6。仅投影已获准的当前对象，不通过扫码简卡批查数据。 */
@Service
public class AssetLabelPdf {
    private final LabelPdfRenderer renderer;

    public AssetLabelPdf(LabelPdfRenderer renderer) {
        this.renderer = renderer;
    }

    public byte[] equipment(Paper paper, List<EquipmentRef> equipment) {
        checkIds(equipment, EquipmentRef::id);
        return renderer.render(
                Template.EQUIP_LABEL,
                paper,
                equipment.stream()
                        .map(
                                item ->
                                        new Label(
                                                item.equipCode(),
                                                item.name(),
                                                item.locationId() == null ? null : item.tagNo()))
                        .toList());
    }

    public byte[] locations(Paper paper, List<LocationRef> locations) {
        checkIds(locations, LocationRef::id);
        return renderer.render(
                Template.LOC_LABEL,
                paper,
                locations.stream()
                        .map(
                                item -> {
                                    if (("TAG".equals(item.nodeType())
                                                    || "SUB_TAG".equals(item.nodeType()))
                                            && item.tagNo() == null)
                                        throw new BizException(CommonErrors.VALIDATION_FAILED);
                                    return new Label(item.code(), item.name(), item.tagNo());
                                })
                        .toList());
    }

    private static <T> void checkIds(List<T> items, Function<T, UUID> id) {
        if (items == null || items.isEmpty()) throw new BizException(CommonErrors.BAD_REQUEST);
        var ids = new HashSet<UUID>();
        for (T item : items) {
            if (item == null || id.apply(item) == null || !ids.add(id.apply(item)))
                throw new BizException(CommonErrors.BAD_REQUEST);
        }
    }
}
