@org.springframework.modulith.ApplicationModule(
        displayName = "组织与人员",
        allowedDependencies = {
            "common",
            "common::api",
            "common::security",
            "common::imports",
            "common::module",
            "config::api",
            "audit::api",
            "audit::spi"
        })
package com.plant.eam.org;
