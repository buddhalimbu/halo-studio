package app.halostudio.core

/** Output canvas orientation. LANDSCAPE = 16:9, PORTRAIT = 9:16. */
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
    /** Cover the whole box and crop what does not fit. No black bars. */
    FILL,
    /** Show the whole picture inside the box, leaving transparent bars. */
    FIT,
    /** Distort the picture to exactly the box. No bars, nothing cropped. */
    STRETCH,
}

enum class Shape { RECTANGLE, ROUNDED, CIRCLE }

/** Normalised rectangle, 0..1 of the canvas (or of the source picture for crops), origin top-left. */
data class NRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = right - left
    val height get() = bottom - top
    fun offset(dx: Float, dy: Float) = NRect(left + dx, top + dy, right + dx, bottom + dy)
    companion object { val FULL = NRect(0f, 0f, 1f, 1f) }
}

enum class LayerKind {
    /** A live [VideoSource]: game input, facecam. */
    VIDEO,
    /** A picture: banner, logo, overlay PNG. */
    IMAGE,
    /** Text drawn by the compositor. */
    TEXT,
}

data class TextStyle(
    val text: String = "",
    val colorArgb: Int = 0xFFFFFFFF.toInt(),
    /** Text height as a fraction of the layer box height. */
    val sizeFraction: Float = 0.6f,
    val bold: Boolean = true,
    /** 0 = transparent background. */
    val backgroundArgb: Int = 0,
    val shadow: Boolean = true,
)

/**
 * One item in the scene. VIDEO layers draw a live source by [sourceId]; IMAGE layers draw a
 * bitmap registered under [sourceId]; TEXT layers draw [textStyle].
 */
data class Layer(
    val id: String,
    val name: String,
    val kind: LayerKind,
    val sourceId: String,
    val box: NRect,
    val fit: FitMode = FitMode.FILL,
    /** Part of the source picture to use, before fit. Crops black borders or HUD edges. */
    val crop: NRect = NRect.FULL,
    /** 1 = no zoom, 2 = twice as close. Applied inside the cropped area. */
    val zoom: Float = 1f,
    /** Which part stays in view when FILL or zoom leaves spare picture: -1..1, 0 = centre. */
    val panX: Float = 0f,
    val panY: Float = 0f,
    /** Clockwise rotation of the source picture, 0/90/180/270. */
    val rotation: Int = 0,
    val mirror: Boolean = false,
    val shape: Shape = Shape.RECTANGLE,
    /** Corner radius in output pixels at 1080 short side; scaled with output size. */
    val cornerRadius: Float = 32f,
    val borderWidth: Float = 0f,
    val borderColor: Int = 0xFFFFFFFF.toInt(),
    val opacity: Float = 1f,
    val visible: Boolean = true,
    val locked: Boolean = false,
    val textStyle: TextStyle? = null,
)

/** Layers draw in list order: first = bottom. */
data class Scene(
    val id: String,
    val name: String,
    val orientation: Orientation,
    val layers: List<Layer>,
    val background: Int = 0xFF000000.toInt(),
) {
    fun layer(id: String) = layers.firstOrNull { it.id == id }
    fun update(id: String, f: (Layer) -> Layer) = copy(layers = layers.map { if (it.id == id) f(it) else it })
    fun add(layer: Layer) = copy(layers = layers + layer)
    fun remove(id: String) = copy(layers = layers.filterNot { it.id == id })

    /** Moves a layer one step towards the viewer. */
    fun moveUp(id: String): Scene {
        val i = layers.indexOfFirst { it.id == id }
        if (i < 0 || i == layers.lastIndex) return this
        val l = layers.toMutableList(); l.add(i + 1, l.removeAt(i)); return copy(layers = l)
    }

    /** Moves a layer one step towards the back. */
    fun moveDown(id: String): Scene {
        val i = layers.indexOfFirst { it.id == id }
        if (i <= 0) return this
        val l = layers.toMutableList(); l.add(i - 1, l.removeAt(i)); return copy(layers = l)
    }
}
