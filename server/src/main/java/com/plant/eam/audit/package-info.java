@org.springframework.modulith.ApplicationModule(
        displayName = "审计",
        allowedDependencies = {
            "common",
            "common::api",
            "common::module",
            "config::spi",
            "attr::spi"
        })
package com.plant.eam.audit;
