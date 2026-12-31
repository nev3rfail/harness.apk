package apk.harness.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.location.LocationListenerCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.location.LocationRequestCompat
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

private val PERMISSIONS = arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)

/** One prompt at a time: a call that comes while one is up waits for its answer. */
private val asking = Mutex()

/**
 * The Android half of `get_location`: asks for the permission when neither
 * location permission is held, then for one fix within [timeoutSeconds], and
 * falls back on the newest fix Android already had.
 */
suspend fun locate(context: Context, timeoutSeconds: Int): LocationOutcome {
    if (!granted(context)) asking.withLock { if (granted(context)) null else ask(context) }?.let { return it }
    val manager = context.getSystemService(LocationManager::class.java)
    if (!LocationManagerCompat.isLocationEnabled(manager)) return LocationOutcome.Off
    val providers = providersToAsk(manager.getProviders(true))
    val current = withTimeoutOrNull(timeoutSeconds * 1000L) { firstFix(manager, providers) }
        ?: return outcomeAfter(null, lastKnown(manager), timeoutSeconds)
    return outcomeAfter(fixOf(current), emptyList(), timeoutSeconds)
}

private fun lastKnown(manager: LocationManager): List<Fix> = manager.allProviders.mapNotNull { provider ->
    try {
        manager.getLastKnownLocation(provider)?.let(::fixOf)
    } catch (refused: SecurityException) {
        // A provider the permission held does not cover.
        null
    } catch (gone: IllegalArgumentException) {
        null
    }
}

private fun granted(context: Context) =
    PERMISSIONS.any { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

/** Shows Android's prompt through [LocationPermissionActivity]: null when it was allowed, else why not. */
private suspend fun ask(context: Context): LocationOutcome? {
    val waiter = LocationPermissionActivity.Waiter()
    LocationPermissionActivity.waiter = waiter
    try {
        context.startActivity(
            // A task of its own every time: a prompt an earlier call gave up on is cleared with its task.
            Intent(context, LocationPermissionActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        )
        // Given up on only if the activity has not claimed the call by then.
        val shown = withTimeoutOrNull(SHOWN_WAIT) { waiter.shown.await() } != null ||
            !waiter.shown.completeExceptionally(CancellationException("not shown"))
        if (!shown) return LocationOutcome.NotShown
        return when (withTimeoutOrNull(ANSWER_WAIT) { waiter.answer.await() }) {
            true -> null
            false -> LocationOutcome.Denied(context.packageName)
            null -> LocationOutcome.Unanswered
        }
    } finally {
        LocationPermissionActivity.waiter = null
    }
}

/**
 * The first fix any of [providers] gives, waiting as long as the caller's
 * timeout: a listener per provider (one listener asked again replaces its
 * earlier request), each removed when the first fix comes or the wait ends.
 * Null at once when no provider takes the request.
 *
 * Lint reads removeUpdates as needing the permission; it does not, and the
 * request that does is in a SecurityException handler.
 */
@SuppressLint("MissingPermission")
private suspend fun firstFix(manager: LocationManager, providers: List<String>): Location? =
    suspendCancellableCoroutine { waiting ->
        val answered = AtomicBoolean(false)
        val listeners = mutableListOf<LocationListenerCompat>()
        fun removeAll() = synchronized(listeners) { listeners.toList() }
            .forEach { LocationManagerCompat.removeUpdates(manager, it) }
        // High accuracy: at the default, balanced, fused answers from Wi-Fi and
        // cells alone and never turns GPS on.
        val request = LocationRequestCompat.Builder(0).setQuality(LocationRequestCompat.QUALITY_HIGH_ACCURACY).build()
        for (provider in providers) {
            val listener = LocationListenerCompat { location ->
                if (answered.compareAndSet(false, true)) {
                    removeAll()
                    waiting.resume(location)
                }
            }
            try {
                synchronized(listeners) { listeners += listener }
                LocationManagerCompat.requestLocationUpdates(manager, provider, request, Runnable::run, listener)
            } catch (refused: SecurityException) {
                // A provider the permission held does not cover, as gps with coarse alone below Android 12.
                synchronized(listeners) { listeners -= listener }
            } catch (gone: IllegalArgumentException) {
                // A provider that went away between listing and asking.
                synchronized(listeners) { listeners -= listener }
            }
        }
        // A fix that came while later providers were still being asked left those registered.
        if (answered.get()) removeAll()
        waiting.invokeOnCancellation { removeAll() }
        if (synchronized(listeners) { listeners.isEmpty() } && answered.compareAndSet(false, true)) waiting.resume(null)
    }

private fun fixOf(location: Location) = Fix(
    latitude = location.latitude,
    longitude = location.longitude,
    accuracyMetres = location.accuracy.takeIf { location.hasAccuracy() },
    altitudeMetres = location.altitude.takeIf { location.hasAltitude() },
    provider = location.provider.orEmpty(),
    timeMillis = location.time,
    ageMillis = ((SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos) / 1_000_000).coerceAtLeast(0),
)

private const val SHOWN_WAIT = 5_000L
private const val ANSWER_WAIT = 120_000L

/**
 * Asks for the location permission on a tool call's behalf, and hands the
 * answer back. In a task of its own, as `intents.ResultActivity`: the call
 * arrives with `MainActivity`'s context, which may be in the background.
 */
class LocationPermissionActivity : ComponentActivity() {
    /** One call's wait: [shown] when this activity came up, [answer] when the prompt was answered (null: left). */
    class Waiter {
        val shown = CompletableDeferred<Unit>()
        val answer = CompletableDeferred<Boolean?>()
    }

    companion object {
        /** The call waiting, while there is one. */
        @Volatile var waiter: Waiter? = null
    }

    private var claimed: Waiter? = null

    private val request = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        // Empty when the request was interrupted rather than answered.
        claimed?.answer?.complete(if (result.isEmpty()) null else result.values.any { it })
        finishAndRemoveTask()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        claimed = waiter
        // A recreation keeps the prompt in flight; its answer comes to this instance.
        if (savedInstanceState != null) return
        // A call that has stopped waiting for this activity is not asked for.
        if (claimed?.shown?.complete(Unit) != true) return finishAndRemoveTask()
        request.launch(PERMISSIONS)
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations && claimed?.answer?.complete(null) == true) {
            // With the task: a prompt left in it would take the next call's start,
            // and its answer would reach no one.
            finishAndRemoveTask()
        }
    }
}
