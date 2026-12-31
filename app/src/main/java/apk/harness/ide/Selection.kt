package apk.harness.ide

import apk.harness.ui.Item
import apk.harness.ui.MarkdownBlock
import apk.harness.ui.Spanned
import apk.harness.ui.bodyLineCount
import org.json.JSONObject

/**
 * A range of source lines in a document.
 *
 * Zero-based and inclusive, because that is what goes on the wire. The selected
 * text is sliced at send time and never stored, so it cannot drift from the
 * lines it claims to be.
 */
data class Selection(val path: String, val first: Int, val last: Int)

/**
 * A thing in a document a person can point at.
 *
 * [block] is its index in the document's blocks and [line] is a line inside a
 * block that answers per line -- a fence's body line, or a list item's own first
 * line -- or null for the block taken whole. Two units are the same unit when
 * both agree, so two touches on one unit point at the same thing.
 */
data class Unit(val block: Int, val line: Int?, val lines: IntRange)

/** The unit for a block taken whole. */
fun unitOf(index: Int, spanned: Spanned): Unit = Unit(index, null, spanned.lines)

/**
 * The unit for one line inside a fence.
 *
 * A fence's span covers its opening and closing lines, so its body starts one
 * line in. [bodyLine] is the line within the body, which is what a text layout
 * reports.
 */
fun fenceUnit(index: Int, fence: Spanned, bodyLine: Int): Unit {
    val line = fence.lines.first + 1 + bodyLine
    return Unit(index, bodyLine, line..line)
}

/**
 * The unit for one item of a list, and everything nested under it.
 *
 * The item's own first line names it, so two touches anywhere on one item give
 * the same unit. Its lines are the subtree's, so a selection made from it takes
 * everything under it.
 */
fun itemUnit(index: Int, item: Item): Unit = Unit(index, item.lines.first, item.lines)

/** The lines from an anchor to a target, whichever way round they are. */
fun spanOf(anchor: Unit, target: Unit): IntRange =
    minOf(anchor.lines.first, target.lines.first)..maxOf(anchor.lines.last, target.lines.last)

/** The text of [lines] in [source], for the `text` field on the wire. */
fun sliceOf(source: String, lines: IntRange): String {
    // A closing newline ends the last line rather than opening another one, so
    // the empty string `lines` leaves after it is not a line of the document and
    // is not a line anything can select.
    val all = source.lines().let { if (it.size > 1 && it.last().isEmpty()) it.dropLast(1) else it }
    // A range beyond the document is coerced rather than refused: a selection
    // outlives an edit to the file under it.
    val first = lines.first.coerceIn(all.indices)
    val last = lines.last.coerceIn(first, all.lastIndex)
    return all.subList(first, last + 1).joinToString("\n")
}

/**
 * The selection as a person reads it, `L113-119`, or null when the document
 * holds no line of the file.
 *
 * [lineOffset] is the document's own, and it is asked for rather than defaulted
 * so that no call site can quietly draw the document's numbering instead of the
 * file's: a fenced source sits one line in, and a band reading `L2` for file
 * line 1 disagrees with what the agent was told. The band is the only place the
 * operator can read that back, so it may not disagree.
 *
 * One is added here, and nowhere else on the way to a screen: [Selection] is
 * zero-based because that is what goes on the wire. A single line drops the
 * range, because `L113-113` says the same thing twice.
 *
 * A null offset is a document that describes a file rather than showing it. Its
 * lines are not the file's, so there is no range to draw.
 */
fun Selection.label(lineOffset: Int?): String? {
    if (lineOffset == null) return null
    val first = this.first + lineOffset + 1
    val last = this.last + lineOffset + 1
    return if (first == last) "L$first" else "L$first-$last"
}

/**
 * What pointing at [target] leaves selected, or null for nothing.
 *
 * The rule for one point, in the one place both halves of it can be seen. A long
 * press ([anchoring]) takes the unit alone and is where the anchor is dropped. A
 * tap extends from the anchor to the unit, and a tap on a unit the selection
 * already covers takes that unit out of it -- which is why this is decided here
 * and not in a block: a block knows it was pointed at and nothing else.
 *
 * The selection is one range, because one range is what the wire carries, so a
 * unit is taken out by moving an edge. A unit at an edge moves that edge past
 * it. A unit with selected lines on both sides leaves the side that holds the
 * anchor: the anchor is one end of every range a tap makes, so the tap pulls the
 * free end back to before the unit. With no anchor, or an anchor the unit lies
 * inside, the side above stays.
 *
 * A side keeps only what it holds of [units], the document's units, each whole:
 * its edges move in to the first and last of them, and a side holding none is no
 * side at all. So a range never starts or ends on a blank line between blocks,
 * on a fence's marker past its body, or on lines whose unit it holds only in
 * part, such as a table's header without its rows. Null [units] takes every
 * line as one.
 *
 * [anchor] is null after a restore, which brings a selection back without the
 * run of pointing that made it, and after a tap took the anchor's unit out. A
 * tap then extends the selection to take in the unit and keeps all it held.
 */
fun pointAt(
    path: String,
    anchor: Unit?,
    selection: Selection?,
    target: Unit,
    anchoring: Boolean,
    units: List<IntRange>? = null,
): Selection? {
    val alone = Selection(path, target.lines.first, target.lines.last)
    if (anchoring) return alone
    if (selection != null && selection.holds(target)) {
        val above = (selection.first until target.lines.first).trimmed(units)
        val below = (target.lines.last + 1..selection.last).trimmed(units)
        val kept = when {
            above == null -> below
            below == null -> above
            anchor != null && anchor.lines.first > target.lines.last -> below
            else -> above
        }
        return kept?.let { Selection(path, it.first, it.last) }
    }
    val from = anchor?.lines ?: selection?.let { it.first..it.last } ?: return alone
    val span = minOf(from.first, target.lines.first)..maxOf(from.last, target.lines.last)
    return Selection(path, span.first, span.last)
}

/** The hull of the [units] this range holds whole, or null when it holds none. */
private fun IntRange.trimmed(units: List<IntRange>?): IntRange? {
    if (isEmpty()) return null
    if (units == null) return this
    val held = units.filter { it.first >= first && it.last <= last }
    if (held.isEmpty()) return null
    return held.minOf { it.first }..held.maxOf { it.last }
}

/**
 * The lines of every unit in a document a person can point at: each block taken
 * whole, each list item with its subtree and each table or widget row, and each
 * line a fence's body lays out. An empty body lays out one line, which is the
 * line of the closing marker; no other marker line is a unit.
 */
fun unitsIn(blocks: List<Spanned>): List<IntRange> = blocks.flatMap { spanned ->
    val code = spanned.block as? MarkdownBlock.Code
    if (code == null) {
        listOf(spanned.lines) + spanned.items.flatMap { linesOf(it) }
    } else {
        val body = spanned.lines.first + 1
        (body..minOf(body + bodyLineCount(code.text) - 1, spanned.lines.last)).map { it..it }
    }
}

private fun linesOf(item: Item): List<IntRange> = listOf(item.lines) + item.children.flatMap { linesOf(it) }

/** Whether [unit] is held whole by [selection], which is when it can stay the anchor. */
fun Selection?.holds(unit: Unit): Boolean =
    this != null && unit.lines.first >= first && unit.lines.last <= last

/**
 * The lines of [fence]'s body that [lines] covers, or null when it covers none.
 *
 * A fence is drawn from its body alone, so a selection measured in document
 * lines has to be moved into that body's own numbering before the fence can draw
 * it. Doing it here is what keeps a fence from learning about document
 * positions. The body starts one line after the opening fence, so the last line
 * of a closed fence's span is its closing marker and lands past the body; the
 * fence clamps to the lines it actually laid out.
 */
fun bodyLinesOf(fence: Spanned, lines: IntRange): IntRange? {
    val body = fence.lines.first + 1
    val from = maxOf(lines.first, body)
    val to = minOf(lines.last, fence.lines.last)
    if (from > to) return null
    return (from - body)..(to - body)
}

/**
 * What to send about a document, or null to send nothing.
 *
 * The decision apart from the socket that carries it: [IdeServer] speaks to
 * `android.util.Log` and cannot be run off a device, and this is the part with
 * cases in it. [lines] and [text] are absent together -- a document open with
 * nothing highlighted -- or present together, so what is sent never names a
 * range without saying what is on it.
 */
data class Report(val path: String, val lines: IntRange?, val text: String?)

/**
 * What [key]'s agent should be told, given the whole of what the app believes,
 * or null when there is nothing to tell.
 *
 * The notification mirrors the state, so this is a function of the state and
 * nothing else. A document is [key]'s when it is on screen and [owner] is
 * [key], or when it is the entry [key] has parked. Both answer the same thing,
 * which is what leaves minimising and restoring silent.
 *
 * A closing entry is the exception: the document is closed and the app has
 * dropped the range, so it reports the path alone until the entry itself goes.
 *
 * [told] is what that chat was last told, which is what makes a document that
 * has gone answerable at all: there is no state left to describe it, and a chat
 * holding a range the app no longer believes is holding it for good. So a chat
 * with nothing on screen and nothing put away reports the path it was last told
 * about, with nothing on it, and a chat already told that reports nothing.
 *
 * A document nobody owns reaches no chat: no chat holds [NO_CHAT], so a surface
 * the app put up itself is announced to nobody.
 *
 * The lines reported are the file's, shifted by the document's own offset, while
 * the text is sliced at the document's lines -- that is where the text is, and
 * for a fenced source those are the same characters either way. A document with
 * no offset holds no line of the file, so a selection in one reports the path
 * alone: the same thing it reports with nothing selected.
 */
fun reportFor(
    key: Long,
    visible: Surface?,
    owner: Long,
    selection: Selection?,
    parked: Surfaces.Parked?,
    told: Report? = null,
): Report? {
    val shown = (visible as? Surface.Document)?.takeIf { owner == key }
    if (shown != null) return reportOf(shown, selection)
    // A closing entry reports the path with no selection -- the same thing a
    // cleared selection reports, and for the same reason.
    val put = parked
    if (put != null) return reportOf(put.document, if (put.closing) null else put.selection)
    // Nothing on screen and nothing put away. The retraction a close sends is
    // sent while there is still an entry to send it from, and a send that
    // reached nobody is never retried, so the last range told is retracted here
    // as well -- once, because what this answers is then what was told.
    val range = told?.takeIf { it.lines != null } ?: return null
    return Report(range.path, null, null)
}

/** [document]'s path, with [selection]'s lines and their text when it has both. */
private fun reportOf(document: Surface.Document, selection: Selection?): Report {
    val offset = document.lineOffset
    if (selection == null || offset == null) return Report(document.path, null, null)
    val lines = selection.first..selection.last
    return Report(document.path, lines.shift(offset), sliceOf(document.markdown, lines))
}

private fun IntRange.shift(by: Int) = (first + by)..(last + by)

/**
 * The `selection_changed` params for a document with nothing highlighted.
 *
 * An empty range rather than an absent or null one. The CLI keeps the last
 * range it was given until it is given another, so a message carrying no range
 * leaves the old one standing: the app has discarded the selection and the agent
 * still holds it. What says the selection is gone is a range that is empty and
 * says so, which is also what tells it apart from a claim about the file.
 *
 * The position is the start of the document. Nothing here has a cursor to name,
 * and [EMPTY] is what makes the position moot.
 */
fun selectionParams(path: String): JSONObject =
    JSONObject()
        .put(
            "selection",
            JSONObject()
                .put("start", JSONObject().put("line", 0).put("character", 0))
                .put("end", JSONObject().put("line", 0).put("character", 0))
                .put(EMPTY, true),
        )
        .put("text", "")
        .put("filePath", path)

/** The flag that tells a range holding nothing from a range holding a line. */
private const val EMPTY = "isEmpty"

/**
 * The `selection_changed` params for the lines [first] through [last].
 *
 * [last] is the last selected line, inclusive, because that is the selection the
 * app holds and what a person points at. The wire is not: `selection` is a pair
 * of *positions*, and character 0 of the last selected line is the point before
 * that line, so sending it drops the line -- a four-line selection arrives as
 * three, and a one-line selection arrives as `1 to 0`, which reads as nothing
 * selected. The end therefore names the line after the last selected one, and
 * this is the one place that conversion happens.
 *
 * Both characters stay at 0 rather than becoming a second thing to get wrong.
 * `text` carries the content and the CLI reads the file to name the range, so
 * nothing here needs a column.
 */
fun selectionParams(path: String, first: Int, last: Int, text: String): JSONObject =
    JSONObject()
        .put(
            "selection",
            JSONObject()
                .put("start", JSONObject().put("line", first).put("character", 0))
                .put("end", JSONObject().put("line", last + 1).put("character", 0))
                .put(EMPTY, false),
        )
        .put("text", text)
        .put("filePath", path)
