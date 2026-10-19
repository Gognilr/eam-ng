package com.plant.eam.common.module;

/** Extension provider metadata declared by the providing module. */
public record ModuleExtensionDef(Class<?> extensionPointType, Class<?> implementationType) {}
