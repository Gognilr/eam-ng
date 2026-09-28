package com.plant.eam.common.module;

/** A notification template variable and its permitted delivery sensitivity. */
public record ModuleNotifyVariableDef(String code, NotifyVariableSensitivity sensitivity) {}
