package com.plant.eam.app.device

import java.time.Instant

internal const val PHOTO_WATERMARK_MAX_LONG_EDGE_PIXELS = 1920 // hardcode-ok: 06 第 17 节规定的照片长边上限
internal const val PHOTO_WATERMARK_JPEG_QUALITY = 85 // hardcode-ok: 06 第 17 节规定的 JPEG 质量

sealed interface WatermarkLocation {
    data class Qr(
        val value: String,
    ) : WatermarkLocation {
        init {
            require(value.matches(Regex("EAM1:LOC:[A-Za-z0-9._-]{1,64}"))) { "水印位置必须来自位置二维码" }
        }
    }

    // 只取任务原件中本点和设备的可见标识，不能把 NFC 原值印在现场照片上。
    data class Inspection(
        val point: String,
        val equipment: String,
    ) : WatermarkLocation {
        init {
            require(point.isNotBlank() && equipment.isNotBlank())
        }
    }

    data class Gate(
        val point: String,
        val document: String,
    ) : WatermarkLocation {
        init {
            require(point.isNotBlank() && document.isNotBlank())
        }
    }

    data class Training(
        val terminal: String,
    ) : WatermarkLocation {
        init {
            require(terminal.isNotBlank())
        }
    }

    data class Nfc(
        val uid: String,
    ) : WatermarkLocation {
        init {
            require(uid.matches(Regex("[0-9A-F]+"))) { "NFC 位置 UID 必须为大写十六进制" }
        }
    }
}

data class PhotoWatermarkPlan(
    val capturedAt: Instant,
    val location: WatermarkLocation,
    val person: String,
    val documentNumber: String,
    val maximumLongEdgePixels: Int = PHOTO_WATERMARK_MAX_LONG_EDGE_PIXELS,
    val jpegQuality: Int = PHOTO_WATERMARK_JPEG_QUALITY,
    val usesGps: Boolean = false,
)

object PhotoWatermarkPlanner {
    fun plan(
        at: Instant,
        location: WatermarkLocation,
        person: String,
        documentNumber: String,
    ): PhotoWatermarkPlan {
        require(person.isNotBlank() && documentNumber.isNotBlank()) { "水印人员和单据编号不能为空" }
        return PhotoWatermarkPlan(at, location, person, documentNumber)
    }
}
