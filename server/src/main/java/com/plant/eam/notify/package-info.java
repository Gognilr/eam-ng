@org.springframework.modulith.ApplicationModule(
        displayName = "通知",
        allowedDependencies = {
            "common",
            "common::api",
            "common::module",
            "org::api",
            "iam::api",
            "authz::api",
            "config::api",
            "integration::api",
            "feature::api"
        })
package com.plant.eam.notify;
