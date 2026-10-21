@org.springframework.modulith.ApplicationModule(
        displayName = "审批",
        allowedDependencies = {
            "common",
            "common::api",
            "common::module",
            "common::security",
            "lifecycle::api",
            "rule::api",
            "authz::api",
            "org::api",
            "iam::api",
            "audit::api",
            "notify::api",
            "config::spi"
        })
package com.plant.eam.approval;
