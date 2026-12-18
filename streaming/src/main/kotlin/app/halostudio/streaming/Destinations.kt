package app.halostudio.streaming

/**
 * Where a stream goes. Each platform gives the user a stream key in its own live dashboard;
 * the app never signs in to the platform itself.
 */
enum class Platform(val label: String, val defaultServer: String, val keyHelp: String) {
    YOUTUBE("YouTube", "rtmps://a.rtmps.youtube.com:443/live2",
        "YouTube Studio > Go live > Stream > Stream key"),
    FACEBOOK("Facebook", "rtmps://live-api-s.facebook.com:443/rtmp/",
        "Facebook Live Producer > Streaming software > Stream key"),
    TIKTOK("TikTok", "",
        "TikTok LIVE Producer (accounts with LIVE access) shows a Server URL and a Stream key; paste both"),
    CUSTOM("Custom RTMP", "", "Any rtmp:// or rtmps:// server URL and its key"),
}

data class Destination(
    val platform: Platform,
    val server: String = platform.defaultServer,
    val streamKey: String = "",
    val enabled: Boolean = true,
) {
    /** Full publish URL: server + "/" + key, unless the key is already part of the server URL. */
    val url: String get() {
        val s = server.trim().trimEnd('/')
        val k = streamKey.trim().trimStart('/')
        return if (k.isEmpty()) s else "$s/$k"
    }

    fun problem(): String? = when {
        server.isBlank() -> "Add the server URL for ${platform.label}"
        !server.trim().startsWith("rtmp://") && !server.trim().startsWith("rtmps://") -> "The ${platform.label} server must start with rtmp:// or rtmps://"
        streamKey.isBlank() && platform != Platform.CUSTOM -> "Add the stream key for ${platform.label}"
        else -> null
    }
}
