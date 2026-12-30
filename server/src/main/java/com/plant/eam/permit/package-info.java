@org.springframework.modulith.ApplicationModule(
        displayName = "作业许可",
        allowedDependencies = {
            "common", "common::api", "common::security", "common::module", "feature::api",
                    "feature::spi",
            "asset::api", "maint::api", "maint::spi", "contractor::api", "specialty::api",
                    "specialty::spi",
            "authz::api", "iam::api", "org::api", "config::api", "audit::api", "audit::spi",
            "file::spi", "file::api", "notify::api", "schedule::api", "print::spi"
        })
package com.plant.eam.permit;
