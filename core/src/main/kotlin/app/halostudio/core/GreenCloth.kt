package app.halostudio.core

import kotlin.math.max

/** The line around someone who is cut out. */
enum class ClothLine(val label: String) { NONE("None"), WHITE("White"), GLOW("White + glow") }

/**
 * Cuts the person in the facecam out of a green (or blue) cloth. Only a way of drawing: it is not
 * part of a layout, so turning it on or off never changes one.
 * [more] 0..1 = remove more green, [soft] 0..1 = soft edges, [color] = the cloth as the camera sees it.
 * The iPhone app has the same in GreenCloth.swift: change both together.
 */
data class GreenCloth(val on: Boolean = false, val line: ClothLine = ClothLine.NONE, val more: Float = 0.5f, val soft: Float = 0.35f, val color: Int = CLOTH) {
    /** 1 = green, 2 = blue. */
    val channel get() = if ((color and 255) > (color shr 8 and 255)) 2 else 1

    /** Below [from] a colour stays, above [to] it goes; measured with [strength]. */
    val from get() = middle - width
    val to get() = middle + width
    private val key get() = max(0.12f, strength(color, channel))
    private val middle get() = key * 0.45f * (1.5f - more.coerceIn(0f, 1f))
    private val width get() = middle * (0.15f + 0.6f * soft.coerceIn(0f, 1f))

    companion object {
        const val CLOTH = 0xFF2A9E46.toInt()

        /** How green (or blue) a colour is, the same in light and in shadow: 0 = not at all, 1 = pure. */
        fun strength(rgb: Int, channel: Int): Float {
            val r = (rgb shr 16 and 255) / 255f; val g = (rgb shr 8 and 255) / 255f; val b = (rgb and 255) / 255f
            val m = if (channel == 2) b else g
            return (m - max(r, if (channel == 2) g else b)) / max(m, 0.12f)
        }

        /** The cloth's colour in a small copy of the camera picture, or null when there is hardly any green or blue. */
        fun find(pixels: IntArray): Int? {
            val (c, seen) = listOf(1, 2).map { c -> c to pixels.filter { strength(it, c) > 0.14f } }.maxBy { it.second.size }
            if (seen.size < pixels.size * 0.08f) return null
            return seen.sortedBy { strength(it, c) }[seen.size / 2] or (255 shl 24)
        }
    }
}
