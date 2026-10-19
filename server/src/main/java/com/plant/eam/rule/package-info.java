@org.springframework.modulith.ApplicationModule(
        displayName = "规则",
        allowedDependencies = {
            "common",
            "common::api",
            "common::module",
            "common::security",
            "org::api",
            "config::api",
            "config::spi",
            "authz::api",
            "audit::api",
            "iam::api"
        })
package com.plant.eam.rule;
