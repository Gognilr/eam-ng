@org.springframework.modulith.ApplicationModule(
        displayName = "全文检索",
        allowedDependencies = {
            "common",
            "common::api",
            "common::module",
            "common::security",
            "lifecycle::api",
            "authz::api",
            "file::api",
            "config::api",
            "audit::api"
        })
package com.plant.eam.search;
