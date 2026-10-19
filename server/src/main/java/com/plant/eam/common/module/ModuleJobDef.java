package com.plant.eam.common.module;

/** Scheduled-job metadata declared by a module. */
public record ModuleJobDef(String code, String schedule, String description, boolean singleton) {}
