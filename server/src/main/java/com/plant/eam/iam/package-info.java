@org.springframework.modulith.ApplicationModule(
        displayName = "身份与账号",
        allowedDependencies = {
            "common",
            "common::api",
            "common::module",
            "common::security",
            "org::api",
            "config::api",
            "audit::api",
            "audit::spi"
        })
package com.plant.eam.iam;
