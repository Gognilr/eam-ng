@org.springframework.modulith.ApplicationModule(
        displayName = "备件与机旁物料",
        allowedDependencies = {
            "common",
            "common::api",
            "common::security",
            "common::module",
            "authz::api",
            "org::api"
        })
package com.plant.eam.spare;
