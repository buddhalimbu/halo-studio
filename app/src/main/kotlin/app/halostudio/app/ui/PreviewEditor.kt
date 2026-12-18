package app.halostudio.app.ui

import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.halostudio.app.session.StudioSession
import app.halostudio.core.NRect
import app.halostudio.core.Orientation
import app.halostudio.core.Scene
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * The live output (same pixels that are encoded) with an editing layer on top.
 * Layout mode: tap to select, drag to move, drag a corner to resize.
 * Content mode ([adjustContent]): drag to pan inside the source, pinch to zoom.
 */
@Composable
fun PreviewEditor(session: StudioSession, scene: Scene, selectedId: String?, adjustContent: Boolean, modifier: Modifier = Modifier) {
    val aspect = if (scene.orientation == Orientation.LANDSCAPE) 16f / 9f else 9f / 16f
    val sceneState by rememberUpdatedState(scene)
    val selected by rememberUpdatedState(selectedId)
    val adjust by rememberUpdatedState(adjustContent)

    Box(modifier.aspectRatio(aspect).clip(RoundedCornerShape(14.dp)).border(1.dp, Halo.line, RoundedCornerShape(14.dp))) {
        AndroidView(
            factory = { ctx ->
                SurfaceView(ctx).apply {
                    holder.addCallback(object : SurfaceHolder.Callback {
                        override fun surfaceCreated(h: SurfaceHolder) = session.setPreviewSurface(h.surface)
                        override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, ht: Int) = session.setPreviewSurface(h.surface)
                        override fun surfaceDestroyed(h: SurfaceHolder) = session.setPreviewSurface(null)
                    })
                }
            },
            modifier = Modifier.fillMaxSize(),
        )

        Canvas(Modifier.fillMaxSize().pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown()
                val w = size.width.toFloat(); val h = size.height.toFloat()
                val p0 = Offset(down.position.x / w, down.position.y / h)
                val sel = sceneState.layers.firstOrNull { it.id == selected }
                val corner = sel?.let { cornerHit(it.box, p0, 28f / w, 28f / h) } ?: -1
                val moving = sel != null && corner < 0 && contains(sel.box, p0)
                var dragged = false

                while (true) {
                    val event = awaitPointerEvent()
                    val changes = event.changes
                    if (changes.none { it.pressed }) break
                    val pan = event.calculatePan()
                    val zoom = event.calculateZoom()
                    if (pan.getDistance() > 0.5f || abs(zoom - 1f) > 0.002f) dragged = true
                    val dx = pan.x / w; val dy = pan.y / h
                    val id = sel?.id
                    if (id != null) {
                        when {
                            adjust -> session.updateLayer(id) { l ->
                                val bw = l.box.width * w; val bh = l.box.height * h
                                l.copy(
                                    zoom = (l.zoom * zoom).coerceIn(1f, 8f),
                                    // dragging the picture right reveals more of its left side
                                    panX = (l.panX - 2f * pan.x / max(1f, bw) / max(0.2f, l.zoom)).coerceIn(-1f, 1f),
                                    panY = (l.panY - 2f * pan.y / max(1f, bh) / max(0.2f, l.zoom)).coerceIn(-1f, 1f),
                                )
                            }
                            corner >= 0 -> session.updateLayer(id) { it.copy(box = resize(it.box, corner, dx, dy)) }
                            moving -> session.updateLayer(id) { l ->
                                val b = l.box
                                val nx = dx.coerceIn(-b.left, 1f - b.right); val ny = dy.coerceIn(-b.top, 1f - b.bottom)
                                l.copy(box = b.offset(nx, ny))
                            }
                        }
                    }
                    changes.forEach { if (it.positionChange() != Offset.Zero) it.consume() }
                }
                if (!dragged) {   // tap: select the top-most visible layer under the finger
                    val hit = sceneState.layers.lastOrNull { it.visible && contains(it.box, p0) }
                    session.selectedLayer.value = hit?.id
                }
            }
        }) {
            val layer = scene.layers.firstOrNull { it.id == selectedId } ?: return@Canvas
            val tl = Offset(layer.box.left * size.width, layer.box.top * size.height)
            val sz = Size(layer.box.width * size.width, layer.box.height * size.height)
            drawRect(Halo.accent, tl, sz, style = Stroke(2.dp.toPx(),
                pathEffect = if (adjustContent) PathEffect.dashPathEffect(floatArrayOf(14f, 10f)) else null))
            if (!adjustContent) listOf(tl, tl + Offset(sz.width, 0f), tl + Offset(0f, sz.height), tl + Offset(sz.width, sz.height))
                .forEach { drawCircle(Halo.accent, 7.dp.toPx(), it); drawCircle(Halo.bg, 3.5.dp.toPx(), it) }
        }
    }
}

private fun contains(b: NRect, p: Offset) = p.x in b.left..b.right && p.y in b.top..b.bottom

/** 0 = top-left, 1 = top-right, 2 = bottom-left, 3 = bottom-right, -1 = none. */
private fun cornerHit(b: NRect, p: Offset, rx: Float, ry: Float): Int {
    val pts = listOf(Offset(b.left, b.top), Offset(b.right, b.top), Offset(b.left, b.bottom), Offset(b.right, b.bottom))
    return pts.indexOfFirst { hypot((it.x - p.x) / rx, (it.y - p.y) / ry) <= 1.6f }
}

private fun resize(b: NRect, corner: Int, dx: Float, dy: Float): NRect {
    val minSize = 0.06f
    var l = b.left; var t = b.top; var r = b.right; var bt = b.bottom
    when (corner) {
        0 -> { l = (l + dx).coerceIn(0f, r - minSize); t = (t + dy).coerceIn(0f, bt - minSize) }
        1 -> { r = (r + dx).coerceIn(l + minSize, 1f); t = (t + dy).coerceIn(0f, bt - minSize) }
        2 -> { l = (l + dx).coerceIn(0f, r - minSize); bt = (bt + dy).coerceIn(t + minSize, 1f) }
        3 -> { r = (r + dx).coerceIn(l + minSize, 1f); bt = (bt + dy).coerceIn(t + minSize, 1f) }
    }
    return NRect(min(l, r), min(t, bt), max(l, r), max(t, bt))
}

