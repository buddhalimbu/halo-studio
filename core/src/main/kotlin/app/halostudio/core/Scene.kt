package app.halostudio.core

/** Output canvas orientation. LANDSCAPE = 16:9, PORTRAIT = 9:16. */
enum class Orientation { LANDSCAPE, PORTRAIT }

enum class Resolution(val longSide: Int, val shortSide: Int, val label: String) {
    HD_720(1280, 720, "720p"),
    FHD_1080(1920, 1080, "1080p"),
}

data class OutputFormat(
    val orientation: Orientation = Orientation.LANDSCAPE,
    val resolution: Resolution = Resolution.FHD_1080,
    val fps: Int = 30,
) {
    val width get() = if (orientation == Orientation.LANDSCAPE) resolution.longSide else resolution.shortSide
    val height get() = if (orientation == Orientation.LANDSCAPE) resolution.shortSide else resolution.longSide
}

/** How a source fills its layer box. */
enum class FitMode {
    /** Cover the whole box and crop what does not fit. No black bars. */
    FILL,
    /** Show the whole picture inside the box. The spare space shows a blurred copy, or stays empty. */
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

/**
 * Colour and beauty adjustments for a video layer, done on the GPU. All 0 = untouched.
 * [smooth] 0..1 skin smoothing; the others -1..1.
 */
data class VideoFilter(
    val smooth: Float = 0f,
    val brightness: Float = 0f,
    val contrast: Float = 0f,
    val saturation: Float = 0f,
    val warmth: Float = 0f,
) {
    val isNone get() = smooth == 0f && brightness == 0f && contrast == 0f && saturation == 0f && warmth == 0f

    companion object {
        val NONE = VideoFilter()
        /** Named looks for the facecam. */
        val presets = listOf(
            "Natural" to NONE,
            "Soft skin" to VideoFilter(smooth = 0.6f, brightness = 0.08f),
            "Beauty" to VideoFilter(smooth = 0.85f, brightness = 0.12f, contrast = -0.05f, saturation = 0.08f, warmth = 0.15f),
            "Warm" to VideoFilter(smooth = 0.3f, warmth = 0.45f, saturation = 0.1f),
            "Cool" to VideoFilter(smooth = 0.3f, warmth = -0.4f),
            "Vivid" to VideoFilter(contrast = 0.15f, saturation = 0.35f),
            "Black and white" to VideoFilter(saturation = -1f, contrast = 0.1f),
        )
    }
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
    /** In FIT mode, fill the spare space in the box with a blurred, darker copy of the picture. */
    val blurBars: Boolean = true,
    /** Video only: find black borders the sender adds around its picture and leave them out. */
    val autoTrim: Boolean = false,
    /** Video only: colour and beauty adjustments. */
    val filter: VideoFilter = VideoFilter.NONE,
    /** FIT only: 0 = whole picture with space around it, 1 = box filled (edges cut); in between = some of each. */
    val fillAmount: Float = 0f,
    /** Video only: the box's height follows the picture's real shape whenever the source changes. */
    val matchShape: Boolean = false,
    /** Facecam only: a frame and name tag drawn as part of the layer. */
    val frame: FacecamFrame = FacecamFrame(),
    /** Facecam only: effects that follow the face. */
    val beauty: Beauty = Beauty.NONE,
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
