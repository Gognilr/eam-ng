@org.springframework.modulith.ApplicationModule(
        displayName = "外来人员与入厂",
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
            "audit::spi",
            "config::api",
            "notify::api",
            "lifecycle::api",
            "knowledge::api",
            "asset::api",
            "integration::api",
            "integration::spi"
        })
package com.plant.eam.contractor;
