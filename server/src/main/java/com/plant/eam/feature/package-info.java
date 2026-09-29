@org.springframework.modulith.ApplicationModule(
        displayName = "模块管理",
        allowedDependencies = {
            "common",
            "common::api",
            "common::module",
            "common::security",
            "audit::api"
        })
package com.plant.eam.feature;
