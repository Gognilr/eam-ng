@file:Suppress("UNUSED_PARAMETER", "ktlint:standard:function-naming")

package com.plant.eam.app

import androidx.compose.runtime.Composable
import com.plant.eam.app.database.EamDatabase
import com.plant.eam.app.security.TerminalRegistration
import java.time.Clock
import java.util.UUID

internal fun exampleAvailable(registration: TerminalRegistration?) = false

internal fun exampleWindow(
    registration: TerminalRegistration,
    user: UUID,
    database: EamDatabase,
    clock: Clock,
    current: () -> Boolean,
): ScopedWindow? = null

@Composable
internal fun OfflineExampleScreen(
    app: EamApplication,
    onBack: () -> Unit,
) = Unit
