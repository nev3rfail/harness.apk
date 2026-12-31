package apk.harness.ui

/**
 * One thing a document's list draws: block [block] whole, or the lines [body] of
 * that block's fence, counted from zero at the line after the opening fence.
 *
 * A source file is one fence from top to bottom, so a list that is lazy per
 * block would still lay a whole file out as one item. Cutting a fence into runs
 * of lines is what lets a list compose only what is on screen.
 */
data class Piece(val block: Int, val body: IntRange? = null)

/**
 * The longest run of fence lines one piece draws.
 *
 * A piece is laid out whole when any of it is on screen, so this bounds the work
 * one scroll step can cost. Tunable.
 */
const val FENCE_PIECE_LINES = 64

/** [blocks] as the pieces a list draws, a fence cut every [fenceLines] body lines. */
fun piecesOf(blocks: List<Spanned>, fenceLines: Int = FENCE_PIECE_LINES): List<Piece> =
    blocks.flatMapIndexed { index, spanned ->
        val code = spanned.block as? MarkdownBlock.Code ?: return@flatMapIndexed listOf(Piece(index))
        val count = bodyLineCount(code.text)
        (0 until count step fenceLines).map { first ->
            Piece(index, first..minOf(first + fenceLines, count) - 1)
        }
    }

/** How many lines a fence body lays out: an empty body is one empty line. */
fun bodyLineCount(text: String): Int = text.count { it == '\n' } + 1

/**
 * The part of [selected], in a fence's body lines, that falls in [piece], counted
 * from the piece's first line; null when none of it does.
 */
fun pieceLinesOf(selected: IntRange?, piece: IntRange): IntRange? {
    if (selected == null) return null
    val from = maxOf(selected.first, piece.first)
    val to = minOf(selected.last, piece.last)
    if (from > to) return null
    return (from - piece.first)..(to - piece.first)
}
