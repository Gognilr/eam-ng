@org.springframework.modulith.ApplicationModule(
        displayName = "通知",
        allowedDependencies = {
            "common",
            "common::api",
            "org::api",
            "iam::api",
            "authz::api",
            "config::api"
        })
package com.plant.eam.notify;
