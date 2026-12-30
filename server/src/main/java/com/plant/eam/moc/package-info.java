@org.springframework.modulith.ApplicationModule(
        displayName = "变更管理",
        allowedDependencies = {
            "common",
            "common::api",
            "common::module",
            "common::security",
            "asset::api",
            "authz::api",
            "org::api",
            "iam::api",
            "config::api",
            "rule::api",
            "approval::api",
            "lifecycle::api",
            "audit::api",
            "notify::api",
            "asset::spi",
            "lifecycle::spi",
            "audit::spi"
        })
package com.plant.eam.moc;
