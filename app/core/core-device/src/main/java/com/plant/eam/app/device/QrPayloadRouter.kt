package com.plant.eam.app.device

sealed interface QrRoute {
    data class UserCredential(
        val payload: String,
    ) : QrRoute

    data class Enrollment(
        val payload: String,
    ) : QrRoute

    data class Equipment(
        val code: String,
    ) : QrRoute

    data class Location(
        val code: String,
    ) : QrRoute

    data class Admission(
        val token: String,
    ) : QrRoute

    data class Permit(
        val token: String,
    ) : QrRoute

    data class MaterialPass(
        val token: String,
    ) : QrRoute
}

object QrPayloadRouter {
    fun route(payload: String): QrRoute {
        require(payload == payload.trim()) { "二维码载荷不得包含首尾空白" }
        return when {
            payload.startsWith("EAM1:USR:") && payload.matches(Regex("EAM1:USR:[0-9a-f]{32}")) -> QrRoute.UserCredential(payload)

            payload.startsWith("EAM1:ENROLL:") && payload.length > "EAM1:ENROLL:".length -> QrRoute.Enrollment(payload)

            payload.startsWith(
                "EAM1:EQ:",
            ) && payload.removePrefix("EAM1:EQ:").isNotBlank() -> QrRoute.Equipment(payload.removePrefix("EAM1:EQ:"))

            payload.startsWith(
                "EAM1:LOC:",
            ) && payload.removePrefix("EAM1:LOC:").isNotBlank() -> QrRoute.Location(payload.removePrefix("EAM1:LOC:"))

            payload.startsWith(
                "EAM1:PASS:",
            ) && payload.removePrefix("EAM1:PASS:").isNotBlank() -> QrRoute.Admission(payload.removePrefix("EAM1:PASS:"))

            payload.startsWith(
                "EAM1:PMT:",
            ) && payload.removePrefix("EAM1:PMT:").isNotBlank() -> QrRoute.Permit(payload.removePrefix("EAM1:PMT:"))

            payload.startsWith(
                "EAM1:MP:",
            ) && payload.removePrefix("EAM1:MP:").isNotBlank() -> QrRoute.MaterialPass(payload.removePrefix("EAM1:MP:"))

            else -> throw IllegalArgumentException("二维码类型不受支持")
        }
    }
}
