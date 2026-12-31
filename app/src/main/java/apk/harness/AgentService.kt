package apk.harness

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.TtsSpan
import android.util.Log
import androidx.core.content.ContextCompat
import apk.harness.agents.Hold
import apk.harness.agents.Pause
import apk.harness.agents.PauseAction
import apk.harness.agents.Pauses
import apk.harness.agents.ProcTable
import apk.harness.agents.Sample
import apk.harness.agents.TabIdentity
import apk.harness.agents.RunningSession
import apk.harness.agents.agentGroups
import apk.harness.agents.harnessActions
import apk.harness.agents.holdDecision
import apk.harness.agents.tabActions
import apk.harness.agents.workingTabs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Keeps the app running while a tab is working, and lets it rest when none is.
 *
 * An app the system considers cached is frozen, and a frozen app stops reading
 * the terminal it owns, which stops the agent behind it. While a tab is working
 * -- an agent on a turn, a job in a shell getting somewhere -- this runs in the
 * foreground, which is what tells the system the process is doing something a
 * person asked for, and holds a partial wake lock, which keeps the CPU running
 * with the screen off so a long answer finishes in a pocket. When nothing is
 * working it stops itself, and the app is an ordinary cached app: an agent at
 * its prompt may be frozen, or ended under memory pressure, and comes back as a
 * tab on its conversation.
 *
 * The service decides its own end, from the roster, so a start that arrives
 * while it is about to stop cancels the stop rather than landing on a service
 * that is going.
 *
 * A tab's notification carries its pauses: one once the tab is idle, one at
 * once, and a resume. The foreground notification carries the same three for
 * every tab the shade lists. A paused tab, and an agent waiting on the
 * operator, keep the service in the foreground without the wake lock: either
 * left to a cached app is the first thing killed under memory pressure.
 */
class AgentService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    // The latest start, which a stop names so that a start arriving after the
    // stop was decided keeps the service.
    private var latestStart = 0

    // Since when nothing has been working, on the clock that does not step.
    private var restingSince: Long? = null

    private var shown = emptySet<Int>()

    // What each notification in the shade shows, by id. A count posts only a
    // notification whose content changed: a count comes on every record
    // written, and every post is work for the system's shade. Cleared on the
    // reread, so a notification the operator dismissed comes back.
    private val posted = HashMap<Int, Any>()

    private val reread = object : Runnable {
        override fun run() {
            // A killed agent makes no event, so the roster is read again while
            // anything could be holding the service. The count is taken as well:
            // a shell job that stopped getting anywhere changes no record, and a
            // roster that reads the same publishes nothing.
            Roster.refresh()
            posted.clear()
            recount()
            main.postDelayed(this, REREAD_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        Roster.start(Agent(this).home)
        val power = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_TAG).apply {
            setReferenceCounted(false)
        }
        // Working notifications a process that died left in the shade name tabs
        // that are gone.
        clearTabNotifications(this)
        scope.launch { Roster.roster.collect { recount() } }
        // A tab moved to another conversation re-posts its notification with
        // the conversation it is in now.
        scope.launch { Roster.tabsChanged.collect { recount() } }
        main.postDelayed(reread, REREAD_MS)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Every start, not only the first: a start the platform delivers must be
        // answered with a foreground notification, whether or not the service
        // was already running.
        val working = Work.working.value
        val shows = harnessShows(working, offered(working))
        startForeground(NOTIFICATION_ID, harness(shows))
        posted[NOTIFICATION_ID] = shows
        latestStart = startId
        intent?.data?.let { data ->
            when (data.scheme) {
                TAB_SCHEME -> act(intent.action, data.schemeSpecificPart)
                ALL_SCHEME -> act(intent.action, null)
            }
        }
        restingSince = null
        recount()
        // A service the system restarts has no agents to keep: they were
        // children of the process that went.
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        scope.cancel()
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        cancelTabs(shown + SUMMARY_ID)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /**
     * A notification action on the tab [tag], or on every listed tab that
     * offers it when [tag] is null.
     */
    private fun act(action: String?, tag: String?) {
        val which = PauseAction.entries.firstOrNull { ACTION_PREFIX + it.name == action } ?: return
        val roster = Roster.roster.value
        val tabs = if (tag == null) listed(Work.working.value) else Roster.tabs().filter { it.tag == tag }
        for (tab in tabs) {
            if (which !in offers(tab, roster)) continue
            when (which) {
                PauseAction.WhenIdle -> Work.pauses.whenIdle(tab)
                PauseAction.Now -> Work.pauses.now(tab, roster)
                PauseAction.Resume -> Work.pauses.resume(tab.tag)
            }
            Log.i(TAG, "$action on tab ${tab.key}")
        }
        // The dots and the count follow the stop; a stop writes no record.
        Roster.refresh()
        // The system drops updates an app posts faster than a few a second,
        // which a harness-wide action over many tabs can. What is posted from
        // here to the repost is posted again, one notification at a time.
        burst = LinkedHashSet()
        reposting.clear()
        main.removeCallbacks(repost)
        main.postDelayed(repost, REPOST_MS)
    }

    // The ids posted since a pause action, and those still to post again.
    private var burst: LinkedHashSet<Int>? = null
    private val reposting = ArrayDeque<Int>()

    private val repost = object : Runnable {
        override fun run() {
            burst?.let { reposting.addAll(it) }
            burst = null
            val id = reposting.removeFirstOrNull() ?: return
            posted.remove(id)
            recount()
            if (reposting.isNotEmpty()) main.postDelayed(this, REPOST_STEP_MS)
        }
    }

    /**
     * Counts what is working and acts on it. On the main thread.
     *
     * ponytail: the count reads the app's own processes' `stat` files here, tens
     * of them; move it to a worker and hop back for the lock and the
     * notifications if it shows in a trace.
     */
    private fun recount() {
        val working = Work.count()
        Work.pauses.settle(Roster.tabs(), working.mapTo(HashSet()) { it.tag }, Roster.roster.value)
        val (hold, since) = holdDecision(working.isNotEmpty(), Work.kept(), restingSince, SystemClock.elapsedRealtime())
        restingSince = since
        when (hold) {
            Hold.Awake -> {
                // Renewed on every count: the timeout guards against a release
                // this misses while the process lives, and a turn longer than it
                // is kept.
                wakeLock?.acquire(WAKE_TIMEOUT_MS)
                notifyWorking(working)
            }
            Hold.Kept -> {
                wakeLock?.let { if (it.isHeld) it.release() }
                main.removeCallbacks(graceEnds)
                notifyWorking(working)
            }
            is Hold.Wait -> {
                wakeLock?.let { if (it.isHeld) it.release() }
                notifyWorking(emptyList())
                main.removeCallbacks(graceEnds)
                main.postDelayed(graceEnds, hold.ms)
            }
            Hold.Stop -> {
                wakeLock?.let { if (it.isHeld) it.release() }
                notifyWorking(emptyList())
                stopSelfResult(latestStart)
            }
        }
    }

    private val graceEnds = Runnable { recount() }

    /** The tabs the shade lists: each of [working], and each paused tab. */
    private fun listed(working: List<TabIdentity>): List<TabIdentity> {
        val stopped = Work.pauses.stopped()
        return working + Roster.tabs().filter { tab -> tab.tag in stopped && working.none { it.tag == tab.tag } }
    }

    /** The tabs the shade lists for [working], each with the buttons it offers. */
    private fun offered(working: List<TabIdentity>): Map<TabIdentity, List<PauseAction>> {
        val roster = Roster.roster.value
        return listed(working).associateWith { offers(it, roster) }
    }

    /** The pause buttons [tab] offers. */
    private fun offers(tab: TabIdentity, roster: List<RunningSession>): List<PauseAction> {
        val pause = Work.pauses.state.value[tab.tag]
        return tabActions(pause, pause == null && agentGroups(tab, roster, Work.proc).isNotEmpty())
    }

    /**
     * The foreground notification, one notification per listed tab, and the
     * tabs' group summary while there is a tab.
     */
    private fun notifyWorking(working: List<TabIdentity>) {
        val offered = offered(working)
        val shows = harnessShows(working, offered)
        post(NOTIFICATION_ID, shows) { harness(shows) }
        val ids = offered.keys.mapTo(HashSet()) { tabId(it) }
        if (offered.isEmpty()) cancelTabs(setOf(SUMMARY_ID)) else post(SUMMARY_ID, Unit) { summary() }
        for ((tab, offers) in offered) {
            val key = listOf(tab, Work.pauses.state.value[tab.tag]?.javaClass, offers)
            post(tabId(tab), key) { tabNotification(tab, offers) }
        }
        cancelTabs(shown - ids)
        shown = ids
    }

    /** Posts [build] as [id] unless [id] already shows [key]. */
    private fun post(id: Int, key: Any, build: () -> Notification) {
        if (posted[id] == key) return
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(id, build())
        posted[id] = key
        burst?.add(id)
    }

    private fun cancelTabs(ids: Set<Int>) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        for (id in ids) {
            manager.cancel(id)
            posted.remove(id)
        }
    }

    private fun open(): PendingIntent = PendingIntent.getActivity(
        this,
        0,
        Intent(this, MainActivity::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    /**
     * The foreground notification: what works and what is paused, and the
     * harness-wide buttons. Outside the tabs' group: a group's summary is not
     * drawn as a row of its own while the group has a tab, so its buttons would
     * not show.
     */
    private fun harness(shows: Pair<String, List<PauseAction>>): Notification {
        channels(this)
        val builder = builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(shows.first)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentIntent(open())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
        for (action in shows.second) builder.addAction(action(null, action))
        return builder.build()
    }

    /** The foreground notification's text and buttons, for [working] and the [offered] tabs. */
    private fun harnessShows(
        working: List<TabIdentity>,
        offered: Map<TabIdentity, List<PauseAction>>,
    ): Pair<String, List<PauseAction>> {
        val stopped = Work.pauses.stopped()
        val paused = offered.keys.count { it.tag in stopped }
        val text = when {
            paused > 0 -> listOfNotNull(
                working.size.takeIf { it > 0 }?.let { "$it working" },
                "$paused paused",
            ).joinToString(", ")
            working.isEmpty() -> getString(R.string.service_running)
            working.size == 1 -> working.single().label.ifEmpty { getString(R.string.service_running) }
            else -> "${working.size} tabs working"
        }
        return text to harnessActions(offered.values.toList())
    }

    /** The summary that bundles the tabs' notifications. */
    private fun summary(): Notification = builder(this, CHANNEL_ID)
        .setContentTitle(getString(R.string.app_name))
        .setSmallIcon(android.R.drawable.stat_notify_sync)
        .setContentIntent(open())
        .setGroup(WORKING_GROUP)
        .setGroupSummary(true)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .build()

    /**
     * One working or paused tab: its label, what it is doing, a tap that brings
     * it forward, and the buttons it [offers].
     */
    private fun tabNotification(tab: TabIdentity, offers: List<PauseAction>): Notification {
        val id = tabId(tab)
        val tap = PendingIntent.getActivity(
            this,
            id,
            Intent(this, MainActivity::class.java).putExtra(EXTRA_SESSION, tab.sessionId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val text = when (Work.pauses.state.value[tab.tag]) {
            is Pause.Stopped -> "paused"
            Pause.WhenIdle -> "pausing when idle"
            null -> "working"
        }
        val builder = builder(this, CHANNEL_ID)
            .setContentTitle(tab.label.lineSequence().firstOrNull().orEmpty().ifEmpty { "working" })
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentIntent(tap)
            .setGroup(WORKING_GROUP)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
        for (action in offers) builder.addAction(action(tab, action))
        return builder.build()
    }

    /**
     * A button sending [action] about [tab], or about every listed tab when
     * [tab] is null, to this service. Its title is a glyph alone: two heavy
     * bars for either pause, red for pause now, and a triangle for resume.
     * Text glyphs rather than emoji, so the button's colour and a colour span
     * reach them. A screen reader reads the button's words in place of the
     * glyph.
     */
    private fun action(tab: TabIdentity?, action: PauseAction): Notification.Action {
        val all = if (tab == null) " all" else ""
        val title = when (action) {
            PauseAction.WhenIdle -> glyph("\u275A\u275A", "Pause$all when idle", red = false)
            PauseAction.Now -> glyph("\u275A\u275A", "Pause$all now", red = true)
            PauseAction.Resume -> glyph("\u25B6\uFE0E", "Resume$all", red = false)
        }
        // The action and the tab's tag, or `all`, make each button's intent its
        // own PendingIntent.
        val data = if (tab == null) Uri.fromParts(ALL_SCHEME, "all", null) else Uri.fromParts(TAB_SCHEME, tab.tag, null)
        val intent = Intent(this, AgentService::class.java)
            .setAction(ACTION_PREFIX + action.name)
            .setData(data)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val pending = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            PendingIntent.getForegroundService(this, 0, intent, flags)
        } else {
            PendingIntent.getService(this, 0, intent, flags)
        }
        return Notification.Action.Builder(null, title, pending).build()
    }

    /**
     * [glyph] as an action title, spoken as [words], and in red when [red] is
     * set. The platform drops a colour span that covers a whole action title,
     * so the span stops short of a trailing word joiner, which draws nothing.
     */
    private fun glyph(glyph: String, words: String, red: Boolean): CharSequence =
        SpannableString(glyph + "\u2060").apply {
            setSpan(TtsSpan.TextBuilder(words).build(), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (red) setSpan(ForegroundColorSpan(Color.RED), 0, glyph.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }

    companion object {
        /**
         * Starts the service, which then decides from the roster how long it
         * runs. Refused while the app is in the background; the refusal is
         * logged and the next chance tries again.
         */
        fun request(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, AgentService::class.java))
            } catch (refused: IllegalStateException) {
                // ForegroundServiceStartNotAllowedException, from API 31, is one
                // of these.
                Log.w(TAG, "the service was not started: ${refused.javaClass.simpleName}")
            }
        }

        /**
         * Raises the ask for the chat [key], titled [title] and reading [message].
         *
         * Its own channel at high importance, beside the service's silent one: the
         * point of it is reaching someone in another app, and a heads-up is what
         * does that. Two channels so the operator can silence this one in Android's
         * own settings without silencing the service, which cannot be silenced
         * without losing the process.
         *
         * One id per chat, so a second ask from the same chat replaces the first
         * and asks from different chats stand side by side: a chat is where a tap
         * lands, so two rows for one chat are two taps to the same place. Every
         * ask alerts, the one replacing a standing ask included: an agent asks
         * again because the first went unanswered.
         *
         * [sessionId] is the conversation a tap lands on. Null is an ask with no
         * chat behind it, which opens the app on whatever it was showing.
         */
        fun ask(context: Context, key: Long, title: String, message: String, sessionId: String?) {
            val manager =
                context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            channels(context)

            val id = askId(key)
            // The id is the request code as well. Two PendingIntents matching on
            // everything but their extras are one PendingIntent, and the extra is
            // the whole of what tells one chat's tap from another's.
            val tap = PendingIntent.getActivity(
                context,
                id,
                Intent(context, MainActivity::class.java).putExtra(EXTRA_SESSION, sessionId),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

            val builder = builder(context, ASK_CHANNEL_ID)
                .setContentTitle(title)
                .setContentText(message)
                // Distinct from the service's stat_notify_sync, so the status bar
                // says which of the two is there.
                .setSmallIcon(android.R.drawable.stat_notify_chat)
                .setContentIntent(tap)
                .setAutoCancel(true)
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
                // What a heads-up is made of before a channel carried importance.
                @Suppress("DEPRECATION")
                builder.setPriority(Notification.PRIORITY_HIGH)
            }

            manager.notify(id, builder.build())
        }

        /** Takes away the ask for one chat, whether or not one is standing. */
        fun clearAsk(context: Context, key: Long) {
            val manager =
                context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.cancel(askId(key))
        }

        /**
         * Takes away every ask this app has standing.
         *
         * Every agent is a child process of the app, so an ask that outlives the
         * app points at a conversation that is not there. The service's own
         * notifications are left, because they describe what is working rather
         * than a request.
         */
        fun clearAsks(context: Context) {
            val manager =
                context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.activeNotifications
                .map { it.id }
                .filter { it in NOTIFY_BASE until TAB_BASE }
                .forEach { manager.cancel(it) }
        }

        /**
         * Makes the service's channel and the ask channel, on Android 8 and later,
         * where a notification needs one. Made when the activity starts: at target
         * 28 on Android 13 and later, the platform asks for the notification
         * permission once a channel exists and an activity is started.
         *
         * The ask channel is at high importance, beside the service's silent one,
         * so the operator can silence asks in Android's own settings without
         * silencing the service.
         *
         * The platform keeps the importance a channel was first made with, and a
         * device may hold the channel under [OLD_CHANNEL_ID] at importance 3,
         * which sounds and vibrates. That channel is deleted, and the service
         * posts under an id only ever made at low importance.
         */
        fun channels(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val manager =
                context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (manager.getNotificationChannel(OLD_CHANNEL_ID) != null) {
                try {
                    manager.deleteNotificationChannel(OLD_CHANNEL_ID)
                } catch (held: SecurityException) {
                    // A foreground service's notification still on it; the
                    // next post of the foreground notification deletes it.
                    Log.w(TAG, "channel $OLD_CHANNEL_ID not deleted: ${held.message}")
                }
            }
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, CHANNEL_NAME, NotificationManager.IMPORTANCE_LOW)
                    .apply { setShowBadge(false) },
            )
            manager.createNotificationChannel(
                NotificationChannel(
                    ASK_CHANNEL_ID,
                    context.getString(R.string.ask_channel),
                    NotificationManager.IMPORTANCE_HIGH,
                ).apply { setShowBadge(true) },
            )
        }

        /**
         * The builder every notification of the app is made with.
         *
         * A channel is where importance lives from Android 8 on, and the builder
         * that names one does not exist below it.
         */
        private fun builder(context: Context, channelId: String): Notification.Builder =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Notification.Builder(context, channelId)
            } else {
                @Suppress("DEPRECATION")
                Notification.Builder(context)
            }

        /**
         * A slot in the shade, one per chat.
         *
         * Clear of the service's own id and of `NO_CHAT`, and derived from the tab
         * key rather than the session id because a slot is a place in a shade the
         * process clears on its way out, not a name for a conversation.
         */
        private fun askId(key: Long): Int = NOTIFY_BASE + key.toInt()

        /** The slot of one working tab, above every ask's. */
        private fun tabId(tab: TabIdentity): Int = TAB_BASE + tab.key.toInt()

        /**
         * Takes away every working-tab notification in the shade, and their
         * group's summary. For a new process, whose tabs are not the ones those
         * name.
         */
        fun clearTabNotifications(context: Context) {
            val manager =
                context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.activeNotifications
                .map { it.id }
                .filter { it >= TAB_BASE || it == SUMMARY_ID }
                .forEach { manager.cancel(it) }
        }

        /** The conversation a tap lands on; absent for an ask with no chat. */
        const val EXTRA_SESSION = "apk.harness.session"

        private const val TAG = "AgentService"
        private const val NOTIFICATION_ID = 1
        private const val SUMMARY_ID = 2
        private const val NOTIFY_BASE = 100
        private const val TAB_BASE = 10_000
        private const val CHANNEL_ID = "working"
        private const val OLD_CHANNEL_ID = "agent"
        private const val CHANNEL_NAME = "Running agent"
        private const val ASK_CHANNEL_ID = "operator"
        private const val WORKING_GROUP = "working"
        private const val WAKE_TAG = "harness:agent"
        private const val TAB_SCHEME = "tab"
        private const val ALL_SCHEME = "all"
        private const val ACTION_PREFIX = "apk.harness.pause."

        /** How long after a pause action every notification is posted again. */
        private const val REPOST_MS = 1_000L

        /** The spacing of those posts, under the system's rate for updates. */
        private const val REPOST_STEP_MS = 300L

        /** How often the roster is read again while the service runs. */
        private const val REREAD_MS = 30_000L

        /** The wake lock's backstop, renewed on every count above zero. */
        private const val WAKE_TIMEOUT_MS = 10 * 60_000L
    }
}

/**
 * What is working, for the whole process: the service acts on it, and the screen
 * keeps itself on by it.
 */
object Work {
    private val _working = MutableStateFlow<List<TabIdentity>>(emptyList())
    val working: StateFlow<List<TabIdentity>> = _working.asStateFlow()

    val proc = ProcTable()
    private var samples: Map<String, Sample> = emptyMap()

    /** The tabs paused from the notification. */
    val pauses = Pauses(proc) { group, stop ->
        try {
            Os.kill(-group, if (stop) OsConstants.SIGSTOP else OsConstants.SIGCONT)
        } catch (failed: android.system.ErrnoException) {
            Log.w("Work", "group $group was not ${if (stop) "stopped" else "continued"}: ${failed.message}")
        }
    }

    /**
     * Counts the working tabs from the roster as last read, and publishes them.
     * A paused tab is not working, whatever its processes' states read.
     */
    @Synchronized
    fun count(): List<TabIdentity> {
        val stopped = pauses.stopped()
        val result = workingTabs(
            Roster.tabs().filter { it.tag !in stopped },
            Roster.roster.value,
            proc,
            samples,
            SystemClock.elapsedRealtime(),
        )
        samples = result.samples
        _working.value = result.working
        return result.working
    }

    /**
     * True when something must outlive a cached app: a tab paused or about to
     * be, or an agent of a tab waiting on the operator.
     */
    fun kept(): Boolean {
        val tabs = Roster.tabs().mapTo(HashSet()) { it.tag }
        return pauses.state.value.keys.any { it in tabs } ||
            Roster.roster.value.any { it.tag in tabs && it.status == "waiting" }
    }

    /** True when a tab has an agent alive, working or not. */
    fun anyAgent(): Boolean {
        val tags = Roster.tabs().mapTo(HashSet()) { it.tag }
        return Roster.roster.value.any { it.tag in tags }
    }

}
