package com.plant.eam.app.device

enum class ScannerLifecycleState { FOREGROUND, BACKGROUND }

object NfcForegroundGate {
    fun canRead(state: ScannerLifecycleState): Boolean = state == ScannerLifecycleState.FOREGROUND
}
