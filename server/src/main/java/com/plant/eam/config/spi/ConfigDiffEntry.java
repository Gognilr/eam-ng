package com.plant.eam.config.spi;

public record ConfigDiffEntry(String code, String name, ConfigChangeType changeType) {}
