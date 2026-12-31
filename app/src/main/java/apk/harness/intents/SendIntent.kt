package apk.harness.intents

import android.app.Activity
import android.app.ActivityManager
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.database.Cursor
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.view.WindowManager
import apk.harness.assist.holdsAssistant
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The Android half of `send_intent`: the [Intent] a request becomes, and its
 * sending in each [Mode], or the broadcast a reading mode reads. What a reply
 * holds is read under [replies], one directory per call.
 */
suspend fun send(context: Context, request: IntentRequest, replies: File): IntentOutcome {
    var created = emptyList<File>()
    val outcome = try {
        val built = build(context, request)
        created = built.created
        dispatch(context, request, built, replies)
    } catch (refused: IntentRefusal) {
        IntentOutcome.Failed(refused.message!!)
    } catch (bad: IllegalArgumentException) {
        IntentOutcome.Failed("that intent cannot be built: ${bad.message}")
    }
    // A file made empty for an app to write goes again, still empty, when
    // nothing took the intent or its result was not ok. After a timeout, or a
    // call cancelled mid-wait, the app may still be writing it, so it stays.
    val writing = outcome is IntentOutcome.Started || outcome is IntentOutcome.TimedOut ||
        (outcome is IntentOutcome.Replied && outcome.reply.code == RESULT_OK)
    if (!writing) created.filter { it.length() == 0L }.forEach { it.delete() }
    return outcome
}

private suspend fun dispatch(context: Context, request: IntentRequest, built: Built, replies: File): IntentOutcome = try {
    when (request.mode) {
        Mode.Activity -> startActivity(context, built.intent, request.chooser)
        Mode.ActivityResult -> startForResult(context, built.intent, request, File(replies, UUID.randomUUID().toString()))
        Mode.Broadcast -> {
            val revoke = grantNamed(context, built, request)
            try {
                broadcast(context, built.intent, request.timeoutSeconds, replies)
            } finally {
                revoke()
            }
        }
        Mode.Service, Mode.ForegroundService -> {
            grantNamed(context, built, request)
            val started = if (request.mode == Mode.ForegroundService && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(built.intent)
            } else context.startService(built.intent)
            started?.let { IntentOutcome.Started(it.flattenToShortString()) } ?: IntentOutcome.NoHandler
        }
        Mode.Sticky, Mode.Receive -> read(context, request, File(replies, UUID.randomUUID().toString()))
    }
} catch (refused: IntentRefusal) {
    IntentOutcome.Failed(refused.message!!)
} catch (notFound: ActivityNotFoundException) {
    IntentOutcome.NoHandler
} catch (refused: SecurityException) {
    IntentOutcome.Failed("the system refused it: ${refused.message}")
} catch (bad: IllegalArgumentException) {
    IntentOutcome.Failed("that intent cannot be sent: ${bad.message}")
} catch (cancelled: CancellationException) {
    // An IllegalStateException too; the call ending is not an answer.
    throw cancelled
} catch (state: IllegalStateException) {
    // A service of an app in the background, from Android 8.
    IntentOutcome.Failed("the system refused it: ${state.message}")
} catch (other: RuntimeException) {
    // An extra too large for a transaction, and whatever else the platform
    // throws; the call answers rather than leaving the agent waiting.
    IntentOutcome.Failed("that intent was not sent: $other")
}

/** A request as an [Intent], with the content URIs of the files it carries and the files made empty for it. */
private class Built(val intent: Intent, val uris: List<Uri>, val created: List<File>)

private fun build(context: Context, request: IntentRequest): Built {
    // With a write grant a `file` extra may be one to be written, as a camera's
    // output: one that does not exist yet is made empty once the request has
    // been read whole. A missing data file or list entry is a mistyped path.
    val outputs = request.extras.values.filterIsInstance<Extra.FileValue>().map { File(it.path).normalize().path }.toSet()
    // Each path once, as File spells it, so one file written two ways is one file.
    val paths = request.files.map { File(it).normalize().path }.distinct()
    val toCreate = paths.map(::File).filter { file ->
        if (file.isFile && file.canRead()) return@filter false
        if (request.grantWrite && file.path in outputs && !file.exists() && file.parentFile?.canWrite() == true) return@filter true
        throw IntentRefusal("this app cannot read the file ${file.path}")
    }
    val uris = paths.associateWith {
        FileProvider.getUriForFile(context, "${context.packageName}.files", File(it))
    }
    val intent = Intent()
    request.action?.let { intent.action = it }
    val data = request.dataFile?.let { uris.getValue(File(it).normalize().path) } ?: request.data?.let(Uri::parse)
    when {
        data != null && request.type != null -> intent.setDataAndType(data, request.type)
        data != null -> intent.data = data
        request.type != null -> intent.type = request.type
    }
    request.categories.forEach { intent.addCategory(it) }
    request.packageName?.let { intent.setPackage(it) }
    request.component?.let {
        intent.component = ComponentName.unflattenFromString(it) ?: throw IntentRefusal("component is package/class: $it")
    }
    intent.addFlags(request.flagNames.fold(request.flagBits) { bits, name -> bits or flag(name) })
    for ((name, extra) in request.extras) when (extra) {
        is Extra.Text -> intent.putExtra(name, extra.value)
        is Extra.IntValue -> intent.putExtra(name, extra.value)
        is Extra.LongValue -> intent.putExtra(name, extra.value)
        is Extra.FloatValue -> intent.putExtra(name, extra.value)
        is Extra.DoubleValue -> intent.putExtra(name, extra.value)
        is Extra.Flag -> intent.putExtra(name, extra.value)
        is Extra.UriValue -> intent.putExtra(name, Uri.parse(extra.value))
        is Extra.FileValue -> intent.putExtra(name, uris.getValue(File(extra.path).normalize().path))
        is Extra.TextArray -> intent.putExtra(name, extra.values.toTypedArray())
        is Extra.TextList -> intent.putStringArrayListExtra(name, ArrayList(extra.values))
        is Extra.IntArrayValue -> intent.putExtra(name, extra.values.toIntArray())
        is Extra.LongArrayValue -> intent.putExtra(name, extra.values.toLongArray())
        is Extra.UriList -> intent.putParcelableArrayListExtra(name, ArrayList(extra.values.map(Uri::parse)))
        is Extra.FileList -> intent.putParcelableArrayListExtra(name, ArrayList(extra.paths.map { uris.getValue(File(it).normalize().path) }))
    }
    // The grant flags cover the data and the clip, so every file goes in the
    // clip too: a URI only in an extra would reach the other app ungranted.
    if (uris.isNotEmpty()) {
        val clip = ClipData.newRawUri(null, uris.values.first())
        uris.values.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
        intent.clipData = clip
        intent.addFlags(
            Intent.FLAG_GRANT_READ_URI_PERMISSION or if (request.grantWrite) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0,
        )
    }
    val created = toCreate.filter { runCatching { it.createNewFile() }.getOrDefault(false) }
    if (created.size < toCreate.size) {
        created.forEach { it.delete() }
        throw IntentRefusal("this app cannot create ${toCreate.first { it !in created }.path}")
    }
    return Built(intent, uris.values.toList(), created)
}

private fun flag(name: String): Int =
    runCatching { Intent::class.java.getField(name).getInt(null) }.getOrNull()
        ?: throw IntentRefusal("Intent has no flag $name")

/**
 * A broadcast or a service aimed at a package gets each file granted to it by
 * name as well, since a receiver gets no grant from the intent's flags. Such a
 * grant lasts until it is revoked or the phone restarts: a broadcast revokes it
 * through what this returns once it has ended; a service, whose end the app
 * never learns, keeps it.
 */
private fun grantNamed(context: Context, built: Built, request: IntentRequest): () -> Unit {
    val target = request.packageName ?: request.component?.substringBefore('/') ?: return {}
    val mode = Intent.FLAG_GRANT_READ_URI_PERMISSION or if (request.grantWrite) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0
    built.uris.forEach { context.grantUriPermission(target, it, mode) }
    // Below Android 8 a revoke names no package and would take every app's grant on the file.
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return {}
    return { built.uris.forEach { context.revokeUriPermission(target, it, mode) } }
}

/** What would take [intent], as its label and package; the system's own picker when several would. */
private fun resolved(context: Context, intent: Intent): String? {
    val packages = context.packageManager
    val info = packages.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY) ?: return null
    val name = info.activityInfo.packageName
    return if (name == "android") "the system's app picker" else "${info.loadLabel(packages)} ($name)"
}

private fun startActivity(context: Context, intent: Intent, chooser: Boolean): IntentOutcome {
    val what = if (chooser) "the chooser" else resolved(context, intent) ?: return IntentOutcome.NoHandler
    val start = if (chooser) Intent.createChooser(intent, null) else intent
    context.startActivity(start.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    return IntentOutcome.Started(what, unseen = mayBeDropped(context))
}

/**
 * Whether Android may have dropped an activity start: from Android 10, with no
 * window of the app's visible, unless the app is the assistant, whose bound
 * service exempts it.
 */
private fun mayBeDropped(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
    // Only these two mean a window is visible; a foreground service alone ranks between them.
    val importance = ActivityManager.RunningAppProcessInfo().also { ActivityManager.getMyMemoryState(it) }.importance
    val visible = importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND ||
        importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
    return !visible && !holdsAssistant(context)
}

/**
 * Starts [ResultActivity], which starts [intent] for a result and hands the
 * reply back. Waits [SHOWN_WAIT] for it to come up, then the request's timeout
 * for the reply.
 */
private suspend fun startForResult(context: Context, intent: Intent, request: IntentRequest, directory: File): IntentOutcome {
    if (!request.chooser && resolved(context, intent) == null) return IntentOutcome.NoHandler
    // An activity started into a new task answers canceled at once.
    intent.flags = intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK.inv()
    val target = if (request.chooser) Intent.createChooser(intent, null) else intent
    val id = directory.name
    val waiter = ResultActivity.Waiter(directory)
    ResultActivity.waiting[id] = waiter
    try {
        context.startActivity(
            Intent(context, ResultActivity::class.java)
                .putExtra(ResultActivity.ID, id)
                .putExtra(ResultActivity.TARGET, target)
                // A task of its own every time: with one equal intent already the
                // root of an earlier call's task, that task would come forward instead.
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK),
        )
        // Given up on only if the activity has not claimed the call by then.
        val shown = withTimeoutOrNull(SHOWN_WAIT) { waiter.shown.await() } != null ||
            !waiter.shown.completeExceptionally(CancellationException("not shown"))
        if (!shown) return IntentOutcome.NotShown
        return withTimeoutOrNull(request.timeoutSeconds * 1000L) { waiter.answer.await() }
            ?: IntentOutcome.TimedOut(request.timeoutSeconds)
    } finally {
        ResultActivity.waiting.remove(id)
    }
}

private const val SHOWN_WAIT = 5_000L

private suspend fun broadcast(context: Context, intent: Intent, timeoutSeconds: Int, replies: File): IntentOutcome =
    withTimeoutOrNull(timeoutSeconds * 1000L) {
        suspendCancellableCoroutine { waiting ->
            val last = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    val extras = getResultExtras(false)?.let { valuesOf(it, File(replies, UUID.randomUUID().toString())) }.orEmpty()
                    waiting.resume(IntentOutcome.Broadcast(resultCode, resultData, extras))
                }
            }
            context.sendOrderedBroadcast(intent, null, last, Handler(Looper.getMainLooper()), 0, null, null)
        }
    } ?: IntentOutcome.TimedOut(timeoutSeconds, broadcast = true)

/**
 * The broadcast a reading mode asks for: the sticky one kept for the filter, or
 * the next one to arrive within the timeout. The receiver is registered on the
 * application context, so it outlives a recreation of the activity the call
 * came through, and is exported: the broadcasts read come from the system and
 * other apps, and from Android 13 a receiver says whether they reach it.
 */
private suspend fun read(context: Context, request: IntentRequest, directory: File): IntentOutcome {
    val action = request.action!!
    val filter = IntentFilter(action)
    request.categories.forEach(filter::addCategory)
    request.dataScheme?.let(filter::addDataScheme)
    val app = context.applicationContext
    val main = Handler(Looper.getMainLooper())
    // A filter admits a broadcast whose categories are among its own, so one
    // carrying none matches any; the categories asked for must all be there.
    fun carries(intent: Intent) = intent.categories.orEmpty().containsAll(request.categories)
    if (request.mode == Mode.Sticky) {
        return ContextCompat.registerReceiver(app, null, filter, null, main, ContextCompat.RECEIVER_EXPORTED)
            ?.takeIf(::carries)
            ?.let { IntentOutcome.Received(receivedOf(it, directory)) }
            ?: IntentOutcome.NoSticky(action)
    }
    var receiver: BroadcastReceiver? = null
    val received = try {
        withTimeoutOrNull(request.timeoutSeconds * 1000L) {
            suspendCancellableCoroutine { waiting ->
                receiver = object : BroadcastReceiver() {
                    override fun onReceive(context: Context, intent: Intent) {
                        // A registration hands over the kept copy of a sticky
                        // broadcast at once; the next one is what is waited for.
                        if (isInitialStickyBroadcast || !waiting.isActive || !carries(intent)) return
                        waiting.resume(intent)
                    }
                }
                ContextCompat.registerReceiver(app, receiver, filter, null, main, ContextCompat.RECEIVER_EXPORTED)
            }
        }
    } finally {
        receiver?.let { runCatching { app.unregisterReceiver(it) } }
    }
    // Read here, off the main thread: the extras may hold a bitmap to write.
    return received?.let { IntentOutcome.Received(receivedOf(it, directory)) }
        ?: IntentOutcome.NothingReceived(action, request.timeoutSeconds)
}

private fun receivedOf(intent: Intent, directory: File) = ReceivedIntent(
    action = intent.action,
    data = intent.dataString,
    categories = intent.categories?.sorted().orEmpty(),
    extras = intent.extras?.let { valuesOf(it, directory) }.orEmpty(),
)

/**
 * A bundle's values as [jsonValue] takes them: a bundle as a map, a URI and an
 * intent as text, a bitmap as the path of a PNG written under [directory].
 */
@Suppress("DEPRECATION")
private fun valuesOf(bundle: Bundle, directory: File): Map<String, Any?> =
    runCatching {
        bundle.keySet().associateWith { key ->
            // One value that cannot be read, as another app's own class, spoils only itself.
            when (val value = runCatching { bundle.get(key) }.getOrElse { "unreadable: ${it.message}" }) {
                is Bundle -> valuesOf(value, directory)
                is Intent -> value.toUri(0)
                is Bitmap -> runCatching {
                    directory.mkdirs()
                    val file = File(directory, "${safeName(key)}.png")
                    file.outputStream().use { value.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    file.path
                }.getOrElse { "a bitmap not written: ${it.message}" }
                else -> value
            }
        }
    }.getOrElse { mapOf("unreadable" to it.message) }

/** What came back with a result, with every `content://` URI in it read while its grant is held. */
private fun replyOf(context: Context, code: Int, data: Intent?, directory: File): IntentReply {
    if (data == null) return IntentReply(code)
    val items = data.clipData?.let { clip -> (0 until clip.itemCount).map { clip.getItemAt(it) } }.orEmpty()
    val uris = (listOfNotNull(data.data) + items.mapNotNull { it.uri }).filter { it.scheme == "content" }.distinct()
    return IntentReply(
        code = code,
        action = data.action,
        data = data.dataString,
        type = data.type,
        extras = data.extras?.let { valuesOf(it, directory) }.orEmpty(),
        clip = items.map { it.uri?.toString() ?: it.text?.toString() ?: it.intent?.toUri(0).orEmpty() },
        content = uris.mapIndexed { index, uri -> read(context, uri, directory, index) },
    )
}

/** [uri]'s rows and its bytes, copied under [directory]; a problem only when neither came. */
private fun read(context: Context, uri: Uri, directory: File, index: Int): Content {
    val resolver = context.contentResolver
    val rows = runCatching { resolver.query(uri, null, null, null, null)?.use(::rowsOf).orEmpty() }
    val name = rows.getOrNull()?.firstOrNull()?.get(OpenableColumns.DISPLAY_NAME) as? String
    val file = File(directory, "$index-${safeName(name ?: "content")}")
    val copied = runCatching {
        directory.mkdirs()
        (resolver.openInputStream(uri) ?: error("the provider opened nothing")).use { input ->
            file.outputStream().use { input.copyTo(it) }
        }
        file.path
    }.onFailure { file.delete() }
    val got = rows.getOrDefault(emptyList())
    val problem = if (copied.isFailure && got.isEmpty()) {
        listOfNotNull(rows.exceptionOrNull(), copied.exceptionOrNull()).joinToString("; ") { it.message ?: it.javaClass.simpleName }
    } else null
    return Content(uri.toString(), file = copied.getOrNull(), rows = got, problem = problem)
}

private fun rowsOf(cursor: Cursor): List<Map<String, Any?>> {
    val rows = ArrayList<Map<String, Any?>>()
    while (rows.size < MAX_ROWS && cursor.moveToNext()) {
        rows += (0 until cursor.columnCount).associate { column ->
            cursor.getColumnName(column) to when (cursor.getType(column)) {
                Cursor.FIELD_TYPE_NULL -> null
                Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(column)
                Cursor.FIELD_TYPE_FLOAT -> cursor.getDouble(column)
                Cursor.FIELD_TYPE_BLOB -> "${cursor.getBlob(column).size} bytes"
                else -> cursor.getString(column)
            }
        }
    }
    return rows
}

private const val MAX_ROWS = 100

private fun safeName(name: String): String = name.replace(Regex("[/\\\\\\u0000]"), "_").trimStart('.').take(120).ifEmpty { "content" }

/**
 * A transparent activity in a task of its own that starts one intent for a
 * result and hands the reply to the tool call waiting for it. A result goes
 * only to an activity, and the tool call has none: it arrives on a server
 * thread with `MainActivity`'s context, which may be in the background, and
 * whose `singleTask` task a notification tap would clear mid-pick.
 */
class ResultActivity : Activity() {
    /** One call's wait: [shown] when this activity came up, [answer] when the reply has been read. */
    class Waiter(val directory: File) {
        val shown = CompletableDeferred<Unit>()
        /** A result came and its reply is being read; kept here so a recreation knows it. */
        @Volatile var replying = false
        val answer = CompletableDeferred<IntentOutcome>()
    }

    companion object {
        const val ID = "apk.harness.intents.ID"
        const val TARGET = "apk.harness.intents.TARGET"
        /** The calls waiting, by id; a call that stopped waiting has gone from here. */
        val waiting = ConcurrentHashMap<String, Waiter>()
        private const val REQUEST = 1
    }

    private val waiter: Waiter? get() = intent.getStringExtra(ID)?.let(waiting::get)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // A recreation keeps the request in flight; its result comes to this instance.
        if (savedInstanceState != null) return
        // A call that has stopped waiting for this activity is not started.
        val waiter = waiter?.takeIf { it.shown.complete(Unit) } ?: return finish()
        val target = IntentCompat.getParcelableExtra(intent, TARGET, Intent::class.java)
        try {
            startActivityForResult(target, REQUEST)
        } catch (notFound: ActivityNotFoundException) {
            waiter.answer.complete(IntentOutcome.NoHandler)
            finish()
        } catch (refused: SecurityException) {
            waiter.answer.complete(IntentOutcome.Failed("the system refused it: ${refused.message}"))
            finish()
        } catch (other: RuntimeException) {
            // Thrown on the main thread, it would end the app's process.
            waiter.answer.complete(IntentOutcome.Failed("that intent was not sent: $other"))
            finish()
        }
    }

    /**
     * Closed with no result, as by a swipe in Recents: the call answers canceled
     * rather than waiting out its timeout. A reply being read answers itself.
     */
    override fun onDestroy() {
        val waiter = waiter
        if (isFinishing && waiter != null && !waiter.replying) waiter.answer.complete(IntentOutcome.Replied(IntentReply(RESULT_CANCELED)))
        super.onDestroy()
    }

    /** Back while a reply is read, which reaches it only where the move to the back was refused, would end the grant mid-read. */
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (waiter?.replying != true) @Suppress("DEPRECATION") super.onBackPressed()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val waiter = waiter ?: return finish()
        waiter.replying = true
        // Out of the way while the reply is read: the task goes behind the app
        // that was under it, and this activity, not finished, keeps the grant.
        // Refused, as for a pinned screen: the window stays, and touches pass through it
        // (from Android 12 only through a fully transparent one).
        if (!moveTaskToBack(true)) {
            window.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
            window.attributes = window.attributes.apply { alpha = 0f }
        }
        // Read before the finish, which ends the grant that came with the result.
        thread {
            val reply = runCatching { replyOf(this, resultCode, data, waiter.directory) }
                .getOrElse { IntentReply(resultCode, data = data?.dataString, extras = mapOf("unreadable" to it.message)) }
            waiter.answer.complete(IntentOutcome.Replied(reply))
            runOnUiThread { finish() }
        }
    }
}
