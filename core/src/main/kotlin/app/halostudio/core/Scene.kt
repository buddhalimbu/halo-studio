package app.halostudio.core

/** Output canvas orientation. Landscape = 16:9, portrait = 9:16. */
enum class Orientation { LANDSCAPE, PORTRAIT }

enum class Resolution(val longSide: Int, val shortSide: Int, val label: String) {
    HD_720(1280, 720, "720p"),
    FHD_1080(1920, 1080, "1080p"),
}

data class OutputFormat(
    val orientation: Orientation = Orientation.LANDSCAPE,
    val resolution: Resolution = Resolution.HD_720,
    val fps: Int = 30,
) {
    val width get() = if (orientation == Orientation.LANDSCAPE) resolution.longSide else resolution.shortSide
    val height get() = if (orientation == Orientation.LANDSCAPE) resolution.shortSide else resolution.longSide
}

/** How a source fills its layer box. */
enum class FitMode {
    /** Cover the whole box, cropping what does not fit. No bars. */
    FILL,
    /** Show the whole source inside the box; leaves transparent bars. */
    FIT,
    /** Distort the source to exactly the box. No bars, no cropping. */
    STRETCH,
}

enum class Shape { RECTANGLE, ROUNDED, CIRCLE }

/** Normalised rectangle, 0..1 of the canvas or of the source, origin top-left. */
data class NRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = right - left
    val height get() = bottom - top
    fun offset(dx: Float, dy: Float) = NRect(left + dx, top + dy, right + dx, bottom + dy)
    companion object { val FULL = NRect(0f, 0f, 1f, 1f) }
}

enum class LayerKind { VIDEO, IMAGE }

/**
 * One item in the scene. VIDEO layers draw a live [VideoSource] by [sourceId];
 * IMAGE layers draw a bitmap (image, banner, logo or rendered text) by [sourceId].
 */
data class Layer(
    val id: String,
    val name: String,
    val kind: LayerKind,
    val sourceId: String,
    val box: NRect,
    val fit: FitMode = FitMode.FILL,
    /** Part of the source to use, before fit. */
    val crop: NRect = NRect.FULL,
    /** 1 = no zoom; 2 = twice as close. Applied inside the cropped area. */
    val zoom: Float = 1f,
    /** Where the visible window sits when FILL or zoom leaves slack: -1..1, 0 = centre. */
    val panX: Float = 0f,
    val panY: Float = 0f,
    val shape: Shape = Shape.RECTANGLE,
    /** Corner radius in canvas pixels at 1080p short side; scaled with output. */
    val cornerRadius: Float = 32f,
    val borderWidth: Float = 0f,
    val borderColor: Int = 0xFFFFFFFF.toInt(),
    val opacity: Float = 1f,
    val visible: Boolean = true,
    val mirror: Boolean = false,
)

/** Layers are drawn in list order: first = bottom. */
data class Scene(
    val id: String,
    val name: String,
    val orientation: Orientation,
    val layers: List<Layer>,
    val background: Int = 0xFF000000.toInt(),
) {
    fun update(id: String, f: (Layer) -> Layer) = copy(layers = layers.map { if (it.id == id) f(it) else it })
    fun moveUp(id: String): Scene {
        val i = layers.indexOfFirst { it.id == id }
        if (i < 0 || i == layers.lastIndex) return this
        val l = layers.toMutableList(); l.add(i + 1, l.removeAt(i)); return copy(layers = l)
    }
    fun moveDown(id: String): Scene {
        val i = layers.indexOfFirst { it.id == id }
        if (i <= 0) return this
        val l = layers.toMutableList(); l.add(i - 1, l.removeAt(i)); return copy(layers = l)
    }
}
