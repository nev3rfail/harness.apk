package apk.harness.assist

import android.app.ActivityManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.MessageQueue
import android.os.SystemClock
import android.util.Log
import java.io.File

/**
 * Initializes, ahead of the first summon, the classes a summon's first frame
 * loads, while the app runs unverified.
 *
 * A debuggable build, which every channel of this app is, can be left after an
 * install with no compiled or verified code (no `oat` directory beside its
 * APK) until the system's idle-time dexopt reaches it. ART then verifies each
 * class when it is first initialized, and the panel's first frame initializes
 * thousands: seconds on the main thread at a summon. Initialized here, they are
 * ready when a later summon asks for them.
 *
 * It adds no thread of its own: the main thread initializes them, as it would
 * at the summon, only earlier, and for a class a worker thread would otherwise
 * initialize first, the main thread now does. As at any first use, the main
 * thread can wait for a worker to finish a class it needs; the listed classes'
 * static initializers form no cycle a worker enters from the other side, and
 * the one that waits for the main thread (Compose's
 * `DefaultChoreographerFrameClock`) is only reached on it. It works only in the main
 * thread's idle moments, at most [BUDGET_MS] per moment plus the class in hand,
 * and only while no window of the app is on screen, so the app's own frames and
 * input are not held up by it. It stops when a summon shows the panel in the
 * session, whose own frame initializes what is left.
 *
 * The list is `assets/panel-classes.txt`, the app's classes a process had
 * loaded once a summon's first frame drew, recorded with
 * `scripts/panel-classes.py`. Loaded is more than initialized, so this also
 * initializes classes the summon only loaded. A name the app no longer has is
 * counted and skipped; a class whose initialization fails here is unusable for
 * the rest of the process, and is logged as such.
 */
fun warmPanel(context: Context) {
    if (warmState != WarmState.Idle) return
    warmState = WarmState.Done
    val apk = File(context.applicationInfo.sourceDir)
    if (File(apk.parentFile, "oat").isDirectory) return
    warmState = WarmState.Running
    val app = context.applicationContext
    val main = Handler(Looper.getMainLooper())
    val start = SystemClock.uptimeMillis()
    var names: List<String>? = null
    var next = 0
    var missing = 0
    var failed = 0
    var longest = 0L
    Looper.getMainLooper().queue.addIdleHandler(object : MessageQueue.IdleHandler {
        override fun queueIdle(): Boolean {
            if (warmState != WarmState.Running) {
                Log.i(TAG, "stopped warming the panel's classes at $next of ${names?.size}")
                return false
            }
            if (onScreen()) {
                // An idle handler runs once per idle moment; a message brings the next one.
                main.postDelayed({}, ON_SCREEN_RETRY_MS)
                return true
            }
            val list = names ?: runCatching { app.assets.open(CLASS_LIST).bufferedReader().readLines() }
                .onFailure { Log.w(TAG, "no class list to warm", it) }
                .getOrNull()
                ?.also { names = it }
                ?: run { warmState = WarmState.Done; return false }
            val began = SystemClock.uptimeMillis()
            while (next < list.size && SystemClock.uptimeMillis() - began < BUDGET_MS) {
                val name = list[next++]
                try {
                    Class.forName(name, true, app.classLoader)
                } catch (gone: ClassNotFoundException) {
                    missing++
                } catch (error: LinkageError) {
                    failed++
                    Log.e(TAG, "$name failed to initialize and is unusable in this process", error)
                }
            }
            longest = maxOf(longest, SystemClock.uptimeMillis() - began)
            if (next < list.size) {
                main.post {}
                return true
            }
            warmState = WarmState.Done
            Log.i(TAG, "initialized ${list.size - missing - failed} classes for the panel in " +
                "${SystemClock.uptimeMillis() - start} ms, at most $longest ms at a time; " +
                "$missing listed are gone, $failed failed")
            return false
        }
    })
}

/** A summon is showing the panel: its frame initializes what is left, and a warm-up not yet begun does not begin. */
fun stopWarmingPanel() {
    warmState = WarmState.Done
}

/** Whether a window of the app is on screen; a foreground service alone ranks between the two and is not. */
private fun onScreen(): Boolean {
    val importance = ActivityManager.RunningAppProcessInfo().also { ActivityManager.getMyMemoryState(it) }.importance
    return importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND ||
        importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
}

private enum class WarmState { Idle, Running, Done }

/** Main thread only. */
private var warmState = WarmState.Idle

private const val CLASS_LIST = "panel-classes.txt"
private const val BUDGET_MS = 8L
private const val ON_SCREEN_RETRY_MS = 1_000L
