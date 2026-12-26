@org.springframework.modulith.ApplicationModule(
        displayName = "资产与主数据",
        allowedDependencies = {
            "common",
            "common::api",
            "common::imports",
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
            "print::api",
            "config::api",
            "config::spi",
            "approval::api",
            "rule::api",
            "lifecycle::api",
            "lifecycle::spi",
            "search::api",
            "search::spi"
        })
package com.plant.eam.asset;
