@org.springframework.modulith.ApplicationModule(
        displayName = "知识库",
        allowedDependencies = {
            "common",
            "common::module",
            "common::security",
            "common::api",
            "file::spi",
            "lifecycle::spi",
            "org::api",
            "authz::api",
            "iam::api",
            "file::api",
            "approval::api",
            "rule::api",
            "audit::api",
            "config::api",
            "notify::api",
            "lifecycle::api",
            "search::api",
            "asset::api",
            "search::spi"
        })
package com.plant.eam.knowledge;
