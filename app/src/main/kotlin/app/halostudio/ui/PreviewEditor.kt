package app.halostudio.ui

import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.viewinterop.AndroidView
import app.halostudio.compositor.Compositor
import app.halostudio.core.NRect
import app.halostudio.core.OutputFormat
import app.halostudio.core.Scene
import kotlin.math.abs

/**
 * The live canvas exactly as it will be streamed, with an editing layer on top: tap a layer to
 * select it, drag to move it, drag the corner handle to resize it.
 */
@Composable
fun PreviewEditor(
    compositor: Compositor,
    format: OutputFormat,
    scene: Scene,
    selectedId: String?,
    onSelect: (String?) -> Unit,
    onBoxChange: (id: String, box: NRect) -> Unit,
    editing: Boolean,
    modifier: Modifier = Modifier,
) {
    val sceneNow by rememberUpdatedState(scene)
    val selectedNow by rememberUpdatedState(selectedId)
    Box(modifier.aspectRatio(format.width.toFloat() / format.height)) {
        AndroidView(
            modifier = Modifier.fillMaxSize().clipToBounds(),   // or it wipes out the buttons above it
            factory = { ctx ->
                SurfaceView(ctx).apply {
                    holder.addCallback(object : SurfaceHolder.Callback {
                        override fun surfaceCreated(h: SurfaceHolder) {}
                        override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, hgt: Int) = compositor.setPreviewSurface(h.surface, w, hgt)
                        override fun surfaceDestroyed(h: SurfaceHolder) = compositor.setPreviewSurface(null)
                    })
                }
            },
        )
        if (!editing) return@Box
        var mode by remember { mutableStateOf(0) } // 0 none, 1 move, 2 resize
        Canvas(
            Modifier.fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures { p ->
                        val nx = p.x / size.width; val ny = p.y / size.height
                        onSelect(sceneNow.layers.lastOrNull { it.visible && !it.locked && it.box.contains(nx, ny) }?.id)
                    }
                }
                .pointerInput(Unit) {
                    detectDragGestures(
                        onDragStart = { p ->
                            val nx = p.x / size.width; val ny = p.y / size.height
                            val sel = selectedNow?.let { sceneNow.layer(it) }
                            val handle = 28f
                            mode = when {
                                sel != null && abs(p.x - sel.box.right * size.width) < handle && abs(p.y - sel.box.bottom * size.height) < handle -> 2
                                sel != null && sel.box.contains(nx, ny) -> 1
                                else -> {
                                    val hit = sceneNow.layers.lastOrNull { it.visible && !it.locked && it.box.contains(nx, ny) }
                                    onSelect(hit?.id); if (hit != null) 1 else 0
                                }
                            }
                        },
                        onDragEnd = { mode = 0 },
                        onDrag = { change, drag ->
                            change.consume()
                            val l = selectedNow?.let { sceneNow.layer(it) } ?: return@detectDragGestures
                            val dx = drag.x / size.width; val dy = drag.y / size.height
                            val b = l.box
                            val next = when (mode) {
                                1 -> b.offset(dx, dy).let { moved ->
                                    // keep at least a corner on the canvas
                                    val cx = moved.left.coerceIn(-moved.width + 0.05f, 0.95f) - moved.left
                                    val cy = moved.top.coerceIn(-moved.height + 0.05f, 0.95f) - moved.top
                                    moved.offset(cx, cy)
                                }
                                2 -> NRect(b.left, b.top, maxOf(b.left + 0.05f, b.right + dx), maxOf(b.top + 0.05f, b.bottom + dy))
                                else -> return@detectDragGestures
                            }
                            onBoxChange(l.id, if (mode == 1) snap(next) else next)
                        },
                    )
                },
        ) {
            for (l in scene.layers) {
                if (!l.visible) continue
                val tl = Offset(l.box.left * size.width, l.box.top * size.height)
                val sz = Size(l.box.width * size.width, l.box.height * size.height)
                val sel = l.id == selectedId
                drawRect(
                    if (sel) LiveRed else Color.White.copy(alpha = 0.35f), tl, sz,
                    style = Stroke(width = if (sel) 3f else 1.5f, pathEffect = if (sel) null else PathEffect.dashPathEffect(floatArrayOf(10f, 8f))),
                )
                if (sel) drawCircle(LiveRed, radius = 14f, center = Offset(tl.x + sz.width, tl.y + sz.height))
            }
        }
    }
}

private fun NRect.contains(x: Float, y: Float) = x in left..right && y in top..bottom

/** Snaps edges to the canvas edges and centre lines when they come within 1.5 %. */
private fun snap(r: NRect): NRect {
    val t = 0.015f
    fun s(v: Float) = listOf(0f, 0.5f, 1f).firstOrNull { abs(it - v) < t } ?: v
    var dx = 0f; var dy = 0f
    s(r.left).let { if (it != r.left) dx = it - r.left } ; if (dx == 0f) s(r.right).let { if (it != r.right) dx = it - r.right }
    s(r.top).let { if (it != r.top) dy = it - r.top } ; if (dy == 0f) s(r.bottom).let { if (it != r.bottom) dy = it - r.bottom }
    return r.offset(dx, dy)
}
