@file:Suppress("ktlint:standard:function-naming")

package com.plant.eam.app.device

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import java.io.ByteArrayOutputStream
import java.time.Clock
import java.time.Instant
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

private const val QUARTER_TURN = 90
private const val THREE_QUARTER_TURN = 270

// 06 §9。没有路径、相册或文件队列，页面关闭后丢弃迟到的拍照结果。
@Composable
fun FieldPhotoCapture(
    clock: Clock,
    location: WatermarkLocation,
    person: String,
    document: String,
    documentLabel: String,
    onPhoto: (Instant, ByteArray) -> Unit,
    onFailure: () -> Unit,
) {
    val context = LocalContext.current
    val view = remember(context) { PreviewView(context) }
    val capture =
        remember {
            val edge = PHOTO_WATERMARK_MAX_LONG_EDGE_PIXELS
            val resolution = ResolutionStrategy(Size(edge, edge * 3 / 4), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)
            ImageCapture.Builder().setResolutionSelector(ResolutionSelector.Builder().setResolutionStrategy(resolution).build()).build()
        }
    val main = ContextCompat.getMainExecutor(context)
    val worker = remember { Executors.newSingleThreadExecutor() }
    val closed = remember { AtomicBoolean() }
    var ready by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    DisposableEffect(view) {
        val preview = Preview.Builder().build().also { it.surfaceProvider = view.surfaceProvider }
        var camera: ProcessCameraProvider? = null
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener(
            {
                if (!closed.get()) {
                    try {
                        camera = future.get()
                        camera?.bindToLifecycle(context as LifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, capture)
                        ready = true
                    } catch (_: Exception) {
                        onFailure()
                    }
                }
            },
            main,
        )
        onDispose {
            closed.set(true)
            camera?.unbind(preview, capture)
            worker.shutdown()
        }
    }
    Box(Modifier.fillMaxSize()) {
        AndroidView(factory = { view }, modifier = Modifier.fillMaxSize())
        Button(
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(56.dp),
            enabled = ready && !busy,
            onClick = {
                if (busy) return@Button
                busy = true
                try {
                    val plan = PhotoWatermarkPlanner.plan(clock.instant(), location, person, document)
                    capture.targetRotation = view.display.rotation
                    capture.takePicture(
                        main,
                        object : ImageCapture.OnImageCapturedCallback() {
                            override fun onCaptureSuccess(image: ImageProxy) {
                                if (closed.get()) return image.close()
                                worker.execute {
                                    val bytes = runCatching { render(image, plan, documentLabel) }.getOrNull()
                                    main.execute {
                                        if (!closed.get()) {
                                            if (bytes == null) onFailure() else onPhoto(plan.capturedAt, bytes)
                                        }
                                    }
                                }
                            }

                            override fun onError(exception: ImageCaptureException) {
                                if (!closed.get()) onFailure()
                            }
                        },
                    )
                } catch (_: Exception) {
                    onFailure()
                }
            },
        ) { Text(if (busy) "正在处理照片" else "拍照") }
    }
}

private fun render(
    image: ImageProxy,
    plan: PhotoWatermarkPlan,
    documentLabel: String,
): ByteArray {
    val rotation = image.imageInfo.rotationDegrees
    val source = image.use { it.toBitmap() }
    val scale = minOf(1f, plan.maximumLongEdgePixels.toFloat() / maxOf(source.width, source.height))
    val width = (source.width * scale).toInt()
    val height = (source.height * scale).toInt()
    val portrait = rotation == QUARTER_TURN || rotation == THREE_QUARTER_TURN
    val output =
        Bitmap.createBitmap(if (portrait) height else width, if (portrait) width else height, Bitmap.Config.ARGB_8888)
    try {
        val matrix =
            Matrix().apply {
                postTranslate(-source.width / 2f, -source.height / 2f)
                postScale(scale, scale)
                postRotate(rotation.toFloat())
                postTranslate(output.width / 2f, output.height / 2f)
            }
        val canvas = Canvas(output)
        canvas.drawBitmap(source, matrix, Paint(Paint.FILTER_BITMAP_FLAG))
        val location =
            when (val sourceLocation = plan.location) {
                is WatermarkLocation.Qr -> listOf("位置 ${sourceLocation.value.removePrefix("EAM1:LOC:")}")
                is WatermarkLocation.Inspection -> listOf("巡检点 ${sourceLocation.point}", "设备 ${sourceLocation.equipment}")
                is WatermarkLocation.Gate -> listOf("岗亭 " + sourceLocation.point, "物资单 " + sourceLocation.document)
                is WatermarkLocation.Training -> listOf("核身终端 ${sourceLocation.terminal}")
                is WatermarkLocation.Nfc -> error("巡检照片请使用任务点名称")
            }
        val lines = listOf(plan.capturedAt.toString(), plan.person) + location + "$documentLabel ${plan.documentNumber}"
        val size = output.width / 32f
        val step = size * 1.3f
        val top = output.height - step * lines.size - size / 2
        canvas.drawRect(0f, top, output.width.toFloat(), output.height.toFloat(), Paint().apply { color = Color.argb(165, 0, 0, 0) })
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        lines.forEachIndexed { index, text ->
            paint.textSize = size
            paint.textSize *= minOf(1f, (output.width - size) / paint.measureText(text))
            canvas.drawText(text, size / 2, top + step * (index + 1), paint)
        }
        return ByteArrayOutputStream().use {
            check(output.compress(Bitmap.CompressFormat.JPEG, plan.jpegQuality, it))
            it.toByteArray()
        }
    } finally {
        source.recycle()
        output.recycle()
    }
}
