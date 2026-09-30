@org.springframework.modulith.ApplicationModule(
        displayName = "打印",
        allowedDependencies = {
            "common",
            "common::api",
            "common::module",
            "common::security",
            "file::api",
            "file::spi",
            "lifecycle::api",
            "config::api",
            "authz::api",
            "audit::api"
        })
package com.plant.eam.print;
