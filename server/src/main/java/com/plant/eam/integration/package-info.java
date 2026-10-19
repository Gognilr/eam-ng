@org.springframework.modulith.ApplicationModule(
        displayName = "集成框架",
        allowedDependencies = {
            "common",
            "common::api",
            "common::module",
            "common::security",
            "audit::api",
            "config::api",
            "feature::api"
        })
package com.plant.eam.integration;
