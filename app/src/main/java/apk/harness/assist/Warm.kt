package apk.harness.assist

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.MessageQueue
import android.os.SystemClock
import android.util.Log
import java.io.File

/**
 * Initializes the classes a summon's first frame loads, ahead of the
 * summon, while the app runs unverified.
 *
 * A debuggable build, which every channel of this app is, can be left after an
 * install with no compiled or verified code (no `oat` directory beside its
 * APK) until the system's idle-time dexopt reaches it. ART then verifies each
 * class when it is first initialized, and the panel's first frame initializes
 * thousands: seconds on the main thread at a summon. Done here, on the main
 * thread while it is idle, that work is finished before a later summon asks
 * for it.
 *
 * On the main thread, one class at a time, so no class's initialization waits
 * on another thread's, and a static initializer runs where it would anyway.
 * [CHUNK] classes per idle moment, so anything the main thread is asked to do
 * goes first. The list is `assets/panel-classes.txt`, recorded from a summon
 * with `scripts/panel-classes.py`; a name it holds that the app no longer has
 * is skipped.
 */
fun warmPanel(context: Context) {
    if (warmed) return
    warmed = true
    val apk = File(context.applicationInfo.sourceDir)
    if (File(apk.parentFile, "oat").isDirectory) return
    val names = runCatching { context.assets.open(CLASS_LIST).bufferedReader().readLines() }
        .onFailure { Log.w(TAG, "no class list to warm", it) }
        .getOrNull() ?: return
    val loader = context.classLoader
    val main = Handler(Looper.getMainLooper())
    val start = SystemClock.uptimeMillis()
    var next = 0
    Looper.getMainLooper().queue.addIdleHandler(object : MessageQueue.IdleHandler {
        override fun queueIdle(): Boolean {
            val end = minOf(next + CHUNK, names.size)
            while (next < end) runCatching { Class.forName(names[next++], true, loader) }
            if (next < names.size) {
                // An idle handler runs once per idle moment; a message ends this one.
                main.post {}
                return true
            }
            Log.i(TAG, "initialized ${names.size} classes for the panel in ${SystemClock.uptimeMillis() - start} ms")
            return false
        }
    })
}

/** Main thread only. */
private var warmed = false

private const val CLASS_LIST = "panel-classes.txt"
private const val CHUNK = 40
