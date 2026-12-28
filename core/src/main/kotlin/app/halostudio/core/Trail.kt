package app.halostudio.core

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * A short log of startup steps written straight to a file, so that when the app is killed
 * (including by a crash in native code) the next launch can show the last step it reached.
 */
object Trail {
    @Volatile private var file: File? = null
    private val time = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    /** Call once per process. Keeps the previous run's trail as [previous]. */
    fun init(dir: File) {
        val f = File(dir, "trail.txt")
        val prev = File(dir, "trail-prev.txt")
        runCatching { if (f.exists()) { prev.delete(); f.renameTo(prev) } }
        file = f
    }

    fun previous(dir: File): String = runCatching { File(dir, "trail-prev.txt").readText() }.getOrDefault("")
    fun current(): String = runCatching { file?.readText() ?: "" }.getOrDefault("")

    /** True when that run had already been closed by the user, so whatever ended it later was not a crash. */
    fun wasClosed(trail: String): Boolean {
        val stopped = trail.lastIndexOf("] $STOPPED")
        return stopped >= 0 && stopped > trail.lastIndexOf("] $STARTED")
    }

    const val STARTED = "Studio started"
    const val STOPPED = "Studio stopped"

    fun mark(step: String) {
        val f = file ?: return
        val line = synchronized(time) { time.format(Date()) } + " [" + Thread.currentThread().name + "] " + step + "\n"
        runCatching { if (f.length() < 64_000) f.appendText(line) }
    }
}
