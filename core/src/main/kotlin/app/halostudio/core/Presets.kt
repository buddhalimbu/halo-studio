package app.halostudio.core

/** Built-in layouts from the two reference sketches, plus a floating-facecam variant. */
object Presets {

    /** 16:9. Game on the left; right column = banner on top, facecam below. */
    fun landscapeClassic(columnWidth: Float = 0.26f, bannerHeight: Float = 0.42f) = Scene(
        id = "landscape-classic", name = "Landscape: game + side column", orientation = Orientation.LANDSCAPE,
        layers = listOf(
            Layer("game", "Game screen", LayerKind.VIDEO, SourceIds.GAME, NRect(0f, 0f, 1f - columnWidth, 1f), FitMode.FILL),
            Layer("banner", "Banner", LayerKind.IMAGE, SourceIds.BANNER, NRect(1f - columnWidth, 0f, 1f, bannerHeight), FitMode.FILL),
            Layer("facecam", "Facecam", LayerKind.VIDEO, SourceIds.FACECAM, NRect(1f - columnWidth, bannerHeight, 1f, 1f), FitMode.FILL),
        ),
    )

    /** 16:9. Game fills the whole canvas, round facecam in the corner. */
    fun landscapeFull() = Scene(
        id = "landscape-full", name = "Landscape: full game + round facecam", orientation = Orientation.LANDSCAPE,
        layers = listOf(
            Layer("game", "Game screen", LayerKind.VIDEO, SourceIds.GAME, NRect.FULL, FitMode.FILL),
            Layer("facecam", "Facecam", LayerKind.VIDEO, SourceIds.FACECAM, NRect(0.80f, 0.62f, 0.98f, 0.94f), FitMode.FILL,
                shape = Shape.CIRCLE, borderWidth = 6f),
        ),
    )

    /** 9:16. Game on top, facecam below; [split] = share of the height given to the game. */
    fun portraitStack(split: Float = 0.42f) = Scene(
        id = "portrait-stack", name = "Portrait: game over facecam", orientation = Orientation.PORTRAIT,
        layers = listOf(
            Layer("game", "Game screen", LayerKind.VIDEO, SourceIds.GAME, NRect(0f, 0f, 1f, split), FitMode.FILL),
            Layer("facecam", "Facecam", LayerKind.VIDEO, SourceIds.FACECAM, NRect(0f, split, 1f, 1f), FitMode.FILL),
            Layer("banner", "Banner", LayerKind.IMAGE, SourceIds.BANNER, NRect(0.05f, split - 0.035f, 0.95f, split + 0.035f), FitMode.FIT, visible = false),
        ),
    )

    /** 9:16. Game fills the canvas, round facecam floats in a corner. */
    fun portraitFloat() = Scene(
        id = "portrait-float", name = "Portrait: floating facecam", orientation = Orientation.PORTRAIT,
        layers = listOf(
            Layer("game", "Game screen", LayerKind.VIDEO, SourceIds.GAME, NRect.FULL, FitMode.FILL),
            Layer("facecam", "Facecam", LayerKind.VIDEO, SourceIds.FACECAM, NRect(0.62f, 0.74f, 0.95f, 0.9256f), FitMode.FILL,
                shape = Shape.CIRCLE, borderWidth = 6f),
            Layer("banner", "Banner", LayerKind.IMAGE, SourceIds.BANNER, NRect(0.05f, 0.03f, 0.95f, 0.1f), FitMode.FIT, visible = false),
        ),
    )

    val all get() = listOf(landscapeClassic(), landscapeFull(), portraitStack(), portraitFloat())
}
