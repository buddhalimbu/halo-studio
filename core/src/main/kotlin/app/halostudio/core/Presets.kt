package app.halostudio.core

import kotlin.math.abs

/**
 * Built-in layouts. Boxes are set in whole pixels of a 1080p canvas (1920 x 1080 or 1080 x 1920)
 * so a banner made at the size the app shows fits its box exactly.
 */
object Presets {

    private fun l(px: Float) = px / 1920f      // long side
    private fun s(px: Float) = px / 1080f      // short side

    /**
     * 16:9, the default. Game across the whole width (1920 x 880), facecam 480 x 360 in the game's
     * bottom-left corner resting on the banner, banner strip 1920 x 200 along the bottom.
     */
    fun landscapeGame() = Scene(
        id = "landscape-game", name = "16:9: full game, cam above banner", orientation = Orientation.LANDSCAPE,
        layers = listOf(
            Layer("game", "Game screen", LayerKind.VIDEO, SourceIds.GAME, NRect(0f, 0f, 1f, s(880f)), FitMode.FIT, autoTrim = true),
            Layer("banner", "Banner", LayerKind.IMAGE, SourceIds.BANNER, NRect(0f, s(880f), 1f, 1f), FitMode.FIT, blurBars = false),
            Layer("facecam", "Facecam", LayerKind.VIDEO, SourceIds.FACECAM, NRect(0f, s(520f), l(480f), s(880f)), FitMode.FILL),
        ),
    )

    /** 16:9. Game on the left; right column 500 px wide = banner 500 x 450 on top, facecam 500 x 630 below. */
    fun landscapeClassic() = Scene(
        id = "landscape-classic", name = "16:9: game left, banner and cam on the right", orientation = Orientation.LANDSCAPE,
        layers = listOf(
            Layer("game", "Game screen", LayerKind.VIDEO, SourceIds.GAME, NRect(0f, 0f, l(1420f), 1f), FitMode.FILL, autoTrim = true),
            Layer("banner", "Banner", LayerKind.IMAGE, SourceIds.BANNER, NRect(l(1420f), 0f, 1f, s(450f)), FitMode.FIT, blurBars = false),
            Layer("facecam", "Facecam", LayerKind.VIDEO, SourceIds.FACECAM, NRect(l(1420f), s(450f), 1f, 1f), FitMode.FILL),
        ),
    )

    /** 16:9. Game fills the whole canvas, round facecam in the corner, banner 640 x 160 top left. */
    fun landscapeFull() = Scene(
        id = "landscape-full", name = "16:9: full game, round cam in the corner", orientation = Orientation.LANDSCAPE,
        layers = listOf(
            Layer("game", "Game screen", LayerKind.VIDEO, SourceIds.GAME, NRect.FULL, FitMode.FILL, autoTrim = true),
            Layer("facecam", "Facecam", LayerKind.VIDEO, SourceIds.FACECAM, NRect(0.80f, 0.62f, 0.98f, 0.94f), FitMode.FILL,
                shape = Shape.CIRCLE, borderWidth = 6f),
            Layer("banner", "Banner", LayerKind.IMAGE, SourceIds.BANNER, NRect(l(40f), s(30f), l(680f), s(190f)), FitMode.FIT,
                blurBars = false, visible = false),
        ),
    )

    const val DEFAULT_SPLIT = 0.45f

    /**
     * 9:16. Game on top, facecam below, each filling its own box. [split] = share of the height
     * given to the game (0.45 = game 1080 x 864, facecam 1080 x 1056). Banner 960 x 140 on the divider.
     */
    fun portraitStack(split: Float = DEFAULT_SPLIT) = withSplit(Scene(
        id = "portrait-stack", name = "9:16: game over facecam (adjustable)", orientation = Orientation.PORTRAIT,
        layers = listOf(
            Layer("game", "Game screen", LayerKind.VIDEO, SourceIds.GAME, NRect(0f, 0f, 1f, split), FitMode.FILL, autoTrim = true),
            Layer("facecam", "Facecam", LayerKind.VIDEO, SourceIds.FACECAM, NRect(0f, split, 1f, 1f), FitMode.FILL),
            Layer("banner", "Banner", LayerKind.IMAGE, SourceIds.BANNER, NRect(s(60f), 0f, s(1020f), 0.1f), FitMode.FIT,
                blurBars = false, visible = false),
        ),
    ), split)

    /** 9:16. Game fills the canvas, round facecam floats in a corner, banner 960 x 160 at the top. */
    fun portraitFloat() = Scene(
        id = "portrait-float", name = "9:16: full game, round cam floating", orientation = Orientation.PORTRAIT,
        layers = listOf(
            Layer("game", "Game screen", LayerKind.VIDEO, SourceIds.GAME, NRect.FULL, FitMode.FILL, autoTrim = true),
            Layer("facecam", "Facecam", LayerKind.VIDEO, SourceIds.FACECAM, NRect(0.62f, 0.74f, 0.95f, 0.9256f), FitMode.FILL,
                shape = Shape.CIRCLE, borderWidth = 6f),
            Layer("banner", "Banner", LayerKind.IMAGE, SourceIds.BANNER, NRect(s(60f), l(48f), s(1020f), l(208f)), FitMode.FIT,
                blurBars = false, visible = false),
        ),
    )

    /**
     * 9:16. "Full game": the whole game on top in a box shaped like the game picture (starts at
     * 1080 x 530 and follows the real shape when a phone connects); the facecam fills the rest.
     */
    fun portraitFullGame() = withSplit(Scene(
        id = "portrait-full-game", name = "9:16: full game on top, cam below", orientation = Orientation.PORTRAIT,
        layers = listOf(
            Layer("game", "Game screen", LayerKind.VIDEO, SourceIds.GAME, NRect(0f, 0f, 1f, l(530f)), FitMode.FIT,
                autoTrim = true, matchShape = true),
            Layer("facecam", "Facecam", LayerKind.VIDEO, SourceIds.FACECAM, NRect(0f, l(530f), 1f, 1f), FitMode.FILL),
            Layer("banner", "Banner", LayerKind.IMAGE, SourceIds.BANNER, NRect(s(60f), 0f, s(1020f), 0.1f), FitMode.FIT,
                blurBars = false, visible = false),
        ),
    ), l(530f))

    /** 9:16. "Half and half": game zoomed to fill 1080 x 960 (sides cut), facecam 1080 x 960. */
    fun portraitHalf() = withSplit(Scene(
        id = "portrait-half", name = "9:16: half game, half cam", orientation = Orientation.PORTRAIT,
        layers = listOf(
            Layer("game", "Game screen", LayerKind.VIDEO, SourceIds.GAME, NRect(0f, 0f, 1f, 0.5f), FitMode.FIT,
                autoTrim = true, fillAmount = 1f),
            Layer("facecam", "Facecam", LayerKind.VIDEO, SourceIds.FACECAM, NRect(0f, 0.5f, 1f, 1f), FitMode.FILL),
            Layer("banner", "Banner", LayerKind.IMAGE, SourceIds.BANNER, NRect(s(60f), 0f, s(1020f), 0.1f), FitMode.FIT,
                blurBars = false, visible = false),
        ),
    ), 0.5f)

    /** Every built-in layout; the first is the default. */
    val all get() = listOf(landscapeGame(), landscapeClassic(), landscapeFull(),
        portraitFullGame(), portraitHalf(), portraitStack(), portraitFloat())

    /** The first built-in layout for an orientation. */
    fun defaultFor(o: Orientation) = all.first { it.orientation == o }

    /**
     * Gives the layer's box the height that matches [aspect] (picture width / height) at its
     * current width. In a game-over-facecam layout the divider moves and the facecam takes the rest.
     */
    fun matchShape(scene: Scene, layerId: String, aspect: Float, format: OutputFormat): Scene {
        val g = scene.layer(layerId) ?: return scene
        if (aspect <= 0f) return scene
        val a = if (g.rotation % 180 == 90) 1f / aspect else aspect
        val wantH = g.box.width * format.width / a / format.height
        if (layerId == "game" && hasSplit(scene)) return withSplit(scene, wantH)
        val bottom = (g.box.top + wantH).coerceIn(g.box.top + 0.05f, 1f)
        return scene.update(layerId) { it.copy(box = it.box.copy(bottom = bottom)) }
    }

    /** True when the scene has the game above the facecam, both full width: the divider can move. */
    fun hasSplit(scene: Scene): Boolean {
        val g = scene.layer("game") ?: return false
        val f = scene.layer("facecam") ?: return false
        fun full(b: NRect) = abs(b.left) < 0.01f && abs(b.right - 1f) < 0.01f
        return full(g.box) && full(f.box) && abs(g.box.top) < 0.01f && abs(f.box.bottom - 1f) < 0.01f &&
            abs(g.box.bottom - f.box.top) < 0.01f
    }

    fun splitOf(scene: Scene): Float = scene.layer("game")?.box?.bottom ?: DEFAULT_SPLIT

    /** Moves the divider between the game (top) and the facecam (bottom); the banner stays on the divider. */
    fun withSplit(scene: Scene, split: Float): Scene {
        val sp = split.coerceIn(0.2f, 0.8f)
        val old = scene.layer("game")?.box?.bottom ?: sp
        val bannerH = l(140f)   // 140 px of 1920
        return scene
            .update("game") { it.copy(box = it.box.copy(top = 0f, bottom = sp)) }
            .update("facecam") { it.copy(box = it.box.copy(top = sp, bottom = 1f)) }
            .update("banner") { b ->
                val centre = (b.box.top + b.box.bottom) / 2f
                // a banner sitting on the divider (or not placed yet) moves with it
                if (scene.orientation == Orientation.PORTRAIT && (abs(centre - old) < 0.06f || b.box.top <= 0f))
                    b.copy(box = NRect(b.box.left, sp - bannerH / 2f, b.box.right, sp + bannerH / 2f))
                else b
            }
    }

    /** Pixel size of a layer box on the canvas, for "make your banner this size". */
    fun pixelSize(box: NRect, format: OutputFormat): Pair<Int, Int> =
        Math.round(box.width * format.width) to Math.round(box.height * format.height)
}
