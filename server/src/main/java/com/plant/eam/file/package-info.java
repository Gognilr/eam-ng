@org.springframework.modulith.ApplicationModule(
        displayName = "文件",
        allowedDependencies = {
            "common",
            "common::api",
            "common::security",
            "common::module",
            "lifecycle::api",
            "authz::api",
            "audit::api",
            "audit::spi",
            "config::api",
            "config::spi",
            "iam::api",
            "org::spi"
        })
package com.plant.eam.file;
