@file:Suppress("ktlint:standard:function-naming")

package com.plant.eam.app.signature

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp

@Composable
fun SignaturePad(
    policy: SignatureInputPolicy,
    onConfirm: (List<InkStroke>) -> Unit,
    onCancel: () -> Unit,
) {
    val strokes = remember { mutableStateListOf<MutableList<Offset>>() }
    var canvasWidth by remember { mutableFloatStateOf(1f) }
    val ink =
        strokes.mapIndexed { index, points ->
            InkStroke(index, (points.maxOfOrNull { it.x }?.minus(points.minOfOrNull { it.x } ?: 0f) ?: 0f) / canvasWidth, points.size)
        }
    val valid = policy.isValid(ink)

    Column(
        modifier = Modifier.fillMaxSize().background(Color(0xFFF4F5F6)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("在此横向签全名")
        Canvas(
            modifier =
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(Color.White, RectangleShape)
                    .onSizeChanged {
                        canvasWidth =
                            it.width.toFloat().coerceAtLeast(1f)
                    }.pointerInput(Unit) {
                        awaitEachGesture {
                            val first = awaitFirstDown(requireUnconsumed = false)
                            val activeId = first.id
                            val activeStroke = mutableListOf(first.position)
                            strokes.add(activeStroke)
                            first.consume()
                            do {
                                val event = awaitPointerEvent()
                                val active = event.changes.firstOrNull { it.id == activeId }
                                if (active == null || !active.pressed) break
                                activeStroke.add(active.position)
                                strokes[strokes.lastIndex] = activeStroke.toMutableList()
                                active.consume()
                            } while (true)
                        }
                    },
        ) {
            strokes.forEach { points ->
                if (points.size > 1) {
                    val path =
                        Path().apply {
                            moveTo(points.first().x, points.first().y)
                            points.drop(1).forEach { lineTo(it.x, it.y) }
                        }
                    drawPath(
                        path,
                        Color.Black,
                        style =
                            androidx.compose.ui.graphics.drawscope
                                .Stroke(width = 4.dp.toPx()),
                    )
                }
            }
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onCancel, modifier = Modifier.weight(1f).height(56.dp)) { Text("取消") }
            Button(
                onClick = { if (strokes.isNotEmpty()) strokes.removeAt(strokes.lastIndex) },
                modifier = Modifier.weight(1f).height(56.dp),
            ) {
                Text("撤销一笔")
            }
            Button(onClick = { strokes.clear() }, modifier = Modifier.weight(1f).height(56.dp)) { Text("重签") }
            Button(onClick = { if (valid) onConfirm(ink) }, enabled = valid, modifier = Modifier.weight(1f).height(56.dp)) {
                Text("确认")
            }
        }
        if (!valid) Text("笔画过少或过小，请签全名", color = Color(0xFFB42318))
    }
}
