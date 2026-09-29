package com.plant.eam.file.api;

import java.util.List;

public record FileArchiveJobCommand(
        int year, List<String> categories, String targetVolumeCode, boolean deleteOnline) {}
