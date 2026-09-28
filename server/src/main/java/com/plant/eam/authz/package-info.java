@org.springframework.modulith.ApplicationModule(
        displayName = "权限与数据范围",
        allowedDependencies = {
            "common",
            "common::api",
            "common::module",
            "common::security",
            "iam::api",
            "org::api"
        })
package com.plant.eam.authz;
