package com.plant.eam.file.api;

public record FileVolumeCommand(
        String code,
        String name,
        String rootPath,
        String kind,
        String status,
        Long capacityBytes,
        Integer warnPercent,
        String description) {}
