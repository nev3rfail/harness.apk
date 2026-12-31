package apk.harness.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DocumentPiecesTest {

    private fun fence(lines: Int) =
        Spanned(MarkdownBlock.Code("kotlin", (1..lines).joinToString("\n")), 0..lines + 1)

    @Test
    fun `every block but a fence is one piece`() {
        val blocks = listOf(
            Spanned(MarkdownBlock.Prose("a"), 0..0),
            Spanned(MarkdownBlock.Table(listOf("h"), listOf(listOf("1"))), 2..4),
        )
        assertEquals(listOf(Piece(0), Piece(1)), piecesOf(blocks, 3))
    }

    @Test
    fun `a fence up to the limit is one piece`() {
        assertEquals(listOf(Piece(0, 0..2)), piecesOf(listOf(fence(3)), 3))
    }

    @Test
    fun `an empty fence is one piece of one line`() {
        val empty = Spanned(MarkdownBlock.Code(null, ""), 0..1)
        assertEquals(listOf(Piece(0, 0..0)), piecesOf(listOf(empty), 3))
    }

    @Test
    fun `a long fence is cut at the limit and the last piece holds the rest`() {
        val blocks = listOf(Spanned(MarkdownBlock.Prose("a"), 0..0), fence(7))
        assertEquals(
            listOf(Piece(0), Piece(1, 0..2), Piece(1, 3..5), Piece(1, 6..6)),
            piecesOf(blocks, 3),
        )
    }

    @Test
    fun `a selection is moved into a piece and clamped to it`() {
        assertEquals(0..1, pieceLinesOf(4..5, 4..6))
        assertEquals(1..2, pieceLinesOf(4..9, 3..5))
        assertEquals(0..2, pieceLinesOf(2..9, 3..5))
        assertEquals(0..0, pieceLinesOf(0..3, 3..5))
    }

    @Test
    fun `a selection outside a piece is none of it`() {
        assertNull(pieceLinesOf(0..2, 3..5))
        assertNull(pieceLinesOf(6..8, 3..5))
        assertNull(pieceLinesOf(null, 3..5))
    }
}
