@file:Suppress("ktlint:standard:function-naming")

package com.plant.eam.app.feature.learning

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.util.Base64
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.plant.eam.app.EamApplication
import com.plant.eam.app.generated.model.Edition
import com.plant.eam.app.security.ActiveMobileSession
import com.plant.eam.app.security.TerminalRegistration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

private fun readPart(
    data: ByteArray,
    position: Long,
    target: ByteArray,
    offset: Int,
    count: Int,
): Int {
    if (position < 0 || position >= data.size) return -1
    val start = position.toInt()
    val length = minOf(count, data.size - start)
    data.copyInto(target, offset, start, start + length)
    return length
}

@Composable
private fun Film(bytes: ByteArray) {
    val player = remember(bytes) { MediaPlayer() }
    var ready by remember(bytes) { mutableStateOf(false) }
    var position by remember(bytes) { mutableStateOf(0f) }
    var failed by remember(bytes) { mutableStateOf(false) }
    DisposableEffect(player) {
        player.setOnPreparedListener {
            ready = true
            it.seekTo(0)
        }
        player.setOnErrorListener { _, _, _ ->
            failed = true
            ready = false
            true
        }
        player.setDataSource(
            object : MediaDataSource() {
                override fun getSize() = bytes.size.toLong()

                override fun readAt(
                    position: Long,
                    buffer: ByteArray,
                    offset: Int,
                    size: Int,
                ) = readPart(bytes, position, buffer, offset, size)

                override fun close() = Unit
            },
        )
        player.prepareAsync()
        onDispose { player.release() }
    }
    AndroidView(
        modifier = Modifier.fillMaxWidth().height(220.dp),
        factory = { context ->
            SurfaceView(context).apply {
                holder.addCallback(
                    object : SurfaceHolder.Callback {
                        override fun surfaceCreated(holder: SurfaceHolder) = player.setDisplay(holder)

                        override fun surfaceChanged(
                            holder: SurfaceHolder,
                            format: Int,
                            width: Int,
                            height: Int,
                        ) = Unit

                        override fun surfaceDestroyed(holder: SurfaceHolder) = Unit
                    },
                )
            }
        },
    )
    if (failed) Text("视频未能播放，请核对原件")
    if (ready) {
        Button(onClick = { if (player.isPlaying) player.pause() else player.start() }) { Text("播放或暂停") }
        Slider(
            value = position,
            onValueChange = { position = it },
            onValueChangeFinished = { player.seekTo((player.duration * position).toInt()) },
        )
    }
}

@Composable
private fun Pages(bytes: ByteArray) {
    val context = LocalContext.current
    var index by remember(bytes) { mutableStateOf(0) }
    var count by remember(bytes) { mutableStateOf(0) }
    var image by remember(bytes) { mutableStateOf<Bitmap?>(null) }
    var failed by remember(bytes) { mutableStateOf(false) }
    LaunchedEffect(bytes, index) {
        val result =
            withContext(Dispatchers.IO) {
                val worker = HandlerThread("受控原版").apply { start() }
                try {
                    val storage = requireNotNull(context.getSystemService(StorageManager::class.java))
                    val proxy =
                        object : ProxyFileDescriptorCallback() {
                            override fun onRelease() = Unit

                            override fun onGetSize() = bytes.size.toLong()

                            override fun onRead(
                                offset: Long,
                                size: Int,
                                data: ByteArray,
                            ) = readPart(bytes, offset, data, 0, size).coerceAtLeast(0)
                        }
                    val fd = storage.openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY, proxy, Handler(worker.looper))
                    PdfRenderer(fd).use { renderer ->
                        renderer.openPage(index).use { page ->
                            val scale = 1600.0 / maxOf(page.width, page.height)
                            val bitmap =
                                Bitmap.createBitmap(
                                    (page.width * scale).toInt(),
                                    (page.height * scale).toInt(),
                                    Bitmap.Config.ARGB_8888,
                                )
                            bitmap.eraseColor(android.graphics.Color.WHITE)
                            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            renderer.pageCount to bitmap
                        }
                    }
                } catch (_: Exception) {
                    null
                } finally {
                    worker.quitSafely()
                }
            }
        failed = result == null
        count = result?.first ?: 0
        image = result?.second
    }
    if (failed) Text("无法显示此 PDF，请复核原件")
    image?.let { Image(it.asImageBitmap(), "第 ${index + 1} 页", modifier = Modifier.fillMaxWidth()) }
    Row {
        Button(enabled = index > 0, onClick = { index-- }) { Text("上页") }
        Text("${index + 1} / $count")
        Button(enabled = index + 1 < count, onClick = { index++ }) { Text("下页") }
    }
}

@Composable
internal fun ControlledMedia(
    mime: String?,
    encoded: String,
) {
    val data = remember(encoded) { Base64.decode(encoded, Base64.DEFAULT) }
    DisposableEffect(data) { onDispose { data.fill(0) } }
    when (mime) {
        "video/mp4" -> Film(data)
        "application/pdf" -> Pages(data)
        else -> Text("请在 Web 查看此格式的原件")
    }
}

@Composable
internal fun ScreenHelp(
    app: EamApplication,
    registration: TerminalRegistration,
    session: ActiveMobileSession?,
    user: UUID,
    page: String,
) {
    val store = remember { LearningStore(app, registration, session, user) }
    val scope = rememberCoroutineScope()
    var topics by remember { mutableStateOf<List<Edition>>(emptyList()) }
    var notes by remember { mutableStateOf<List<Edition>>(emptyList()) }
    var open by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Edition?>(null) }
    var media by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf("") }
    var cacheAllowed by remember { mutableStateOf(false) }
    val service = remember { session?.let { app.learningApi(it, registration).library } }
    LaunchedEffect(page) {
        try {
            val found =
                if (service == null) {
                    listOfNotNull(withContext(Dispatchers.IO) { store.cached(page)?.first })
                } else {
                    service
                        .mobileKnowledgeHelp(page)
                        .accepted()
                        .items
                        .orEmpty()
                }
            if (store.active()) topics = found
            if (service != null && page == "app.home") {
                val changes =
                    service
                        .mobileKnowledgeUnread()
                        .accepted()
                        .items
                        .orEmpty()
                if (store.active()) notes = changes
            }
        } catch (_: Exception) {
            topics = emptyList()
        }
    }
    if (topics.isNotEmpty()) Button(onClick = { open = true }) { Text("?") }
    if (open || notes.isNotEmpty()) {
        fun dismiss() {
            if (notes.isNotEmpty() && service != null) {
                scope.launch {
                    try {
                        for (item in notes) {
                            service.mobileKnowledgeDismiss(requireNotNull(item.id)).accepted()
                            notes = notes - item
                        }
                    } catch (_: Exception) {
                        error = "未保存已读状态"
                    }
                }
            } else {
                open = false
                selected = null
                media = null
                error = ""
            }
        }
        AlertDialog(
            onDismissRequest = ::dismiss,
            title = { Text(if (notes.isEmpty()) "操作帮助" else "本次更新") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    for (note in notes) Text("${note.title}\n${note.body}")
                    if (notes.isEmpty()) {
                        for (entry in topics) {
                            Button(onClick = {
                                scope.launch {
                                    selected = null
                                    media = null
                                    cacheAllowed = false
                                    try {
                                        val cached = if (service == null) withContext(Dispatchers.IO) { store.cached(page) } else null
                                        val row =
                                            if (service == null) {
                                                requireNotNull(cached).first
                                            } else {
                                                service
                                                    .mobileKnowledgeHelp(page)
                                                    .accepted()
                                                    .items
                                                    .orEmpty()
                                                    .single { it.id == entry.id }
                                            }
                                        val payload =
                                            if (service == null) {
                                                cached?.second
                                            } else if (row.fileId == null) {
                                                null
                                            } else {
                                                service.mobileKnowledgeMedia(requireNotNull(row.id)).accepted().value
                                            }
                                        if (store.active() && open) {
                                            selected = row
                                            media = payload
                                            error = ""
                                            if (service != null && row.mime == "video/mp4" &&
                                                withContext(Dispatchers.IO) { store.canCache() }
                                            ) {
                                                cacheAllowed =
                                                    service
                                                        .mobileKnowledgeHelp("offline.${registration.deviceKind}.$page")
                                                        .accepted()
                                                        .items
                                                        .orEmpty()
                                                        .any { it.id == row.id }
                                            }
                                        }
                                    } catch (_: Exception) {
                                        error = "当前帮助不可用，请重新同步"
                                    }
                                }
                            }) { Text(entry.title.orEmpty()) }
                        }
                    }
                    selected?.let { doc ->
                        Text(doc.body.orEmpty())
                        media?.takeIf { it.isNotEmpty() }?.let { encoded ->
                            ControlledMedia(doc.mime, encoded)
                            if (cacheAllowed) {
                                Button(onClick = {
                                    scope.launch {
                                        try {
                                            withContext(Dispatchers.IO) { store.storeHelp(page, doc, encoded) }
                                            error = "本机已保存，离线登录有效期内可看"
                                        } catch (_: Exception) {
                                            error = "请确认 Wi-Fi 及离线授权"
                                        }
                                    }
                                }) { Text("缓存此版视频") }
                            }
                        }
                    }
                    if (error.isNotBlank()) Text(error)
                }
            },
            confirmButton = { Button(onClick = ::dismiss) { Text("关闭") } },
        )
    }
}
