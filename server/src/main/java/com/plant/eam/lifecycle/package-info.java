@org.springframework.modulith.ApplicationModule(
        displayName = "单据生命周期",
        allowedDependencies = {
            "common",
            "common::api",
            "common::module",
            "rule::api",
            "authz::api",
            "audit::api",
            "iam::api"
        })
package com.plant.eam.lifecycle;
