@org.springframework.modulith.ApplicationModule(
        displayName = com.plant.eam.maint.MaintModuleDescriptor.DISPLAY_NAME,
        allowedDependencies = {
            "common",
            "common::module",
            "common::security",
            "common::api",
            "org::api",
            "authz::api",
            "config::api",
            "asset::api",
            "asset::spi",
            "spare::api",
            "notify::api",
            "approval::api",
            "audit::api",
            "file::api",
            "rule::api",
            "lifecycle::api"
        })
package com.plant.eam.maint;
