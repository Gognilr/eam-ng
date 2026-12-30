@org.springframework.modulith.ApplicationModule(
        displayName = "报表",
        allowedDependencies = {
            "common",
            "common::module",
            "feature::api",
            "common::api",
            "common::security",
            "common::imports",
            "iam::api",
            "authz::api",
            "org::api",
            "audit::api",
            "config::api",
            "approval::api",
            "rule::api",
            "print::api",
            "print::spi",
            "notify::api"
        })
package com.plant.eam.report;
