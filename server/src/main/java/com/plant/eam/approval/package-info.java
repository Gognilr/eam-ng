@org.springframework.modulith.ApplicationModule(
        displayName = "审批",
        allowedDependencies = {
            "common",
            "common::web",
            "lifecycle::api",
            "rule::api",
            "authz::api",
            "org::api",
            "iam::api",
            "audit::api",
            "notify::api"
        })
package com.plant.eam.approval;
