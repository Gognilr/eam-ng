package com.plant.eam.org.app;

import java.util.List;
import java.util.UUID;

public record OrgUnitView(
        UUID id,
        UUID parentId,
        String path,
        int depth,
        String code,
        String name,
        String shortName,
        String typeCode,
        UUID supervisorPostId,
        int sort,
        String status,
        String remark,
        long version,
        List<String> tagCodes) {

    public OrgUnitView {
        tagCodes = List.copyOf(tagCodes);
    }
}
