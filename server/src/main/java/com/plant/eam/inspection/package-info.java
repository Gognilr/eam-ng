@org.springframework.modulith.ApplicationModule(
        displayName = "巡检与异常",
        allowedDependencies = {
            "common",
            "common::api",
            "common::imports",
            "common::module",
            "common::security",
            "iam::api",
            "authz::api",
            "asset::api",
            "asset::spi",
            "file::api",
            "file::spi",
            "notify::api",
            "maint::api",
            "maint::spi",
            "lifecycle::api",
            "lifecycle::spi",
            "rule::api",
            "audit::api",
            "org::api",
            "schedule::api",
            "config::api"
        })
package com.plant.eam.inspection;
