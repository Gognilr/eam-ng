package com.plant.eam.common.module;

/** Optional switchable subfeature declared by its owning module. */
public record ModuleFeatureDef(String code, String name, String degradationNote) {}
