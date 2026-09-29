package com.plant.eam.common.api;

/** Reports whether a registered module or subfeature is available. */
public interface ModuleStatusApi {

    boolean isEnabled(String moduleCode);
}
