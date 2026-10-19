package com.plant.eam.asset.api;

import com.plant.eam.lifecycle.api.ActionInfo;
import java.util.List;
import java.util.UUID;

public record ClassificationRef(
        UUID id,
        UUID parentId,
        String path,
        int level,
        String code,
        String name,
        String domainCode,
        String specialtyCode,
        String tagPrefix,
        String forceCriticality,
        String defaultSeKind,
        int sort,
        boolean enabled,
        int version,
        List<ActionInfo> availableActions) {
    public ClassificationRef {
        availableActions = List.copyOf(availableActions);
    }

    public ClassificationRef withActions(List<ActionInfo> actions) {
        return new ClassificationRef(
                id,
                parentId,
                path,
                level,
                code,
                name,
                domainCode,
                specialtyCode,
                tagPrefix,
                forceCriticality,
                defaultSeKind,
                sort,
                enabled,
                version,
                actions);
    }
}
