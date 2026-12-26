package com.plant.eam.app

import com.plant.eam.app.sync.MobilePullRequest
import com.plant.eam.app.sync.MobilePullResponse
import com.plant.eam.app.sync.MobileSyncGateway

// 默认 pull 包含终端支持的全部数据集。人员选项不得读取或写入共用游标。
internal const val APPROVERS = "demo.approver"

internal fun interface ScopedWindow {
    fun pull(
        gateway: MobileSyncGateway,
        request: MobilePullRequest,
    ): MobilePullResponse
}

internal class ScopedPullGateway(
    private val gateway: MobileSyncGateway,
    private val window: ScopedWindow?,
) : MobileSyncGateway by gateway {
    override fun pull(request: MobilePullRequest): MobilePullResponse {
        val clean = request.copy(windowed = request.windowed - APPROVERS, incremental = request.incremental - APPROVERS)
        val response = if (window != null && request.datasets == null) window.pull(gateway, clean) else gateway.pull(clean)
        return response.copy(datasets = response.datasets.filterNot { it.code == APPROVERS })
    }
}
