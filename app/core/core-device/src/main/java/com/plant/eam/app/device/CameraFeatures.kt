@file:Suppress("ktlint:standard:function-naming")

package com.plant.eam.app.device

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.nfc.NfcAdapter
import android.nfc.Tag
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.util.EnumMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

private const val ROTATION_90_DEGREES = 90 // hardcode-ok: 相机图像方向协议角度
private const val ROTATION_180_DEGREES = 180 // hardcode-ok: 相机图像方向协议角度
private const val ROTATION_270_DEGREES = 270 // hardcode-ok: 相机图像方向协议角度

@Composable
fun CameraQrScanner(
    onPayload: (String) -> Unit,
    onError: (String) -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = context as? LifecycleOwner
    val previewView = remember(context) { PreviewView(context) }
    val emitted = remember { AtomicBoolean(false) }
    var provider by remember { mutableStateOf<ProcessCameraProvider?>(null) }

    Box(Modifier.fillMaxSize()) {
        AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
    }

    DisposableEffect(context, lifecycleOwner, previewView) {
        if (lifecycleOwner == null) {
            onError("相机页面未绑定 Activity 生命周期")
            onDispose { }
        } else if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            onError("相机权限未授予")
            onDispose { }
        } else {
            val executor = Executors.newSingleThreadExecutor()
            val future = ProcessCameraProvider.getInstance(context)
            var disposed = false
            future.addListener(
                {
                    if (!disposed) {
                        try {
                            val cameraProvider = future.get()
                            provider = cameraProvider
                            val preview = Preview.Builder().build().also { it.surfaceProvider = previewView.surfaceProvider }
                            val analysis =
                                ImageAnalysis
                                    .Builder()
                                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                    .build()
                            analysis.setAnalyzer(
                                executor,
                                QrImageAnalyzer { result ->
                                    if (emitted.compareAndSet(false, true)) onPayload(result)
                                },
                            )
                            cameraProvider.unbindAll()
                            cameraProvider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                        } catch (exception: Exception) {
                            onError("无法启动相机扫码")
                        }
                    }
                },
                ContextCompat.getMainExecutor(context),
            )
            onDispose {
                disposed = true
                provider?.unbindAll()
                provider = null
                executor.shutdown()
            }
        }
    }
}

@Composable
fun CameraPhotoCapture(
    plan: () -> PhotoWatermarkPlan,
    onPhotoReady: (File) -> Unit,
    onError: (String) -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = context as? LifecycleOwner
    val previewView = remember(context) { PreviewView(context) }
    var imageCapture by remember { mutableStateOf<ImageCapture?>(null) }
    var cameraProvider by remember { mutableStateOf<ProcessCameraProvider?>(null) }

    AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
    DisposableEffect(context, lifecycleOwner, previewView) {
        if (lifecycleOwner == null ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED
        ) {
            onError("相机权限或 Activity 生命周期不可用")
            onDispose { }
        } else {
            val future = ProcessCameraProvider.getInstance(context)
            var disposed = false
            future.addListener(
                {
                    if (!disposed) {
                        try {
                            val provider = future.get()
                            cameraProvider = provider
                            val preview = Preview.Builder().build().also { it.surfaceProvider = previewView.surfaceProvider }
                            val capture = ImageCapture.Builder().setTargetRotation(previewView.display.rotation).build()
                            provider.unbindAll()
                            provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, capture)
                            imageCapture = capture
                        } catch (exception: Exception) {
                            onError("无法启动相机")
                        }
                    }
                },
                ContextCompat.getMainExecutor(context),
            )
            onDispose {
                disposed = true
                cameraProvider?.unbindAll()
                cameraProvider = null
                imageCapture = null
            }
        }
    }
    Button(
        onClick = {
            val capture = imageCapture ?: return@Button onError("相机尚未就绪")
            val directory = File(context.filesDir, "queued-photos").apply { mkdirs() }
            val source = File.createTempFile("capture-", ".jpg", directory)
            val destination = File.createTempFile("watermarked-", ".jpg", directory)
            val options = ImageCapture.OutputFileOptions.Builder(source).build()
            capture.takePicture(
                options,
                ContextCompat.getMainExecutor(context),
                object : ImageCapture.OnImageSavedCallback {
                    override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                        try {
                            WatermarkedPhotoProcessor.process(source, destination, plan())
                            source.delete()
                            onPhotoReady(destination)
                        } catch (exception: Exception) {
                            source.delete()
                            destination.delete()
                            onError("照片处理失败，未加入文件队列")
                        }
                    }

                    override fun onError(exception: ImageCaptureException) {
                        source.delete()
                        destination.delete()
                        onError("照片拍摄失败")
                    }
                },
            )
        },
    ) { Text("拍照") }
}

class NfcForegroundReader(
    private val activity: Activity,
) : DefaultLifecycleObserver {
    private val adapter: NfcAdapter? = NfcAdapter.getDefaultAdapter(activity)
    private var onUid: ((String) -> Unit)? = null

    fun start(onUid: (String) -> Unit): Boolean {
        if (adapter == null || !adapter.isEnabled) return false
        this.onUid = onUid
        if (activity.lifecycleIsForeground()) enable()
        return true
    }

    fun stop() {
        onUid = null
        disable()
    }

    override fun onResume(owner: LifecycleOwner) {
        if (onUid != null && NfcForegroundGate.canRead(ScannerLifecycleState.FOREGROUND)) enable()
    }

    override fun onPause(owner: LifecycleOwner) = disable()

    override fun onDestroy(owner: LifecycleOwner) = stop()

    private fun enable() {
        adapter?.enableReaderMode(
            activity,
            { tag: Tag ->
                val callback = onUid
                val uid = tag.id?.let(::uppercaseHex)
                if (callback != null && uid != null) {
                    onUid = null
                    activity.runOnUiThread {
                        disable()
                        callback(uid)
                    }
                }
            },
            NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or NfcAdapter.FLAG_READER_NFC_F or NfcAdapter.FLAG_READER_NFC_V,
            null,
        )
    }

    private fun disable() {
        adapter?.disableReaderMode(activity)
    }

    private fun Activity.lifecycleIsForeground(): Boolean =
        (this as? LifecycleOwner)?.lifecycle?.currentState?.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) == true

    private fun uppercaseHex(bytes: ByteArray): String = bytes.joinToString("") { "%02X".format(it) }
}

@Composable
fun NfcScanButton(
    onUid: (String) -> Unit,
    onUnavailable: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val lifecycleOwner = context as? LifecycleOwner
    val reader = remember(activity) { activity?.let(::NfcForegroundReader) }
    DisposableEffect(lifecycleOwner, reader) {
        if (lifecycleOwner != null && reader != null) lifecycleOwner.lifecycle.addObserver(reader)
        onDispose {
            reader?.stop()
            if (lifecycleOwner != null && reader != null) lifecycleOwner.lifecycle.removeObserver(reader)
        }
    }
    Button(onClick = { if (reader?.start(onUid) != true) onUnavailable() }, modifier = modifier) { Text("刷 IC 卡", fontSize = 18.sp) }
}

object WatermarkedPhotoProcessor {
    fun process(
        source: File,
        destination: File,
        plan: PhotoWatermarkPlan,
    ) {
        require(
            plan.maximumLongEdgePixels == PHOTO_WATERMARK_MAX_LONG_EDGE_PIXELS &&
                plan.jpegQuality == PHOTO_WATERMARK_JPEG_QUALITY &&
                !plan.usesGps,
        ) { "水印处理参数必须符合移动端规格" }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(source.absolutePath, bounds)
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "照片内容无效" }
        val sourceLongEdge = maxOf(bounds.outWidth, bounds.outHeight)
        val sampling = (sourceLongEdge / plan.maximumLongEdgePixels).coerceAtLeast(1)
        val decoded =
            BitmapFactory.decodeFile(source.absolutePath, BitmapFactory.Options().apply { inSampleSize = sampling })
                ?: throw IllegalArgumentException("照片无法解码")
        val scale = minOf(1f, plan.maximumLongEdgePixels.toFloat() / maxOf(decoded.width, decoded.height))
        val bitmap =
            if (scale <
                1f
            ) {
                Bitmap.createScaledBitmap(decoded, (decoded.width * scale).toInt(), (decoded.height * scale).toInt(), true)
            } else {
                decoded
            }
        val canvas = Canvas(bitmap)
        val textSize = (bitmap.width * 0.025f).coerceIn(18f, 44f)
        val firstLine = "${plan.capturedAt}  ${plan.person}  ${plan.documentNumber}"
        val locationText =
            when (val location = plan.location) {
                is WatermarkLocation.Qr -> "扫码位置：${location.value}"
                is WatermarkLocation.Gate -> "岗亭 " + location.point + " · " + location.document
                is WatermarkLocation.Training -> "核身终端 ${location.terminal}"
                is WatermarkLocation.Nfc -> "NFC 位置：${location.uid}"
                is WatermarkLocation.Inspection -> "巡检点 ${location.point} · ${location.equipment}"
            }
        val paint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                this.textSize = textSize
            }
        val padding = textSize * 0.7f
        val lineHeight = textSize * 1.4f
        val panelHeight = lineHeight * 2 + padding
        canvas.drawRect(
            0f,
            bitmap.height - panelHeight,
            bitmap.width.toFloat(),
            bitmap.height.toFloat(),
            Paint().apply {
                color =
                    Color.argb(160, 0, 0, 0)
            },
        )
        canvas.drawText(firstLine, padding, bitmap.height - lineHeight - padding * 0.25f, paint)
        canvas.drawText(locationText, padding, bitmap.height - padding * 0.25f, paint)
        val outputWidth = bitmap.width
        val outputHeight = bitmap.height
        FileOutputStream(destination).use { output ->
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, plan.jpegQuality, output)) { "照片编码失败" }
        }
        if (bitmap !== decoded) decoded.recycle()
        bitmap.recycle()
        require(maxOf(outputWidth, outputHeight) <= plan.maximumLongEdgePixels) { "照片尺寸超过上限" }
    }
}

private class QrImageAnalyzer(
    private val onDecoded: (String) -> Unit,
) : ImageAnalysis.Analyzer {
    private val reader =
        MultiFormatReader().apply {
            val hints = EnumMap<DecodeHintType, Any>(DecodeHintType::class.java)
            hints[DecodeHintType.POSSIBLE_FORMATS] = listOf(com.google.zxing.BarcodeFormat.QR_CODE)
            hints[DecodeHintType.TRY_HARDER] = true
            setHints(hints)
        }

    override fun analyze(image: ImageProxy) {
        try {
            val plane = image.planes.firstOrNull() ?: return
            val buffer: ByteBuffer = plane.buffer.duplicate()
            val width = image.width
            val height = image.height
            val luminance = ByteArray(width * height)
            for (y in 0 until height) {
                val rowOffset = y * plane.rowStride
                for (x in 0 until width) luminance[y * width + x] = buffer.get(rowOffset + x * plane.pixelStride)
            }
            val (rotated, rotatedWidth, rotatedHeight) = rotate(luminance, width, height, image.imageInfo.rotationDegrees)
            val source = PlanarYUVLuminanceSource(rotated, rotatedWidth, rotatedHeight, 0, 0, rotatedWidth, rotatedHeight, false)
            val result = reader.decodeWithState(BinaryBitmap(HybridBinarizer(source)))
            onDecoded(result.text)
            reader.reset()
        } catch (_: NotFoundException) {
            reader.reset()
        } finally {
            image.close()
        }
    }

    private fun rotate(
        source: ByteArray,
        width: Int,
        height: Int,
        degrees: Int,
    ): Triple<ByteArray, Int, Int> {
        if (degrees == 0) return Triple(source, width, height)
        require(degrees in setOf(ROTATION_90_DEGREES, ROTATION_180_DEGREES, ROTATION_270_DEGREES)) { "相机图像旋转角度无效" }
        val outWidth = if (degrees == ROTATION_90_DEGREES || degrees == ROTATION_270_DEGREES) height else width
        val outHeight = if (degrees == ROTATION_90_DEGREES || degrees == ROTATION_270_DEGREES) width else height
        val target = ByteArray(source.size)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val (targetX, targetY) =
                    when (degrees) {
                        ROTATION_90_DEGREES -> height - 1 - y to x
                        ROTATION_180_DEGREES -> width - 1 - x to height - 1 - y
                        else -> y to width - 1 - x
                    }
                target[targetY * outWidth + targetX] = source[y * width + x]
            }
        }
        return Triple(target, outWidth, outHeight)
    }
}
