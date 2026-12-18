package app.halostudio.chat

import android.content.Context
import android.speech.tts.TextToSpeech
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

data class ChatMessage(val platform: String, val author: String, val text: String, val id: String, val atMs: Long = System.currentTimeMillis())

/**
 * Reads viewer chat while you're live.
 *
 * YouTube: the YouTube Data API v3 with your own API key (no sign-in needed to read a public
 * live chat). Facebook: the Graph API with an access token you create for your page or profile.
 * TikTok has no public API for live comments, so it can't be read here.
 *
 * Keys and tokens stay in this app's private storage and are only sent to Google or Facebook.
 */
class ChatHub(context: Context) {

    private val ctx = context.applicationContext
    private val prefs = ctx.getSharedPreferences("chat", Context.MODE_PRIVATE)

    data class Settings(
        val youtubeKey: String = "", val youtubeTarget: String = "",
        val facebookToken: String = "", val facebookVideo: String = "",
        val readAloud: Boolean = false,
    )

    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<Settings> = _settings

    private val _messages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val messages: StateFlow<List<ChatMessage>> = _messages

    /** One line per platform: "Reading chat", "Not live yet", an error... */
    private val _status = MutableStateFlow<Map<String, String>>(emptyMap())
    val status: StateFlow<Map<String, String>> = _status

    /** Called (on a background thread) when new messages arrive. */
    @Volatile var onNew: ((List<ChatMessage>) -> Unit)? = null

    @Volatile private var ytRun = 0
    @Volatile private var fbRun = 0
    private var tts: TextToSpeech? = null
    @Volatile private var ttsReady = false

    private val _running = MutableStateFlow<Set<String>>(emptySet())
    /** Platforms being read right now ("YouTube", "Facebook"). */
    val running: StateFlow<Set<String>> = _running

    val youtubeOn get() = ytRun > 0 && ytActive
    val facebookOn get() = fbRun > 0 && fbActive
    @Volatile private var ytActive = false
    @Volatile private var fbActive = false

    fun update(s: Settings) {
        _settings.value = s
        prefs.edit().putString("ytKey", s.youtubeKey).putString("ytTarget", s.youtubeTarget)
            .putString("fbToken", s.facebookToken).putString("fbVideo", s.facebookVideo)
            .putBoolean("readAloud", s.readAloud).apply()
        if (s.readAloud && tts == null) tts = TextToSpeech(ctx) { ok -> ttsReady = ok == TextToSpeech.SUCCESS }
    }

    private fun load() = Settings(
        prefs.getString("ytKey", "") ?: "", prefs.getString("ytTarget", "") ?: "",
        prefs.getString("fbToken", "") ?: "", prefs.getString("fbVideo", "") ?: "",
        prefs.getBoolean("readAloud", false))

    fun clear() { _messages.value = emptyList() }

    // ------------------------------------------------------------------ YouTube

    fun startYouTube() {
        val run = ++ytRun
        ytActive = true
        _running.value = _running.value + "YouTube"
        Thread({ youtubeLoop(run) }, "YouTubeChat").start()
    }

    fun stopYouTube() { ytRun++; ytActive = false; _running.value = _running.value - "YouTube"; setStatus("YouTube", "") }

    private fun youtubeLoop(run: Int) {
        val s = _settings.value
        val key = s.youtubeKey.trim()
        try {
            if (key.isEmpty()) { setStatus("YouTube", "Add your YouTube API key first"); ytActive = false; return }
            setStatus("YouTube", "Finding your live stream")
            var chatId: String? = null
            while (ytRun == run && chatId == null) {
                val video = youtubeVideoId(s.youtubeTarget.trim(), key)
                if (video != null) {
                    val v = get("https://www.googleapis.com/youtube/v3/videos?part=liveStreamingDetails&id=${enc(video)}&key=${enc(key)}")
                    chatId = v.optJSONArray("items")?.optJSONObject(0)?.optJSONObject("liveStreamingDetails")?.optString("activeLiveChatId")?.takeIf { it.isNotEmpty() }
                }
                if (chatId == null) { setStatus("YouTube", "Not live yet, or this stream has chat turned off. Checking again in 30 seconds"); sleep(30_000) }
            }
            var page: String? = null
            var first = true
            setStatus("YouTube", "Reading chat")
            while (ytRun == run) {
                val url = "https://www.googleapis.com/youtube/v3/liveChat/messages?liveChatId=${enc(chatId!!)}&part=snippet,authorDetails&maxResults=200&key=${enc(key)}" +
                    (page?.let { "&pageToken=${enc(it)}" } ?: "")
                val j = get(url)
                if (j.has("offlineAt")) { setStatus("YouTube", "The stream has ended"); break }
                val items = j.optJSONArray("items")
                val fresh = ArrayList<ChatMessage>()
                if (items != null) for (i in 0 until items.length()) {
                    val it = items.getJSONObject(i)
                    val text = it.optJSONObject("snippet")?.optString("displayMessage").orEmpty()
                    val who = it.optJSONObject("authorDetails")?.optString("displayName").orEmpty()
                    if (text.isNotEmpty()) fresh += ChatMessage("YouTube", who, text, it.optString("id"))
                }
                add(fresh, speak = !first)
                first = false
                page = j.optString("nextPageToken").takeIf { it.isNotEmpty() }
                // YouTube says how long to wait; never faster than 3 s to save the daily quota
                sleep(maxOf(3_000L, j.optLong("pollingIntervalMillis", 5_000L)))
            }
        } catch (e: Exception) {
            if (ytRun == run) setStatus("YouTube", explain(e))
            Log.w(TAG, "youtube", e)
        } finally {
            if (ytRun == run) ytActive = false
        }
    }

    /** A video link or id, a channel @handle or UC… id. For a channel, finds its current live video. */
    private fun youtubeVideoId(target: String, key: String): String? {
        if (target.isEmpty()) throw IOException("Add your live video link or your channel @handle")
        Regex("""(?:v=|youtu\.be/|/live/|/shorts/)([A-Za-z0-9_-]{11})""").find(target)?.let { return it.groupValues[1] }
        if (Regex("""^[A-Za-z0-9_-]{11}$""").matches(target)) return target
        val channel = when {
            target.startsWith("UC") && target.length == 24 -> target
            else -> {
                val handle = if (target.contains("youtube.com/@")) "@" + target.substringAfter("youtube.com/@").substringBefore('/').substringBefore('?')
                             else if (target.startsWith("@")) target else "@$target"
                get("https://www.googleapis.com/youtube/v3/channels?part=id&forHandle=${enc(handle)}&key=${enc(key)}")
                    .optJSONArray("items")?.optJSONObject(0)?.optString("id") ?: throw IOException("YouTube can't find the channel $handle")
            }
        }
        return get("https://www.googleapis.com/youtube/v3/search?part=id&channelId=${enc(channel)}&eventType=live&type=video&key=${enc(key)}")
            .optJSONArray("items")?.optJSONObject(0)?.optJSONObject("id")?.optString("videoId")?.takeIf { it.isNotEmpty() }
    }

    // ------------------------------------------------------------------ Facebook

    fun startFacebook() {
        val run = ++fbRun
        fbActive = true
        _running.value = _running.value + "Facebook"
        Thread({ facebookLoop(run) }, "FacebookChat").start()
    }

    fun stopFacebook() { fbRun++; fbActive = false; _running.value = _running.value - "Facebook"; setStatus("Facebook", "") }

    private fun facebookLoop(run: Int) {
        val s = _settings.value
        val token = s.facebookToken.trim()
        val graph = "https://graph.facebook.com/v21.0"
        try {
            if (token.isEmpty()) { setStatus("Facebook", "Add your Facebook access token first"); fbActive = false; return }
            var video = s.facebookVideo.trim().substringAfterLast("/videos/").substringBefore('/').substringBefore('?')
            while (fbRun == run && video.isEmpty()) {
                setStatus("Facebook", "Finding your live video")
                val j = get("$graph/me/live_videos?broadcast_status=${enc("[\"LIVE\"]")}&fields=id&access_token=${enc(token)}")
                video = j.optJSONArray("data")?.optJSONObject(0)?.optString("id").orEmpty()
                if (video.isEmpty()) { setStatus("Facebook", "Not live yet. Checking again in 20 seconds"); sleep(20_000) }
            }
            setStatus("Facebook", "Reading comments")
            val seen = HashSet<String>()
            var first = true
            while (fbRun == run) {
                val j = get("$graph/${enc(video)}/comments?order=reverse_chronological&live_filter=no_filter&limit=50" +
                    "&fields=${enc("id,message,from{name}")}&access_token=${enc(token)}")
                val data = j.optJSONArray("data")
                val fresh = ArrayList<ChatMessage>()
                if (data != null) for (i in data.length() - 1 downTo 0) {
                    val c = data.getJSONObject(i)
                    val id = c.optString("id")
                    if (!seen.add(id)) continue
                    val text = c.optString("message")
                    if (text.isNotEmpty()) fresh += ChatMessage("Facebook", c.optJSONObject("from")?.optString("name") ?: "Viewer", text, id)
                }
                add(fresh, speak = !first)
                first = false
                sleep(3_000)
            }
        } catch (e: Exception) {
            if (fbRun == run) setStatus("Facebook", explain(e))
            Log.w(TAG, "facebook", e)
        } finally {
            if (fbRun == run) fbActive = false
        }
    }

    // ------------------------------------------------------------------ helpers

    private fun add(fresh: List<ChatMessage>, speak: Boolean) {
        if (fresh.isEmpty()) return
        synchronized(this) {
            val known = _messages.value.mapTo(HashSet()) { it.id }
            val add = fresh.filter { it.id !in known }
            if (add.isEmpty()) return
            _messages.value = (_messages.value + add).takeLast(200)
            onNew?.invoke(add)
            if (speak && _settings.value.readAloud && ttsReady) add.takeLast(3).forEach {
                tts?.speak("${it.author} says ${it.text}", TextToSpeech.QUEUE_ADD, null, it.id)
            }
        }
    }

    private fun setStatus(platform: String, text: String) {
        _status.value = _status.value.toMutableMap().apply { if (text.isEmpty()) remove(platform) else put(platform, text) }
    }

    private fun sleep(ms: Long) = runCatching { Thread.sleep(ms) }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun get(url: String): JSONObject {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10_000; c.readTimeout = 15_000
        try {
            val code = c.responseCode
            val body = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            val j = runCatching { JSONObject(body) }.getOrElse { JSONObject() }
            if (code !in 200..299) {
                val msg = j.optJSONObject("error")?.optString("message").orEmpty()
                throw IOException("HTTP $code${if (msg.isNotEmpty()) ": $msg" else ""}")
            }
            return j
        } finally { c.disconnect() }
    }

    private fun explain(e: Exception): String {
        val m = e.message.orEmpty()
        return when {
            m.contains("quota", ignoreCase = true) -> "YouTube's daily limit for this API key is used up; it resets at midnight Pacific time"
            m.startsWith("HTTP 400") && m.contains("API key", true) -> "YouTube says the API key isn't valid"
            m.startsWith("HTTP 403") -> "Access refused: $m"
            m.startsWith("HTTP 190") || m.contains("access token", true) -> "Facebook says the access token isn't valid or has expired"
            e is java.net.UnknownHostException -> "No internet connection"
            else -> m.ifEmpty { e.toString() }
        }
    }

    fun release() { stopYouTube(); stopFacebook(); tts?.shutdown(); tts = null }

    private companion object { const val TAG = "ChatHub" }
}

/** Draws the newest chat lines into a picture for the stream overlay. */
object ChatOverlay {
    fun render(messages: List<ChatMessage>, w: Int, h: Int): android.graphics.Bitmap {
        val bw = maxOf(64, w); val bh = maxOf(64, h)
        val bmp = android.graphics.Bitmap.createBitmap(bw, bh, android.graphics.Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(bmp)
        val bg = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = 0x99000000.toInt() }
        val r = bh * 0.04f
        c.drawRoundRect(android.graphics.RectF(0f, 0f, bw.toFloat(), bh.toFloat()), r, r, bg)
        val size = (minOf(bh / 9f, bw / 16f)).coerceAtLeast(12f)
        val name = android.text.TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            textSize = size; typeface = android.graphics.Typeface.DEFAULT_BOLD; color = 0xFFFFD166.toInt()
        }
        val body = android.text.TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { textSize = size; color = 0xFFFFFFFF.toInt() }
        val pad = size * 0.6f
        val width = (bw - 2 * pad).toInt().coerceAtLeast(10)
        // newest at the bottom; stack upwards until the box is full
        var y = bh - pad
        for (m in messages.asReversed()) {
            val text = android.text.SpannableStringBuilder().apply {
                append(m.author, android.text.style.ForegroundColorSpan(name.color), 0)
                setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0, length, 0)
                append("  ")
                append(m.text)
            }
            @Suppress("DEPRECATION")
            val layout = android.text.StaticLayout(text, body, width, android.text.Layout.Alignment.ALIGN_NORMAL, 1f, 0f, false)
            val lh = layout.height.toFloat()
            if (y - lh < pad) break
            y -= lh
            c.save(); c.translate(pad, y); layout.draw(c); c.restore()
            y -= size * 0.35f
        }
        if (messages.isEmpty()) {
            body.color = 0xAAFFFFFF.toInt()
            c.drawText("Viewer chat shows here", pad, bh - pad - body.descent(), body)
        }
        return bmp
    }
}
