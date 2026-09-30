@org.springframework.modulith.ApplicationModule(
        displayName = "移动同步",
        allowedDependencies = {
            "common",
            "common::api",
            "common::module",
            "common::security",
            "iam::api",
            "config::api",
            "feature::api",
            "file::api",
            "audit::api"
        })
package com.plant.eam.sync;
