package apk.harness.bootstrap

import java.io.File
import java.io.InputStream

/**
 * What the app tells the agent about itself, carried in the APK as two trees of
 * assets and copied into the agent's home.
 *
 * The trees are walked rather than named file by file, so adding a skill is
 * adding a file to the assets and nothing else. Paths are relative to the tree
 * root, which is what lets one tree be copied under one rule and another under
 * another: the app's own statements are replaced on install, and anything the
 * operator or the agent owns is left where it is.
 *
 * Nothing here takes a `Context`, which is what keeps its tests plain JUnit.
 */

/**
 * Every file under [tree], as paths relative to it.
 *
 * A directory answers [list] with its children and a file answers with nothing,
 * which is how the walk tells them apart. An empty directory would read as a
 * file, and none can exist: the packaging drops them.
 */
fun assetEntries(list: (String) -> Array<String>?, tree: String): List<String> {
    val found = mutableListOf<String>()

    fun walk(relative: String) {
        val path = if (relative.isEmpty()) tree else "$tree/$relative"
        val children = list(path) ?: emptyArray()
        if (children.isEmpty()) {
            if (relative.isNotEmpty()) found += relative
            return
        }
        for (child in children) {
            walk(if (relative.isEmpty()) child else "$relative/$child")
        }
    }

    walk("")
    return found
}

/**
 * Copies [entries] out of [tree] into [into], and reports how many were written.
 *
 * With [overwrite] false an entry already on the device is left exactly as it is,
 * which is what makes a file the agent or the operator owns survive an install.
 */
fun copyAssets(
    entries: List<String>,
    open: (String) -> InputStream,
    tree: String,
    into: File,
    overwrite: Boolean,
): Int {
    var written = 0
    for (entry in entries) {
        val destination = File(into, entry)
        if (destination.exists() && !overwrite) continue
        destination.parentFile?.mkdirs()
        open("$tree/$entry").use { input ->
            destination.outputStream().use { output -> input.copyTo(output) }
        }
        written++
    }
    return written
}

/**
 * SHA-256 of every `agent.sh` the app has shipped, the current asset included.
 * A device holding one of these holds no edit of the operator's.
 */
val SHIPPED_AGENT_SCRIPTS = setOf(
    // These run the loader with the binary as its program and the updater
    // switched off.
    "259881bffb8a2cea11d0a8bf7d17c29afd27ed7e14ac63bb1648decf90ad91ee",
    "badb454be2e45cb41d5eb537699ce1f2fe0c9c155f0c6442caac9b966e451377",
    "ef3209782b3c05f04d4d50827a411691b004356df965e61176a0504c6ba61904",
    "dd610089eedd0d4dcf80bc96e6f12156f25c2616beba4f0cb90155efb7d9f1d6",
    // These run ~/agents/claude.sh.
    "b96936cf72fc6701aaa3538e826c7a6e09c9189e37ed5b69ae0189c5cf7039c1",
    "d9487ea89f785d26813428622b8cea038095427f94d8d183f72c16d988c16a45",
    // These source ~/agents/claude.profile.
    "a19e0f5fbd3f6efa1578835d9fd9b6d30b4c1fbd498f192a6bab1193b69acedd",
    "8e3677ab08f64fb15a8a6f21cbd59b235df290c19565290602c859a7c86a9b5f",
    "d21b23e66d5986bd5e8e86ce0b164c13ac87ce02f437a549afa7dc860aee304e",
)

/**
 * Writes [name] into [into] from the assets root when it is absent or byte
 * for byte one of the other [shipped] copies.
 *
 * Any other content is the operator's and is left exactly as it is, so an edit
 * made on the device stands and deleting the file is how the device asks for
 * the shipped one back. The execute bit is set whichever way the file got
 * there: a copy carries content and not permissions, and an editor on the
 * device can take the bit off a file this leaves alone.
 */
fun stageOperatorScript(name: String, shipped: Set<String>, open: (String) -> InputStream, into: File) {
    val script = File(into, name)
    // A shell in another tab may be reading it, so a copy that is already the
    // current one is not rewritten, and a replacement is renamed over it.
    val current = open(name).use { it.readBytes() }
    val replace = !script.isFile ||
        (sha256(script) in shipped && !script.readBytes().contentEquals(current))
    if (replace) replaceFile(script, current)
    script.setExecutable(true, true)
}

/**
 * Makes [line] the first line of [file], making the file when it is absent:
 * a copy of [line] further down moves up, and every other byte stays as it is,
 * after it. First, because a file may return early for a shell that is not
 * interactive, and an alias it defines would be expanded in what [line]
 * sources. A leading byte-order mark is dropped, as it would sit in front of
 * [line]. The file is replaced by a rename, so it is never left half-written,
 * and a symlinked file is replaced at the file it names.
 */
fun ensureLine(file: File, line: String) {
    // ISO-8859-1 maps every byte to one char and back, so bytes that are not
    // text survive the round trip.
    val text = if (file.isFile) String(file.readBytes(), Charsets.ISO_8859_1) else ""
    val lines = text.removePrefix(BYTE_ORDER_MARK).split("\n")
    if (lines.first().removeSuffix("\r") == line) return
    val rest = lines.filterNot { it.removeSuffix("\r") == line }.joinToString("\n")
    replaceFile(file.canonicalFile, "$line\n$rest".toByteArray(Charsets.ISO_8859_1))
}

/** UTF-8's byte-order mark, as its three bytes read one char each. */
private const val BYTE_ORDER_MARK = "ï»¿"

/**
 * Makes [legacy], when it is there, a script that execs `~/bin/claude`, so a
 * caller that runs it by path reaches the same start. A file rather than a
 * symlink: a build that ships `agents/claude.sh` writes its copy over [legacy]
 * on install, and through a symlink that copy would land in `~/bin/claude`. A
 * dangling symlink counts as there, and the rename replaces the link itself.
 */
fun retireLauncher(legacy: File) {
    if (legacy.parentFile?.list()?.contains(legacy.name) != true) return
    replaceFile(legacy, "#!/system/bin/sh\nexec \"\$HOME/bin/claude\" \"\$@\"\n".toByteArray())
    legacy.setExecutable(true, true)
}

/**
 * Writes [bytes] beside [target] and renames them over it, so a reader sees
 * the old file or the new one and never a part. A rename replaces the target
 * on Android; a filesystem that refuses that gets the target deleted first.
 */
fun replaceFile(target: File, bytes: ByteArray) {
    val partial = File.createTempFile(target.name, ".tmp", target.parentFile)
    try {
        partial.writeBytes(bytes)
        if (!partial.renameTo(target)) {
            target.delete()
            check(partial.renameTo(target)) { "could not rename ${partial.name}" }
        }
    } finally {
        partial.delete()
    }
}

/**
 * Whether the payload has yet to be staged for [installed].
 *
 * The stamp holds the installed APK's own timestamp rather than a version name,
 * so a reinstall of one build delivers its content again -- which is what a
 * device being iterated on needs -- while a launch that changes nothing does no
 * work. An unreadable stamp is a stamp that does not match, so the answer to one
 * is another copy.
 */
fun payloadDue(stamp: File, installed: String): Boolean =
    stamp.takeIf { it.isFile }?.runCatching { readText().trim() }?.getOrNull() != installed
