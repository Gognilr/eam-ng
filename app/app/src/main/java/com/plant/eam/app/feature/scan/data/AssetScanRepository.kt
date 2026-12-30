package com.plant.eam.app.feature.scan.data

import com.plant.eam.app.device.QrPayloadRouter
import com.plant.eam.app.device.QrRoute
import com.plant.eam.app.generated.api.AssetScanControllerApi
import com.plant.eam.app.generated.model.AssetScanView
import com.plant.eam.app.network.MobileHttpResponseException

internal fun assetRoute(raw: String): QrRoute? =
    when (val route = runCatching { QrPayloadRouter.route(raw) }.getOrNull()) {
        is QrRoute.Equipment -> route.takeIf { it.code.matches(Regex("EQ[0-9]{7}")) }
        is QrRoute.Location -> route.takeIf { it.code.matches(Regex("[A-Za-z0-9._-]{1,20}")) }
        else -> null
    }

internal class AssetScanRepository(
    private val client: suspend () -> AssetScanControllerApi,
) {
    class Result(
        val byLocation: Boolean,
        val view: AssetScanView,
    )

    // B01 §3.6：通用路由只区分前缀。完整校验通过前不创建客户端，也不改写原串。
    suspend fun query(raw: String): Result? {
        val route = assetRoute(raw) ?: return null
        val byLocation = route is QrRoute.Location
        val response = client().assetScanMobile(raw)
        if (!response.isSuccessful) {
            throw MobileHttpResponseException.fromResponse(response.code(), "扫码查询", response.errorBody())
        }
        val view = checkNotNull(response.body())
        check(
            when (route) {
                is QrRoute.Equipment -> {
                    view.equipCode == route.code && view.installation != AssetScanView.Installation.VACANT
                }

                is QrRoute.Location -> {
                    view.locationCode == route.code &&
                        view.installation in setOf(AssetScanView.Installation.INSTALLED, AssetScanView.Installation.VACANT)
                }

                else -> {
                    false
                }
            },
        )
        return Result(byLocation, view)
    }
}
