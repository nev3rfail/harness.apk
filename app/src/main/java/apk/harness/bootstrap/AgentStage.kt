package apk.harness.bootstrap

import android.content.Context
import android.os.Build
import android.system.Os
import android.util.Log
import java.io.File

/**
 * Where the agent lives on this device, and how it gets there.
 *
 * The binary is proprietary and is not redistributed, so it is downloaded from
 * the host that publishes it and verified against the checksum in that release's
 * manifest. The loader is ours and ships in the APK.
 *
 * The paths are public because two callers need the same ones: this class writes
 * them, and the session that runs the agent names them in its environment.
 * Spelling them in one place is what keeps the two from drifting apart.
 */
class AgentStage(private val context: Context) {

    /**
     * Spelled from the package name rather than taken from `dataDir`, which
     * reports the same directory as `/data/user/0/...`. That spelling is two
     * bytes longer, and the userland's prefix has to fit inside the one Termux
     * compiled into it, so `/data/data` is the only spelling it can carry. Two
     * spellings of one directory is the comparison risk the byte budget exists
     * to avoid.
     */
    val data: File = dataDirectory(context)
    val rootfs: File = File(data, "root")
    val prefix: File = File(rootfs, "usr")

    // Spelled from `data` for the reason `data` is: two spellings of one
    // directory is what the byte budget exists to avoid, and a transcript is
    // filed under the spelling of the working directory the agent was given.
    // `filesDir` and `cacheDir` are read for their other effect -- they create
    // the directories they name -- and their spelling is not used.
    val home: File = File(data, context.filesDir.name)
    val tmp: File = File(data, context.cacheDir.name)
    val stage: File = File(home, STAGE_DIRECTORY)
    val etc: File = File(stage, "etc")
    val launcher: File = File(home, LAUNCHER)

    /**
     * Where Claude Code's own installer keeps it: a symlink into a directory of
     * versions, which its updater adds to and repoints. The app makes the first
     * of these when there is none and leaves the link alone after.
     */
    val binary: File = File(home, ".local/bin/claude")
    private val versions: File = File(home, ".local/share/claude/versions")

    /** A binary at the stage's own path, where a device may hold one. */
    private val legacyBinary: File = File(stage, "claude")

    /** The app-owned scripts, each executed by path. */
    private val scripts: List<File> = APP_SCRIPTS.map { File(home, it) }

    /** Claude Code's shell functions, which agent.sh, headless.sh and ~/bin/claude source. */
    private val profile: File = File(home, "agents/claude.profile")

    /** `claude` for whatever runs it by path. */
    private val claudeCommand: File = File(home, "bin/claude")

    /** A script that execs `~/bin/claude`, on a device where an agent.sh may run it. */
    private val legacyLauncher: File = File(home, "agents/claude.sh")

    private val abi: String = Build.SUPPORTED_ABIS.first()

    /** The staged loader, or null on an architecture the app carries none for. */
    val loader: File? = loaderFor(abi)?.let { File(stage, it) }

    /**
     * The tracer, on the architecture that needs one. The aarch64 Linux ABI has
     * only the `*at` syscalls, which is exactly the set Android's seccomp policy
     * allows, so nothing needs rewriting there.
     */
    val shim: File? = File(context.applicationInfo.nativeLibraryDir, SHIM_NAME)
        .takeIf { abi == "x86_64" && it.canExecute() }

    /**
     * True once this device holds a binary at [binary], whichever version the
     * updater has made it since.
     */
    fun isStaged(): Boolean =
        binary.isFile &&
            loader?.canExecute() == true &&
            launcher.canExecute()

    /**
     * Downloads the pinned version into Claude Code's own layout and stages
     * what runs it, reporting each phase to [onProgress].
     *
     * A binary already at [binary] is the updater's and is left as it is: the
     * call then stages only what runs it. Every step is repeatable. A verified
     * binary is not fetched twice, the loader and the resolver are
     * overwritten, and the operator's script is replaced only while it is a
     * copy the app shipped -- so the answer to a failure is another call,
     * which is what the next launch makes.
     */
    fun install(onProgress: (BootstrapProgress) -> Unit) {
        val loader = loader ?: error("no loader for $abi")
        val fetched = if (binary.isFile) null else fetchBinary(onProgress)

        onProgress(BootstrapProgress.StagingAgent)
        stageLoader(loader)
        configure()

        // The launcher comes from the payload, and [isStaged] answers from it,
        // so the payload has to land before the link says the agent is ready.
        stageHome()

        // Last, because it is what [isStaged] answers from: made before the
        // rest, a run that failed halfway would report a staged agent.
        if (fetched != null) {
            binary.parentFile?.mkdirs()
            binary.delete()
            Os.symlink(fetched.absolutePath, binary.absolutePath)
        }
        File(stage, LEGACY_VERSION_NAME).delete()
        // With a link already there, a binary left in the old place is unused.
        legacyBinary.delete()
    }

    /**
     * Downloads and verifies the pinned version into [versions], or takes the
     * binary at the stage's own path.
     */
    private fun fetchBinary(onProgress: (BootstrapProgress) -> Unit): File {
        // Its stamp was written after its checksum was verified, so a binary
        // stamped with the pinned version moves in without the network.
        // The stamp outlives the move until the link is made, so a run that
        // failed after moving it finds the binary in [versions] instead.
        val legacyStamp = File(stage, LEGACY_VERSION_NAME)
        if (legacyStamp.takeIf { it.isFile }?.readText()?.trim() == AGENT_VERSION) {
            versions.mkdirs()
            val moved = File(versions, AGENT_VERSION)
            if (moved.isFile || (legacyBinary.isFile && legacyBinary.renameTo(moved))) {
                moved.setExecutable(true, false)
                return moved
            }
        }

        val platform = platformFor(abi) ?: error("no agent build for $abi")
        onProgress(BootstrapProgress.Resolving)
        val release = fetchRelease(AGENT_VERSION, platform)

        // A binary at the stage's own path with another stamp is taken
        // along as well; the fetch below verifies it like any other.
        versions.mkdirs()
        if (legacyBinary.isFile) legacyBinary.renameTo(File(versions, AGENT_VERSION))

        onProgress(BootstrapProgress.FetchingAgent(0L, release.bytes))
        val fetched = fetchVerified(
            // A quarter of a gigabyte over a phone connection outlasts the
            // timeout an archive a tenth its size is read under.
            source = { openUrl(agentUrl(release.version, release.platform), readTimeout = 300_000) },
            name = AGENT_VERSION,
            checksum = release.sha256,
            into = versions,
        ) { onProgress(BootstrapProgress.FetchingAgent(it, release.bytes)) }
        // The installer's mode. Nothing executes the file directly -- the
        // loader runs it -- but the updater gives each version this bit.
        fetched.setExecutable(true, false)
        return fetched
    }

    /**
     * Stages what the app tells the agent about itself: the launcher, the
     * environment document, the skills, and the enablement the panel tools need.
     *
     * Once per install rather than once per launch, so an edit made on the
     * device stands until the next one. The timestamp comes off the installed
     * APK, which changes on every install including a reinstall of the same
     * version.
     *
     * A missing app-owned script also brings the copy forward, whatever the
     * stamp says, because deleting a staged file is how a device asks for the
     * shipped one back and a session or a panel run cannot start without it.
     * The operator's script follows the same rule ahead of the stamp, written
     * when it is absent or still a copy the app shipped, so deleting it
     * restores it on the next session start.
     */
    fun stageHome() {
        val installed = File(context.applicationInfo.sourceDir).lastModified().toString()

        // Before the guard, and cheap: a copy carries content and not
        // permissions, [isStaged] reads the launcher's bit, and an editor on the
        // device can take it off a file the stamp otherwise considers current.
        // Losing it that way would put the app back to downloading the agent
        // again. Owner only. False on a device that has none yet, which the
        // copy below answers. The others are execed by path, so they keep
        // their bit the same way.
        scripts.forEach { it.setExecutable(true, true) }

        // Ahead of the guard, because a current stamp says the app's own
        // statements are staged and says nothing about a script the device
        // deleted, or one still a copy the app shipped.
        stageOperatorScript(OPERATOR_SCRIPT, SHIPPED_AGENT_SCRIPTS, { context.assets.open(it) }, home)

        if (!payloadDue(payload, installed) && scripts.all { it.isFile } && profile.isFile) return

        // The loader is the app's as the scripts are, and the profile relies on
        // what this build's loader does, so an install brings it too.
        loader?.let { stage.mkdirs(); stageLoader(it) }

        home.mkdirs()
        // Removed first, because a device can hold a symlink there, and a copy
        // would write through it into whatever it names.
        claudeCommand.delete()
        copyTree(HOME_TREE, overwrite = true)
        copyTree(SEED_TREE, overwrite = false)
        scripts.forEach { it.setExecutable(true, true) }

        // An agent.sh of the operator's own may run agents/claude.sh, so where
        // one is on the device it is a script that execs ~/bin/claude. A
        // failure here, as with the .bashrc line below, costs that file and
        // not the rest of the payload, and is logged.
        runCatching { retireLauncher(legacyLauncher) }
            .onFailure { Log.w(TAG, "agents/claude.sh was not rewritten", it) }

        // The tab's bash and the snapshot Claude Code takes for its Bash tool
        // both read ~/.bashrc, which is the operator's: the line that sources
        // the profiles is put first in it when it is missing, and nothing
        // else changes. Removed, it comes back on the next install.
        runCatching { ensureLine(File(home, BASHRC), PROFILES_LINE) }
            .onFailure { Log.w(TAG, "~/.bashrc was not given the profiles line", it) }

        // Last, for the reason the binary's link is made last: a run that
        // failed halfway would otherwise report a staged payload.
        stage.mkdirs()
        payload.writeText("$installed\n")
    }

    private fun copyTree(tree: String, overwrite: Boolean) {
        val entries = assetEntries({ context.assets.list(it) }, tree)
        copyAssets(entries, { context.assets.open(it) }, tree, home, overwrite)
    }

    /**
     * Copies the loader out of the native library directory and points its
     * compiled-in paths at this channel.
     *
     * The native library directory is read-only to the app, and the loader has
     * to be written to, so the copy is the thing that runs. Written beside and
     * renamed over, because a running agent has the old one mapped.
     */
    private fun stageLoader(destination: File) {
        val packaged = File(context.applicationInfo.nativeLibraryDir, LOADER_NAME)
        check(packaged.isFile) { "$LOADER_NAME is not in the native library directory" }
        val image = packaged.readBytes()
        retargetLoader(image, context.packageName)
        val directory = destination.parentFile!!.apply { mkdirs() }
        // Unique, because an install and a session start may stage at once.
        val partial = File.createTempFile(destination.name, ".tmp", directory)
        try {
            partial.writeBytes(image)
            partial.setExecutable(true, true)
            check(partial.renameTo(destination)) { "could not rename ${partial.name}" }
        } finally {
            partial.delete()
        }
    }

    /**
     * The files around the binary: a resolver for the two runtimes that look for
     * one, and the answer to the account question.
     */
    private fun configure() {
        etc.mkdirs()
        File(etc, "resolv.conf").writeText(RESOLV_CONF)
        File(etc, SETDNS_NAME).writeText(SETDNS_JS)

        // The agent's first run asks which account to sign in with, and asks
        // again on every run until it is told the question has been answered --
        // whatever credentials it already holds. On a phone there is no reason to
        // answer it, so the file it looks in is seeded once, and left alone
        // afterwards because the agent owns it.
        File(home, CONFIG_NAME).let { if (!it.exists()) it.writeText(ONBOARDED) }
    }

    /**
     * What the scripts read. They spell no absolute path of their own, so one
     * copy serves every channel.
     */
    fun environment(): Map<String, String> = buildMap {
        put("HARNESS_HOME", home.absolutePath)
        put("HARNESS_TMP", tmp.absolutePath)
        put("HARNESS_DATA", data.absolutePath)
        put("HARNESS_ROOTFS", rootfs.absolutePath)
        put("HARNESS_PREFIX", prefix.absolutePath)
        put("HARNESS_ETC", etc.absolutePath)
        // The binary, for an agent.sh of the operator's own that runs the loader
        // with it as the program; the shipped scripts read ~/.local/bin/claude.
        put("HARNESS_AGENT", binary.absolutePath)
        put("HARNESS_LOADER", loader?.absolutePath ?: "")
        // Empty rather than absent on the architecture that needs no tracer: the
        // script tests the value, and an unset variable and an empty one read the
        // same there.
        put("HARNESS_SHIM", shim?.absolutePath ?: "")
    }

    private val payload: File get() = File(stage, PAYLOAD_NAME)

    private companion object {
        const val TAG = "AgentStage"
        const val STAGE_DIRECTORY = "claude"
        const val PAYLOAD_NAME = "PAYLOAD"

        // What the stage recorded of the binary it held before the binary moved
        // into the installer's layout.
        const val LEGACY_VERSION_NAME = "VERSION"

        // Two trees because two rules: what the app says about the device is
        // replaced on install, and what the operator or the agent owns is not.
        const val HOME_TREE = "home"
        const val SEED_TREE = "seed"

        // In the app-owned tree, so a build can correct it. What a device wants
        // of its own goes in launcher.local.sh, which the launcher sources and
        // nothing writes.
        const val LAUNCHER = "launcher.sh"

        // App-owned beside the launcher, in the same tree: the panel's run
        // (headless.sh, whose argument contract and first stderr line the panel
        // reads; HARNESS_HEADLESS_SCRIPT in launcher.local.sh names another),
        // the tab's shell, and `claude` by path.
        val APP_SCRIPTS = listOf(LAUNCHER, "headless.sh", "shell.sh", "bin/claude")

        const val BASHRC = ".bashrc"

        // Sources every agent profile; an unmatched glob is the pattern itself,
        // which the -r test passes over.
        const val PROFILES_LINE =
            "for harness_profile in \"\$HOME\"/agents/*.profile; do " +
                "[ -r \"\$harness_profile\" ] && . \"\$harness_profile\"; done; " +
                "unset harness_profile  # agent profiles, from the app"

        // Operator-owned: which agent a tab runs is what a device is expected
        // to change, and an edit stands until it is deleted.
        const val OPERATOR_SCRIPT = "agent.sh"

        // Programs shipped as libraries, because that directory stays executable
        // whatever the app targets.
        const val LOADER_NAME = "libmuslloader.so"
        const val SHIM_NAME = "libsyscallshim.so"

        const val CONFIG_NAME = ".claude.json"
        const val ONBOARDED = """{"hasCompletedOnboarding":true}"""

        // A preload naming the resolvers, for an agent.sh of the operator's own
        // that points BUN_OPTIONS at it; Bun refuses to start on a missing one.
        const val SETDNS_NAME = "setdns.js"

        // Public resolvers, because the ones the device holds are reachable
        // through netd and not from a socket the agent opens itself. Editing this
        // list sends the agent's lookups somewhere else; nothing else on the
        // device is affected.
        val RESOLVERS = listOf("8.8.8.8", "8.8.4.4")
        val RESOLV_CONF = RESOLVERS.joinToString("") { "nameserver $it\n" }
        val SETDNS_JS = RESOLVERS.joinToString(", ") { "\"$it\"" }
            .let { "try { require(\"dns\").setServers([$it]); } catch (e) {}\n" }
    }
}

/**
 * [path], one of the app's own directories, under both spellings of the data
 * directory.
 *
 * `/data/user/0/<package>` and `/data/data/<package>` are one directory reached
 * two ways: the first is a bind mount of the second rather than a symlink to it,
 * so resolving a path hands back the spelling it arrived in and nothing folds
 * the two together. [AgentStage.data] pins the userland to `/data/data`, and
 * that is the spelling the agent's own environment document and the skills
 * beside it are written in, while Android hands the app the other one. Anything
 * comparing a path the agent supplied against the app's directories therefore
 * has to hold both, or it takes half of the agent's vocabulary and refuses the
 * other half.
 *
 * Both spellings whichever one arrives, so a caller may pass either. A
 * directory under neither spelling is answered with itself alone.
 */
fun bothSpellings(packageName: String, path: String): List<String> {
    val data = "/data/data/$packageName"
    val user = "$PRIMARY_USER/$packageName"
    val other = when {
        path.startsWith("$data/") || path == data -> user + path.removePrefix(data)
        path.startsWith("$user/") || path == user -> data + path.removePrefix(user)
        else -> return listOf(path)
    }
    return listOf(path, other)
}

/** [bothSpellings] for a caller holding a [Context] rather than a package name. */
fun bothSpellings(context: Context, directory: File): List<String> =
    bothSpellings(context.packageName, directory.path)

/** The spelling of the data directory Android hands the app. */
private const val PRIMARY_USER = "/data/user/0"

/** The spelling of the app's data directory that fits the userland's byte budget. */
private fun dataDirectory(context: Context): File = File("/data/data/${context.packageName}")
