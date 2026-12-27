@org.springframework.modulith.ApplicationModule(
        displayName = "外来人员与入厂",
        allowedDependencies = {
            "common",
            "common::api",
            "common::security",
            "common::module",
            "authz::api",
            "org::api"
        })
package com.plant.eam.contractor;
