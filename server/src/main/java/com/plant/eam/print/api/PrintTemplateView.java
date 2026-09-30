package com.plant.eam.print.api;

import java.util.*;

public record PrintTemplateView(
        UUID id,
        String code,
        String name,
        String docType,
        String paper,
        String orientation,
        UUID currentVersionId,
        int version,
        boolean enabled,
        List<PrintVersionView> versions,
        List<String> availableActions) {}
