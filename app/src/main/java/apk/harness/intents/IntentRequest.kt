package apk.harness.intents

import java.math.BigDecimal
import java.math.BigInteger
import org.json.JSONArray
import org.json.JSONObject

/**
 * `send_intent`'s request and answer, read and written off the device: every
 * refusal is a sentence the agent can act on, decided before an `Intent` exists.
 */

/** How the intent goes out, or, for [reads], which broadcast is read. */
enum class Mode(val word: String, val reads: Boolean = false) {
    Activity("activity"),
    /** Started for a result, which the call waits for. */
    ActivityResult("activity_result"),
    /** An ordered broadcast, whose result the call waits for. */
    Broadcast("broadcast"),
    Service("service"),
    ForegroundService("foreground_service"),
    /** The last broadcast the system keeps for the filter, answered at once. */
    Sticky("sticky", reads = true),
    /** The next broadcast matching the filter, waited for. */
    Receive("receive", reads = true),
}

/** A typed extra, as `am start`'s `--es`, `--ei` and the rest spell them. */
sealed interface Extra {
    data class Text(val value: String) : Extra
    data class IntValue(val value: Int) : Extra
    data class LongValue(val value: Long) : Extra
    data class FloatValue(val value: Float) : Extra
    data class DoubleValue(val value: Double) : Extra
    data class Flag(val value: Boolean) : Extra
    data class UriValue(val value: String) : Extra
    /** An absolute path, sent as a content URI with a grant. */
    data class FileValue(val path: String) : Extra
    /** `String[]`. */
    data class TextArray(val values: List<String>) : Extra
    /** `ArrayList<String>`. */
    data class TextList(val values: List<String>) : Extra
    data class IntArrayValue(val values: List<Int>) : Extra
    data class LongArrayValue(val values: List<Long>) : Extra
    /** `ArrayList<Uri>`. */
    data class UriList(val values: List<String>) : Extra
    /** `ArrayList<Uri>` of content URIs, each with a grant. */
    data class FileList(val paths: List<String>) : Extra
}

data class IntentRequest(
    val mode: Mode = Mode.Activity,
    val action: String? = null,
    val data: String? = null,
    /** An absolute path whose content URI becomes the data. */
    val dataFile: String? = null,
    val type: String? = null,
    val categories: List<String> = emptyList(),
    /** A reading mode's filter scheme, as `package`. */
    val dataScheme: String? = null,
    val packageName: String? = null,
    /** `package/class`, the class absolute or starting with `.`. */
    val component: String? = null,
    /** `Intent` field names, resolved on the device. */
    val flagNames: List<String> = emptyList(),
    val flagBits: Int = 0,
    val extras: Map<String, Extra> = emptyMap(),
    val chooser: Boolean = false,
    val grantWrite: Boolean = false,
    val timeoutSeconds: Int = DEFAULT_TIMEOUT_SECONDS,
) {
    /** Every path the intent carries, each to go out as a content URI with a grant. */
    val files: List<String>
        get() = listOfNotNull(dataFile) + extras.values.flatMap {
            when (it) {
                is Extra.FileValue -> listOf(it.path)
                is Extra.FileList -> it.paths
                else -> emptyList()
            }
        }
}

const val DEFAULT_TIMEOUT_SECONDS = 120
const val MAX_TIMEOUT_SECONDS = 3600

class IntentRefusal(reason: String) : Exception(reason)

/** Reads `send_intent`'s arguments, or says in a sentence why they are not a request. */
fun intentRequestOf(arguments: JSONObject): Result<IntentRequest> = try {
    Result.success(readRequest(arguments))
} catch (refused: IntentRefusal) {
    Result.failure(refused)
}

private fun readRequest(arguments: JSONObject): IntentRequest {
    val modeWord = text(arguments, "mode") ?: Mode.Activity.word
    val mode = Mode.entries.firstOrNull { it.word == modeWord }
        ?: refuse("no such mode: $modeWord. One of: ${Mode.entries.joinToString(", ") { it.word }}.")
    val data = text(arguments, "data")?.let { notFileUri(it, "data") }
    val dataFile = text(arguments, "data_file")?.let { absolute(it, "data_file") }
    if (data != null && dataFile != null) refuse("data and data_file are two ways to set the data; give one.")
    val component = text(arguments, "component")
    if (component != null && !component.contains('/')) refuse("component is package/class, as com.example/.Main: $component")
    if (component != null && (component.substringBefore('/').isBlank() || component.substringAfter('/').isBlank())) {
        refuse("component is package/class, as com.example/.Main: $component")
    }
    val chooser = arguments.optBoolean("chooser")
    if (chooser && mode != Mode.Activity && mode != Mode.ActivityResult) refuse("chooser is for an activity, not a ${mode.word}.")
    val (names, bits) = flagsOf(arguments.opt("flags"))
    val timeout = when (val given = arguments.opt("timeout_seconds")) {
        null, JSONObject.NULL -> DEFAULT_TIMEOUT_SECONDS
        is Number -> given.toInt().takeIf { it in 1..MAX_TIMEOUT_SECONDS && given.toDouble() == it.toDouble() }
            ?: refuse("timeout_seconds is a whole number from 1 to $MAX_TIMEOUT_SECONDS: $given")
        else -> refuse("timeout_seconds is a whole number from 1 to $MAX_TIMEOUT_SECONDS: $given")
    }
    val request = IntentRequest(
        mode = mode,
        action = text(arguments, "action"),
        data = data,
        dataFile = dataFile,
        type = text(arguments, "type"),
        categories = strings(arguments.opt("categories"), "categories"),
        dataScheme = text(arguments, "data_scheme"),
        packageName = text(arguments, "package"),
        component = component,
        flagNames = names,
        flagBits = bits,
        extras = extrasOf(arguments.opt("extras")),
        chooser = chooser,
        grantWrite = arguments.optBoolean("grant_write"),
        timeoutSeconds = timeout,
    )
    if (!mode.reads) {
        if (request.dataScheme != null) refuse("data_scheme filters a broadcast read in mode sticky or receive; a sent intent's data is data.")
        return request
    }
    if (request.action == null) refuse("mode ${mode.word} needs the action of the broadcast to read.")
    val sending = listOfNotNull(
        "data".takeIf { request.data != null },
        "data_file".takeIf { request.dataFile != null },
        "type".takeIf { request.type != null },
        "package".takeIf { request.packageName != null },
        "component".takeIf { request.component != null },
        "flags".takeIf { request.flagNames.isNotEmpty() || request.flagBits != 0 },
        "extras".takeIf { request.extras.isNotEmpty() },
        "chooser".takeIf { request.chooser },
        "grant_write".takeIf { request.grantWrite },
    )
    if (sending.isNotEmpty()) refuse(
        "${sending.joinToString(", ")} only go out with a sent intent; mode ${mode.word} reads a broadcast " +
            "by action, categories and data_scheme.",
    )
    return request
}

private fun text(arguments: JSONObject, name: String): String? = when (val value = arguments.opt(name)) {
    null, JSONObject.NULL -> null
    is String -> value.ifBlank { null }
    else -> refuse("$name is a string: $value")
}

private fun strings(value: Any?, name: String): List<String> = when (value) {
    null, JSONObject.NULL -> emptyList()
    is JSONArray -> (0 until value.length()).map { value.get(it) as? String ?: refuse("$name holds strings: ${value.get(it)}") }
    else -> refuse("$name is an array of strings: $value")
}

private fun absolute(path: String, name: String): String =
    if (path.startsWith("/")) path else refuse("$name is an absolute path: $path")

/** A `file://` URI throws on its way out of the app from targetSdk 24; a path goes as a content URI instead. */
private fun notFileUri(uri: String, name: String): String =
    if (uri.trimStart().startsWith("file:", ignoreCase = true)) {
        refuse("$name is a file:// URI: Android throws on one in the data or a share's stream, and another app cannot read this app's files by path. Give the path as data_file, or as a file or file_list extra, which go out as content:// URIs with a grant.")
    } else uri

/** Names and integers, or one of either. */
private fun flagsOf(value: Any?): Pair<List<String>, Int> {
    val items = when (value) {
        null, JSONObject.NULL -> return emptyList<String>() to 0
        is JSONArray -> (0 until value.length()).map { value.get(it) }
        else -> listOf(value)
    }
    var bits = 0
    val names = ArrayList<String>()
    for (item in items) when {
        item is String && FLAG_NAME.matches(item) -> names += item
        // Up to 32 bits, so 0x80000000 is accepted as written.
        else -> bits = bits or ((item as? Number)?.let(::whole)?.takeIf { it in Int.MIN_VALUE..0xFFFFFFFFL }?.toInt() ?: refuse(
            "a flag is an Intent constant's name, as FLAG_ACTIVITY_CLEAR_TOP, or a 32-bit integer: $item",
        ))

    }
    return names to bits
}

private val FLAG_NAME = Regex("FLAG_[A-Z0-9_]+")

private fun extrasOf(value: Any?): Map<String, Extra> = when (value) {
    null, JSONObject.NULL -> emptyMap()
    is JSONObject -> value.keys().asSequence().toList().sorted().associateWith { name -> extraOf(name, value.get(name)) }
    else -> refuse("extras is an object of names to values: $value")
}

/**
 * A plain value's type is read from JSON: a string, a boolean, a whole number
 * (int, or long past int's range), any other number (double), an array of
 * strings (`String[]`). Anything else is `{"type": ..., "value": ...}`.
 */
private fun extraOf(name: String, value: Any?): Extra = when (value) {
    is String -> Extra.Text(value)
    is Boolean -> Extra.Flag(value)
    is Number -> whole(value)?.let { if (it in Int.MIN_VALUE..Int.MAX_VALUE) Extra.IntValue(it.toInt()) else Extra.LongValue(it) }
        ?: Extra.DoubleValue(value.toDouble())
    is JSONArray -> Extra.TextArray(strings(value, "extras.$name"))
    is JSONObject -> typed(name, value)
    else -> refuse("extras.$name has no value.")
}

private fun typed(name: String, spec: JSONObject): Extra {
    val type = spec.opt("type") as? String
        ?: refuse("extras.$name is a plain value or {\"type\": ..., \"value\": ...}; nested bundles are not sent. Types: ${TYPES.joinToString(", ")}.")
    val value = spec.opt("value")
    if (value == null || value == JSONObject.NULL) refuse("extras.$name has no value.")
    fun wrong(): Nothing = refuse("extras.$name is not a $type: $value")
    fun number(): Number = when (value) {
        is Number -> value
        is String -> value.toBigDecimalOrNull() ?: wrong()
        else -> wrong()
    }
    fun long(): Long = whole(number()) ?: wrong()
    fun list(): List<Any?> = (value as? JSONArray)?.let { array -> (0 until array.length()).map { array.get(it) } } ?: wrong()
    fun texts(): List<String> = list().map { it as? String ?: wrong() }
    fun longs(): List<Long> = list().map { (it as? Number)?.let(::whole) ?: wrong() }
    return when (type) {
        "string" -> Extra.Text(value as? String ?: wrong())
        "int" -> Extra.IntValue(long().takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt() ?: wrong())
        "long" -> Extra.LongValue(long())
        "float" -> Extra.FloatValue(number().toFloat())
        "double" -> Extra.DoubleValue(number().toDouble())
        "boolean" -> Extra.Flag(
            when (value) {
                is Boolean -> value
                "true" -> true
                "false" -> false
                else -> wrong()
            },
        )
        "uri" -> Extra.UriValue(notFileUri(value as? String ?: wrong(), "extras.$name"))
        "file" -> Extra.FileValue(absolute(value as? String ?: wrong(), "extras.$name"))
        "string_array" -> Extra.TextArray(texts())
        "string_list" -> Extra.TextList(texts())
        "int_array" -> Extra.IntArrayValue(longs().map { if (it in Int.MIN_VALUE..Int.MAX_VALUE) it.toInt() else wrong() })
        "long_array" -> Extra.LongArrayValue(longs())
        "uri_list" -> Extra.UriList(texts().map { notFileUri(it, "extras.$name") })
        "file_list" -> Extra.FileList(texts().map { absolute(it, "extras.$name") })
        else -> refuse("extras.$name has no type $type. Types: ${TYPES.joinToString(", ")}.")
    }
}

private val TYPES = listOf(
    "string", "int", "long", "float", "double", "boolean", "uri", "file",
    "string_array", "string_list", "int_array", "long_array", "uri_list", "file_list",
)

/** [value] as a Long when it is a whole number in Long's range, else null. */
private fun whole(value: Number): Long? = when (value) {
    is Int, is Long, is Short, is Byte -> value.toLong()
    is BigInteger -> if (value.bitLength() < 64) value.toLong() else null
    is BigDecimal -> runCatching { value.longValueExact() }.getOrNull()
    else -> value.toDouble().let { if (it == Math.rint(it) && !it.isInfinite() && it >= -9.223372036854775807E18 && it < 9.223372036854775807E18) it.toLong() else null }
}

private fun refuse(reason: String): Nothing = throw IntentRefusal(reason)

/** What came back from an activity started for a result, in plain values. */
data class IntentReply(
    val code: Int,
    val action: String? = null,
    val data: String? = null,
    val type: String? = null,
    /** Values as [jsonValue] takes them: a nested bundle is a map. */
    val extras: Map<String, Any?> = emptyMap(),
    /** The clip items, each its URI or text. */
    val clip: List<String> = emptyList(),
    val content: List<Content> = emptyList(),
)

/**
 * A `content://` URI from a reply, read while the grant that came with it was
 * held: [file] its bytes copied, [rows] what a query on it answered, [problem]
 * why either failed.
 */
data class Content(
    val uri: String,
    val file: String? = null,
    val rows: List<Map<String, Any?>> = emptyList(),
    val problem: String? = null,
)

/** What became of a sent intent. */
sealed interface IntentOutcome {
    /** Started; [what] names the app or the component. [unseen]: an activity started while the app was not on screen. */
    data class Started(val what: String, val unseen: Boolean = false) : IntentOutcome
    data object NoHandler : IntentOutcome
    data class Failed(val reason: String) : IntentOutcome
    /** The activity that waits for the result never came up. */
    data object NotShown : IntentOutcome
    data class TimedOut(val seconds: Int, val broadcast: Boolean = false) : IntentOutcome
    data class Replied(val reply: IntentReply) : IntentOutcome
    data class Broadcast(val code: Int, val data: String?, val extras: Map<String, Any?>) : IntentOutcome
    /** A broadcast read by mode sticky or receive. */
    data class Received(val intent: ReceivedIntent) : IntentOutcome
    /** Nothing kept for a sticky read of [action]. */
    data class NoSticky(val action: String) : IntentOutcome
    /** Nothing for [action] within the receive's [seconds]. */
    data class NothingReceived(val action: String, val seconds: Int) : IntentOutcome
}

/** A broadcast that was read, in plain values; [extras] as [jsonValue] takes them. */
data class ReceivedIntent(
    val action: String? = null,
    val data: String? = null,
    val categories: List<String> = emptyList(),
    val extras: Map<String, Any?> = emptyMap(),
)

const val RESULT_OK = -1
const val RESULT_CANCELED = 0

const val UNSEEN = ". The app was neither on screen nor the phone's assistant, so Android may have dropped " +
    "the start: it may not have opened."

const val CANCELED_NOTE = "Canceled with nothing returned: the operator backed out, or the app gives no result to this intent."

/** The answer's text, and whether it is an error. */
fun answerOf(outcome: IntentOutcome): Pair<String, Boolean> = when (outcome) {
    is IntentOutcome.Started -> "Started ${outcome.what}" + (if (outcome.unseen) UNSEEN else "") to false
    IntentOutcome.NoHandler -> "Nothing on this device handles that intent." to true
    is IntentOutcome.Failed -> outcome.reason to true
    IntentOutcome.NotShown -> ("The activity that waits for the result did not come up within 5 s: the start was " +
        "blocked or delayed. From Android 10 an app starts activities from the background only while it is on " +
        "screen or is the phone's assistant.") to true
    is IntentOutcome.TimedOut ->
        if (outcome.broadcast) "No receiver finished the broadcast within ${outcome.seconds} s." to true
        else ("No result within ${outcome.seconds} s. The app may still be open; " +
            "a result it gives later is dropped.") to true
    is IntentOutcome.Replied -> replyJson(outcome.reply).toString(2) to false
    is IntentOutcome.Broadcast -> JSONObject()
        .put("result_code", outcome.code)
        .putOpt("result_data", outcome.data)
        .put("result_extras", jsonValue(outcome.extras))
        .toString(2) to false
    is IntentOutcome.Received -> receivedJson(outcome.intent).toString(2) to false
    is IntentOutcome.NoSticky -> ("No sticky broadcast is kept for ${outcome.action}: it is not sticky, or nothing has " +
        "sent it since the phone started, or the kept one does not match categories or data_scheme (a broadcast " +
        "with data matches only its data_scheme). Mode receive waits for the next one.") to true
    is IntentOutcome.NothingReceived -> ("No ${outcome.action} broadcast within ${outcome.seconds} s. A broadcast " +
        "with data, as package:<name> for a package event, matches only when data_scheme names its scheme.") to true
}

fun receivedJson(intent: ReceivedIntent): JSONObject = JSONObject()
    .putOpt("action", intent.action)
    .putOpt("data", intent.data)
    .apply { if (intent.categories.isNotEmpty()) put("categories", JSONArray(intent.categories)) }
    .put("extras", jsonValue(intent.extras))

fun replyJson(reply: IntentReply): JSONObject {
    val json = JSONObject().put(
        "result",
        when (reply.code) {
            RESULT_OK -> "ok"
            RESULT_CANCELED -> "canceled"
            else -> reply.code
        },
    )
    json.putOpt("action", reply.action).putOpt("data", reply.data).putOpt("type", reply.type)
    if (reply.extras.isNotEmpty()) json.put("extras", jsonValue(reply.extras))
    if (reply.clip.isNotEmpty()) json.put("clip", JSONArray(reply.clip))
    if (reply.content.isNotEmpty()) json.put(
        "content",
        JSONArray(
            reply.content.map {
                JSONObject().put("uri", it.uri).putOpt("file", it.file).putOpt("problem", it.problem)
                    .apply { if (it.rows.isNotEmpty()) put("rows", jsonValue(it.rows)) }
            },
        ),
    )
    val empty = reply.data == null && reply.extras.isEmpty() && reply.clip.isEmpty()
    if (reply.code == RESULT_CANCELED && empty) json.put("note", CANCELED_NOTE)
    return json
}

/**
 * [value] as JSON: maps as objects, collections and arrays as arrays, strings,
 * booleans and finite numbers as themselves, anything else as its text.
 */
fun jsonValue(value: Any?): Any = when (value) {
    null -> JSONObject.NULL
    is String, is Boolean, is Int, is Long, is Short, is Byte -> value
    is Float -> if (value.isFinite()) value.toDouble() else value.toString()
    is Double -> if (value.isFinite()) value else value.toString()
    is Char, is CharSequence -> value.toString()
    is Map<*, *> -> JSONObject().apply { value.forEach { (k, v) -> put(k.toString(), jsonValue(v)) } }
    is Iterable<*> -> JSONArray(value.map(::jsonValue))
    is Array<*> -> JSONArray(value.map(::jsonValue))
    is IntArray -> JSONArray(value.toList())
    is LongArray -> JSONArray(value.toList())
    is BooleanArray -> JSONArray(value.toList())
    is ByteArray -> JSONArray(value.toList())
    is ShortArray -> JSONArray(value.toList())
    is CharArray -> String(value)
    is FloatArray -> JSONArray(value.map(::jsonValue))
    is DoubleArray -> JSONArray(value.map(::jsonValue))
    else -> value.toString()
}
