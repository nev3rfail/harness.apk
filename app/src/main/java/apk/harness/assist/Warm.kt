package apk.harness.assist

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
 * The work runs on the main thread, so this code never holds one class's
 * initialization while waiting on another thread to finish its own; the main
 * thread can still wait for a class another thread is initializing, as it can
 * at any first use. It runs in the main thread's idle moments, for at most
 * [BUDGET_MS] at a time, so a message already queued goes first and a frame
 * arriving meanwhile waits at most that long and the class in hand. It stops
 * when a summon shows the panel, whose own frame initializes what is left.
 *
 * The list is `assets/panel-classes.txt`, the app's classes a process had
 * loaded once a summon's first frame drew, recorded with
 * `scripts/panel-classes.py`. Loaded is more than initialized, so this also
 * initializes classes the summon only loaded. A name the app no longer has is
 * counted and skipped.
 */
fun warmPanel(context: Context) {
    if (warmState != WarmState.Idle) return
    warmState = WarmState.Done
    val apk = File(context.applicationInfo.sourceDir)
    if (File(apk.parentFile, "oat").isDirectory) return
    val names = runCatching { context.assets.open(CLASS_LIST).bufferedReader().readLines() }
        .onFailure { Log.w(TAG, "no class list to warm", it) }
        .getOrNull() ?: return
    warmState = WarmState.Running
    val loader = context.classLoader
    val main = Handler(Looper.getMainLooper())
    val start = SystemClock.uptimeMillis()
    var next = 0
    var missing = 0
    var failed = 0
    Looper.getMainLooper().queue.addIdleHandler(object : MessageQueue.IdleHandler {
        override fun queueIdle(): Boolean {
            if (warmState != WarmState.Running) {
                Log.i(TAG, "stopped warming the panel's classes at $next of ${names.size}")
                return false
            }
            val began = SystemClock.uptimeMillis()
            while (next < names.size && SystemClock.uptimeMillis() - began < BUDGET_MS) {
                val name = names[next++]
                try {
                    Class.forName(name, true, loader)
                } catch (gone: ClassNotFoundException) {
                    missing++
                } catch (error: LinkageError) {
                    failed++
                    Log.w(TAG, "$name did not initialize", error)
                }
            }
            if (next < names.size) {
                // An idle handler runs once per idle moment; a message ends this one.
                main.post {}
                return true
            }
            warmState = WarmState.Done
            Log.i(TAG, "initialized ${names.size - missing - failed} classes for the panel in ${SystemClock.uptimeMillis() - start} ms; $missing listed are gone, $failed failed")
            return false
        }
    })
}

/** A summon is showing the panel: what is left, its frame initializes itself; a warm-up not yet begun does not begin. */
fun stopWarmingPanel() {
    warmState = WarmState.Done
}

private enum class WarmState { Idle, Running, Done }

/** Main thread only. */
private var warmState = WarmState.Idle

private const val CLASS_LIST = "panel-classes.txt"
private const val BUDGET_MS = 8L
