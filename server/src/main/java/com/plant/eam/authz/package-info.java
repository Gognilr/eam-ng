@org.springframework.modulith.ApplicationModule(
        displayName = "权限与数据范围",
        allowedDependencies = {
            "common",
            "common::api",
            "common::module",
            "common::security",
            "audit::api",
            "audit::spi",
            "iam::api",
            "iam::spi",
            "org::api",
            "org::spi",
            "attr::spi"
        })
package com.plant.eam.authz;
