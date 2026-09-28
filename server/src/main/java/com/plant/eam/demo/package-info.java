@org.springframework.modulith.ApplicationModule(
        displayName = "行走骨架示例",
        allowedDependencies = {
            "common",
            "common::api",
            "common::security",
            "iam::api",
            "org::api",
            "authz::api",
            "rule::api",
            "lifecycle::api",
            "approval::api",
            "file::api",
            "notify::api",
            "audit::api"
        })
package com.plant.eam.demo;
