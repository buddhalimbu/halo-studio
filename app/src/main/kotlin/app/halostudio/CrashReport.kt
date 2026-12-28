package app.halostudio

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import app.halostudio.core.Trail
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Saves what made the app close, so the next launch can show it on screen with a Copy button.
 * Java/Kotlin crashes are caught directly; native crashes and ANRs are read from Android's
 * record of how the last run ended (Android 11+), together with the startup trail.
 */
object CrashReport {
    private const val FILE = "last-crash.txt"
    private const val PREFS = "crash"
    private const val SEEN = "seen_exit_ts"

    fun install(context: Context) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                val sw = StringWriter()
                error.printStackTrace(PrintWriter(sw))
                val text = buildString {
                    appendLine("Sajilo Live crash report")
                    appendLine(header(app))
                    appendLine("Thread: ${thread.name}")
                    appendLine()
                    appendLine(sw.toString().trimEnd())
                    appendLine()
                    appendLine("Startup steps:")
                    append(Trail.current())
                }
                File(app.filesDir, FILE).writeText(text)
                // this crash will also show up in the system's exit record; don't report it twice
                app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putLong(SEEN, System.currentTimeMillis() + 60_000).commit()
            }
            previous?.uncaughtException(thread, error)
        }
    }

    /** The report from the last run, or null if it ended normally. Call before starting the studio. */
    fun pending(context: Context): String? {
        val f = File(context.filesDir, FILE)
        if (f.exists()) return runCatching { f.readText() }.getOrNull()
        if (Build.VERSION.SDK_INT < 30) return null
        return runCatching { fromExitInfo(context) }.getOrNull()
    }

    fun clear(context: Context) {
        File(context.filesDir, FILE).delete()
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong(SEEN, System.currentTimeMillis()).apply()
    }

    @androidx.annotation.RequiresApi(30)
    private fun fromExitInfo(context: Context): String? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val seen = prefs.getLong(SEEN, 0L)
        val am = context.getSystemService(ActivityManager::class.java)
        val info = am.getHistoricalProcessExitReasons(context.packageName, 0, 5)
            .firstOrNull { it.timestamp > seen } ?: return null
        val bad = info.reason in setOf(
            ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE,
            ApplicationExitInfo.REASON_ANR, ApplicationExitInfo.REASON_INITIALIZATION_FAILURE,
            ApplicationExitInfo.REASON_SIGNALED, ApplicationExitInfo.REASON_LOW_MEMORY,
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE, ApplicationExitInfo.REASON_DEPENDENCY_DIED,
        )
        // Android clears apps that were already closed whenever it needs the memory: that is not a crash
        val trail = Trail.previous(context.filesDir)
        val cleared = info.reason == ApplicationExitInfo.REASON_LOW_MEMORY || info.reason == ApplicationExitInfo.REASON_SIGNALED
        if (!bad || (cleared && Trail.wasClosed(trail))) { prefs.edit().putLong(SEEN, info.timestamp).apply(); return null }
        val when_ = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(info.timestamp))
        return buildString {
            appendLine("Sajilo Live crash report")
            appendLine(header(context))
            appendLine("How the last run ended: ${reasonName(info.reason)} at $when_")
            appendLine("Memory used: ${info.rss / 1024} MB")
            appendLine("Status: ${info.status}  Description: ${info.description ?: "-"}")
            nativeHints(info)?.let { appendLine(); appendLine("Native details:"); appendLine(it) }
            appendLine()
            appendLine("Startup steps:")
            append(trail)
        }
    }

    /** Readable bits of the system's native crash record (library and function names). */
    @androidx.annotation.RequiresApi(30)
    private fun nativeHints(info: ApplicationExitInfo): String? {
        if (info.reason != ApplicationExitInfo.REASON_CRASH_NATIVE && info.reason != ApplicationExitInfo.REASON_ANR) return null
        val bytes = runCatching { info.traceInputStream?.use { it.readBytes() } }.getOrNull() ?: return null
        if (info.reason == ApplicationExitInfo.REASON_ANR) return String(bytes).lineSequence().take(80).joinToString("\n")
        val words = Regex("[\\x20-\\x7e]{5,}").findAll(String(bytes, Charsets.ISO_8859_1)).map { it.value.trim() }
        return words.filter { it.contains(".so") || it.contains("signal") || it.contains("abort", true) ||
                it.contains("SIG") || it.contains("Abort") || it.startsWith("_Z") || it.contains("::") || it.contains("assert") }
            .distinct().take(60).joinToString("\n")
    }

    @androidx.annotation.RequiresApi(30)
    private fun reasonName(r: Int) = when (r) {
        ApplicationExitInfo.REASON_CRASH -> "crash (Java/Kotlin)"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "crash (native code)"
        ApplicationExitInfo.REASON_ANR -> "not responding (ANR)"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "failed to start"
        ApplicationExitInfo.REASON_SIGNALED -> "killed by a signal"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "the phone ran out of memory"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "used too many resources"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "a dependency died"
        else -> "reason $r"
    }

    private fun header(context: Context): String {
        val v = runCatching { context.packageManager.getPackageInfo(context.packageName, 0) }.getOrNull()
        return "App ${v?.versionName} (${if (Build.VERSION.SDK_INT >= 28) v?.longVersionCode else @Suppress("DEPRECATION") v?.versionCode?.toLong()}) build ${BuildConfig.CI_BUILD}\n" +
            "Phone: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n" +
            "ABIs: ${Build.SUPPORTED_ABIS.joinToString()}"
    }
}
