@org.springframework.modulith.ApplicationModule(
        displayName = "运维控制台",
        allowedDependencies = {
            "common",
            "common::api",
            "common::module",
            "common::security",
            "config::api",
            "authz::api",
            "audit::api",
            "notify::api",
            "file::api",
            "file::spi",
            "schedule::api",
            "integration::api",
            "feature::api",
            "iam::api",
            "org::api",
            "print::api",
            "search::api",
            "imports::api"
        })
package com.plant.eam.ops;
