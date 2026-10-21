@org.springframework.modulith.ApplicationModule(
        displayName = "资产与主数据",
        allowedDependencies = {
            "common",
            "common::api",
            "common::security",
            "common::module",
            "org::spi",
            "iam::api",
            "org::api",
            "authz::api",
            "audit::api",
            "audit::spi",
            "attr::api",
            "attr::spi",
            "file::api",
            "file::spi",
            "config::api",
            "config::spi",
            "lifecycle::api"
        })
package com.plant.eam.asset;
