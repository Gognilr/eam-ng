@org.springframework.modulith.ApplicationModule(
        displayName = "通知",
        allowedDependencies = {
            "common",
            "common::api",
            "common::module",
            "common::security",
            "org::api",
            "iam::api",
            "authz::api",
            "config::api",
            "integration::api",
            "integration::spi",
            "feature::api",
            "rule::api",
            "lifecycle::api",
            "lifecycle::spi",
            "schedule::api",
            "audit::api"
        })
package com.plant.eam.notify;
