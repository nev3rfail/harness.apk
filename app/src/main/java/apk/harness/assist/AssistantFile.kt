package apk.harness.assist

import java.io.File
import org.json.JSONObject

/** `noBackupFilesDir/assistant.json`. */
data class AssistantSettings(
    /** The app has asked for the microphone before. */
    val micAsked: Boolean = false,
)

/**
 * Whether a microphone request's answer means denied for good: denied with no
 * rationale after an earlier request. A first dialog closed without a choice
 * also gives no rationale, and is not taken as final.
 */
fun micBlocked(granted: Boolean, rationale: Boolean, askedBefore: Boolean): Boolean =
    !granted && !rationale && askedBefore

// VoiceInteractionSession's values, spelled here so this file runs on the JVM.
const val SHOW_WITH_ASSIST = 1
const val SHOW_WITH_SCREENSHOT = 2

/** What `setDisabledShowContext` is given outside a request: the screen's text comes with every summon, its picture only when asked. */
const val DISABLED_CONTEXT = SHOW_WITH_SCREENSHOT

fun encodeAssistant(settings: AssistantSettings): String =
    JSONObject().put("micAsked", settings.micAsked).toString()

/** Fields other than `micAsked` are ignored. */
fun decodeAssistant(text: String): AssistantSettings {
    val json = runCatching { JSONObject(text) }.getOrNull() ?: return AssistantSettings()
    return AssistantSettings(micAsked = json.opt("micAsked") == true)
}

fun readAssistant(file: File): AssistantSettings =
    runCatching { decodeAssistant(file.readText()) }.getOrDefault(AssistantSettings())

/** Written through a temporary file and a rename, so a reader sees the old file or the new one. */
fun writeAssistant(file: File, settings: AssistantSettings) {
    file.parentFile?.mkdirs()
    val temporary = File(file.parentFile, "${file.name}.tmp")
    temporary.writeText(encodeAssistant(settings))
    check(temporary.renameTo(file)) { "$temporary was not renamed over $file" }
}
