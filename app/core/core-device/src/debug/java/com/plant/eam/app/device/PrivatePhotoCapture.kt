@file:Suppress("ktlint:standard:function-naming")

package com.plant.eam.app.device

import androidx.compose.runtime.Composable
import java.time.Clock
import java.time.Instant

@Composable
fun PrivatePhotoCapture(
    clock: Clock,
    location: WatermarkLocation.Qr,
    person: String,
    document: String,
    onPhoto: (Instant, ByteArray) -> Unit,
    onFailure: () -> Unit,
) {
    FieldPhotoCapture(clock, location, person, document, "草稿", onPhoto, onFailure)
}
