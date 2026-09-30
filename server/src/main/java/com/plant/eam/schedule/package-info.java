@org.springframework.modulith.ApplicationModule(
        displayName = "周期与定时任务",
        allowedDependencies = {
            "common",
            "common::api",
            "common::module",
            "common::security",
            "audit::api",
            "config::api",
            "feature::api"
        })
package com.plant.eam.schedule;
