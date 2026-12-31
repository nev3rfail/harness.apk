package apk.harness.location

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import org.json.JSONObject

/**
 * `get_location`'s request and answer, read and written off the device. The
 * Android half, which asks for the permission and the fix, is [locate].
 */
data class Fix(
    val latitude: Double,
    val longitude: Double,
    val accuracyMetres: Float?,
    val altitudeMetres: Double?,
    val provider: String,
    /** UTC, from the fix. */
    val timeMillis: Long,
    /** From the fix's elapsed-realtime stamp, so a wrong wall clock leaves it right. */
    val ageMillis: Long,
)

sealed interface LocationOutcome {
    /** [fresh] is a fix asked for by this call; otherwise the newest one Android already had. */
    data class Found(val fix: Fix, val fresh: Boolean) : LocationOutcome
    data object Off : LocationOutcome
    data class Denied(val packageName: String) : LocationOutcome
    /** The permission activity did not come up: a start from the background, blocked. */
    data object NotShown : LocationOutcome
    data object Unanswered : LocationOutcome
    data class NoFix(val seconds: Int) : LocationOutcome
}

private const val DEFAULT_TIMEOUT_SECONDS = 30
private const val MAX_TIMEOUT_SECONDS = 120

/** Reads `timeout_seconds`, or says in a sentence why it is not one. */
fun timeoutOf(arguments: JSONObject): Result<Int> = when (val given = arguments.opt("timeout_seconds")) {
    null, JSONObject.NULL -> Result.success(DEFAULT_TIMEOUT_SECONDS)
    is Number -> given.toInt().takeIf { it in 1..MAX_TIMEOUT_SECONDS && given.toDouble() == it.toDouble() }
        ?.let { Result.success(it) }
    else -> null
} ?: Result.failure(IllegalArgumentException(
    "timeout_seconds is a whole number from 1 to $MAX_TIMEOUT_SECONDS: ${arguments.opt("timeout_seconds")}"
))

/** `fused` alone where the device has it, since it already combines the others; otherwise `gps` and `network`. */
fun providersToAsk(enabled: List<String>): List<String> =
    if (FUSED in enabled) listOf(FUSED) else enabled.filter { it == GPS || it == NETWORK }

/** The fix this call got, or else the newest one Android had before it. */
fun outcomeAfter(current: Fix?, lastKnown: List<Fix>, timeoutSeconds: Int): LocationOutcome =
    current?.let { LocationOutcome.Found(it, fresh = true) }
        ?: lastKnown.minByOrNull { it.ageMillis }?.let { LocationOutcome.Found(it, fresh = false) }
        ?: LocationOutcome.NoFix(timeoutSeconds)

/** The text the agent reads, and whether it is an error. */
fun locationAnswerOf(outcome: LocationOutcome): Pair<String, Boolean> = when (outcome) {
    is LocationOutcome.Found -> fixJson(outcome.fix, outcome.fresh).toString(2) to false
    LocationOutcome.Off -> ("Location is off on the phone. Ask the operator to turn it on, or open the setting with " +
        "send_intent {\"action\":\"android.settings.LOCATION_SOURCE_SETTINGS\"}, then call again.") to true
    is LocationOutcome.Denied -> ("The location permission was not given. Where the operator saw no prompt, Android " +
        "no longer asks: open the app's settings with send_intent " +
        "{\"action\":\"android.settings.APPLICATION_DETAILS_SETTINGS\",\"data\":\"package:${outcome.packageName}\"} " +
        "and ask the operator to allow Location, then call again.") to true
    LocationOutcome.NotShown -> ("The location permission is not granted, and its prompt did not come up within 5 s: " +
        "the start was blocked or delayed. From Android 10 an app starts activities only while it is on screen or " +
        "is the phone's assistant. Ask the operator to open the app if it is not on screen, then call again.") to true
    LocationOutcome.Unanswered -> ("The operator left the location prompt without answering. " +
        "Call again to ask once more.") to true
    is LocationOutcome.NoFix -> ("No position within ${outcome.seconds} s, and none known from before. Indoors GPS " +
        "may find none: call again with a longer timeout_seconds, or ask the operator where they are.") to true
}

private fun fixJson(fix: Fix, fresh: Boolean): JSONObject = JSONObject()
    .put("latitude", fix.latitude)
    .put("longitude", fix.longitude)
    .putOpt("accuracy_m", fix.accuracyMetres?.toDouble())
    .putOpt("altitude_m", fix.altitudeMetres)
    .put("provider", fix.provider)
    .put("time", utc(fix.timeMillis))
    .put("age_seconds", fix.ageMillis / 1000)
    .put("fresh", fresh)

/** [millis] as a UTC time, to the second. */
fun utc(millis: Long): String =
    SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT)
        .apply { timeZone = TimeZone.getTimeZone("UTC") }
        .format(Date(millis))

// LocationManager's names; FUSED_PROVIDER is API 31.
const val FUSED = "fused"
const val GPS = "gps"
const val NETWORK = "network"
