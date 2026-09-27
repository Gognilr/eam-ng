@org.springframework.modulith.ApplicationModule(
        displayName = "文件",
        allowedDependencies = {
            "common",
            "common::web",
            "lifecycle::api",
            "authz::api",
            "audit::api",
            "config::api",
            "iam::api"
        })
package com.plant.eam.file;
