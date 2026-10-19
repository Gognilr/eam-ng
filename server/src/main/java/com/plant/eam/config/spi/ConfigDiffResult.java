package com.plant.eam.config.spi;

import java.util.List;

public record ConfigDiffResult(String section, List<ConfigDiffEntry> entries) {
    public ConfigDiffResult {
        entries = List.copyOf(entries);
    }
}
