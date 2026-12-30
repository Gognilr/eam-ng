@org.springframework.modulith.ApplicationModule(
        displayName = "数据上报",
        allowedDependencies = {
            "common",
            "common::module",
            "common::security",
            "common::api",
            "iam::api",
            "authz::api",
            "audit::api",
            "config::api",
            "org::api",
            "feature::api",
            "feature::spi",
            "hazard::api",
            "report::api"
        })
package com.plant.eam.submission;
