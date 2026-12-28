package app.halostudio.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Saves and loads layouts as JSON files in the app's private storage. */
class SceneStore(private val dir: File) {

    init { dir.mkdirs() }

    fun list(): List<Scene> = dir.listFiles { f -> f.extension == "json" }.orEmpty()
        .sortedBy { it.lastModified() }
        .mapNotNull { runCatching { fromJson(JSONObject(it.readText())) }.getOrNull() }

    fun save(scene: Scene) = File(dir, "${safe(scene.id)}.json").writeText(toJson(scene).toString(2))

    fun delete(id: String) = File(dir, "${safe(id)}.json").delete()

    private fun safe(id: String) = id.replace(Regex("[^A-Za-z0-9_-]"), "_")

    companion object {
        fun toJson(s: Scene): JSONObject = JSONObject()
            .put("id", s.id).put("name", s.name).put("orientation", s.orientation.name)
            .put("background", s.background)
            .put("layers", JSONArray(s.layers.map { layerJson(it) }))

        fun fromJson(o: JSONObject) = Scene(
            id = o.getString("id"),
            name = o.getString("name"),
            orientation = Orientation.valueOf(o.getString("orientation")),
            background = o.optInt("background", 0xFF000000.toInt()),
            layers = o.getJSONArray("layers").let { a -> (0 until a.length()).map { layerFrom(a.getJSONObject(it)) } },
        )

        private fun rect(r: NRect) = JSONArray(listOf(r.left, r.top, r.right, r.bottom).map { it.toDouble() })
        private fun rectFrom(a: JSONArray) = NRect(a.getDouble(0).toFloat(), a.getDouble(1).toFloat(), a.getDouble(2).toFloat(), a.getDouble(3).toFloat())

        /** The facecam's frame and face effects, also kept on their own between two starts of the app. */
        fun putLook(o: JSONObject, f: FacecamFrame, b: Beauty): JSONObject {
            if (f != FacecamFrame()) o.put("frame", JSONObject().put("style", f.style.name).put("color", f.color)
                .put("size", f.size.toDouble()).put("animated", f.animated).put("tagOn", f.tagOn).put("tag", f.tag)
                .put("color2", f.color2).put("rainbow", f.rainbow).put("corners", f.corners.name).put("dots", f.dots))
            if (!b.isNone) o.put("beauty", JSONArray(listOf(b.smooth, b.young, b.glow, b.eyes, b.teeth, b.slim, b.jaw, b.bigEyes).map { it.toDouble() }))
            return o
        }

        fun frameFrom(o: JSONObject) = o.optJSONObject("frame")?.let { f ->
            FacecamFrame(FrameStyle.entries.firstOrNull { it.name == f.optString("style") } ?: FrameStyle.NONE, f.optInt("color", -1),
                f.optDouble("size", 1.0).toFloat(), f.optBoolean("animated", true), f.optBoolean("tagOn", false), f.optString("tag"),
                f.optInt("color2", FacecamFrame().color2), f.optBoolean("rainbow", false),
                FrameCorners.entries.firstOrNull { it.name == f.optString("corners") } ?: FrameCorners.OWN, f.optBoolean("dots", true))
        } ?: FacecamFrame()

        fun beautyFrom(o: JSONObject) = o.optJSONArray("beauty")?.let { a ->
            fun v(i: Int) = a.optDouble(i, 0.0).toFloat().coerceIn(0f, 1f)
            Beauty(v(0), v(1), v(2), v(3), v(4), v(5), v(6), v(7))
        } ?: Beauty.NONE

        private fun layerJson(l: Layer) = JSONObject()
            .put("id", l.id).put("name", l.name).put("kind", l.kind.name).put("sourceId", l.sourceId)
            .put("box", rect(l.box)).put("fit", l.fit.name).put("crop", rect(l.crop))
            .put("zoom", l.zoom.toDouble()).put("panX", l.panX.toDouble()).put("panY", l.panY.toDouble())
            .put("rotation", l.rotation).put("mirror", l.mirror).put("shape", l.shape.name)
            .put("cornerRadius", l.cornerRadius.toDouble()).put("borderWidth", l.borderWidth.toDouble())
            .put("borderColor", l.borderColor).put("opacity", l.opacity.toDouble())
            .put("visible", l.visible).put("locked", l.locked)
            .put("blurBars", l.blurBars).put("autoTrim", l.autoTrim)
            .put("fillAmount", l.fillAmount.toDouble()).put("matchShape", l.matchShape)
            .put("filter", JSONObject().put("smooth", l.filter.smooth.toDouble()).put("brightness", l.filter.brightness.toDouble())
                .put("contrast", l.filter.contrast.toDouble()).put("saturation", l.filter.saturation.toDouble())
                .put("warmth", l.filter.warmth.toDouble()))
            .apply {
                putLook(this, l.frame, l.beauty)
                l.textStyle?.let { t ->
                    put("text", JSONObject().put("text", t.text).put("color", t.colorArgb)
                        .put("size", t.sizeFraction.toDouble()).put("bold", t.bold)
                        .put("bg", t.backgroundArgb).put("shadow", t.shadow))
                }
            }

        private fun layerFrom(o: JSONObject) = Layer(
            id = o.getString("id"), name = o.getString("name"),
            kind = LayerKind.valueOf(o.getString("kind")), sourceId = o.getString("sourceId"),
            box = rectFrom(o.getJSONArray("box")), fit = FitMode.valueOf(o.optString("fit", "FILL")),
            crop = o.optJSONArray("crop")?.let(::rectFrom) ?: NRect.FULL,
            zoom = o.optDouble("zoom", 1.0).toFloat(),
            panX = o.optDouble("panX", 0.0).toFloat(), panY = o.optDouble("panY", 0.0).toFloat(),
            rotation = o.optInt("rotation", 0), mirror = o.optBoolean("mirror", false),
            shape = Shape.valueOf(o.optString("shape", "RECTANGLE")),
            cornerRadius = o.optDouble("cornerRadius", 32.0).toFloat(),
            borderWidth = o.optDouble("borderWidth", 0.0).toFloat(),
            borderColor = o.optInt("borderColor", 0xFFFFFFFF.toInt()),
            opacity = o.optDouble("opacity", 1.0).toFloat(),
            visible = o.optBoolean("visible", true), locked = o.optBoolean("locked", false),
            blurBars = o.optBoolean("blurBars", true),
            autoTrim = o.optBoolean("autoTrim", o.getString("sourceId") == SourceIds.GAME),
            fillAmount = o.optDouble("fillAmount", 0.0).toFloat(),
            matchShape = o.optBoolean("matchShape", false),
            filter = o.optJSONObject("filter")?.let { f ->
                VideoFilter(f.optDouble("smooth", 0.0).toFloat(), f.optDouble("brightness", 0.0).toFloat(),
                    f.optDouble("contrast", 0.0).toFloat(), f.optDouble("saturation", 0.0).toFloat(), f.optDouble("warmth", 0.0).toFloat())
            } ?: VideoFilter.NONE,
            frame = frameFrom(o), beauty = beautyFrom(o),
            textStyle = o.optJSONObject("text")?.let { t ->
                TextStyle(t.optString("text"), t.optInt("color", -1), t.optDouble("size", 0.6).toFloat(),
                    t.optBoolean("bold", true), t.optInt("bg", 0), t.optBoolean("shadow", true))
            },
        )
    }
}
