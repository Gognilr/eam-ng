@org.springframework.modulith.ApplicationModule(
        displayName = com.plant.eam.maint.MaintModuleDescriptor.DISPLAY_NAME,
        allowedDependencies = {
            "common",
            "common::module",
            "common::security",
            "common::api",
            "org::api",
            "iam::api",
            "contractor::api",
            "lifecycle::spi",
            "authz::api",
            "config::api",
            "asset::api",
            "asset::spi",
            "spare::api",
            "search::api",
            "search::spi",
            "notify::api",
            "approval::api",
            "audit::api",
            "audit::spi",
            "file::api",
            "file::spi",
            "rule::api",
            "lifecycle::api"
        })
package com.plant.eam.maint;
