@org.springframework.modulith.ApplicationModule(
        displayName = "导入中心", // hardcode-ok: P3 4 功能名称，不是组织名称
        allowedDependencies = {
            "common",
            "common::api",
            "common::module",
            "common::imports",
            "common::security",
            "file::api",
            "file::spi",
            "config::api",
            "authz::api",
            "audit::api",
            "feature::api",
            "attr::api"
        })
package com.plant.eam.imports;
