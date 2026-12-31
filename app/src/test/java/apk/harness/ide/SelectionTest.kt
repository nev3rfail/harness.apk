package apk.harness.ide

import apk.harness.ui.Item
import apk.harness.ui.MarkdownBlock
import apk.harness.ui.Spanned
import apk.harness.ui.markdownBlocks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SelectionTest {

    @Test
    fun `a block on its own selects its own lines`() {
        val unit = unitOf(0, Spanned(MarkdownBlock.Prose("a"), 4..7))
        assertEquals(4..7, spanOf(unit, unit))
    }

    @Test
    fun `an anchor above a target spans both`() {
        val anchor = unitOf(0, Spanned(MarkdownBlock.Prose("a"), 2..3))
        val target = unitOf(2, Spanned(MarkdownBlock.Prose("b"), 8..11))
        assertEquals(2..11, spanOf(anchor, target))
    }

    @Test
    fun `an anchor below a target spans both, the same way round`() {
        val anchor = unitOf(2, Spanned(MarkdownBlock.Prose("b"), 8..11))
        val target = unitOf(0, Spanned(MarkdownBlock.Prose("a"), 2..3))
        assertEquals(2..11, spanOf(anchor, target))
    }

    @Test
    fun `a fence's first body line is the line after its opening`() {
        val fence = Spanned(MarkdownBlock.Code("kotlin", "val a = 1"), 10..12)
        assertEquals(11..11, fenceUnit(0, fence, bodyLine = 0).lines)
    }

    @Test
    fun `a line inside a fence is not the whole fence`() {
        val fence = Spanned(MarkdownBlock.Code("kotlin", "a\nb\nc"), 0..4)
        val line = fenceUnit(0, fence, bodyLine = 1)
        val whole = unitOf(0, fence)
        assertEquals(2..2, line.lines)
        assert(line != whole)
    }

    @Test
    fun `two lines inside one fence span the lines between them`() {
        val fence = Spanned(MarkdownBlock.Code("kotlin", "a\nb\nc\nd"), 0..5)
        assertEquals(1..4, spanOf(fenceUnit(0, fence, 0), fenceUnit(0, fence, 3)))
    }

    @Test
    fun `a slice of the first line is the first line`() {
        assertEquals("first", sliceOf("first\nsecond\nthird\n", 0..0))
    }

    @Test
    fun `a slice keeps the newlines between its lines and none after`() {
        assertEquals("second\nthird", sliceOf("first\nsecond\nthird\nfourth\n", 1..2))
    }

    @Test
    fun `a slice past the end of a document takes what is there`() {
        assertEquals("third", sliceOf("first\nsecond\nthird\n", 2..9))
    }

    @Test
    fun `a selection over a real document names the paragraph it points at`() {
        val source = "# Title\n\nfirst para\n\nsecond para\n"
        val blocks = markdownBlocks(source)
        val unit = unitOf(2, blocks[2])
        val selection = Selection("/doc.md", unit.lines.first, unit.lines.last)
        assertEquals(4, selection.first)
        assertEquals(4, selection.last)
        assertEquals("second para", sliceOf(source, selection.first..selection.last))
    }

    @Test
    fun `a range is drawn for a person one line later than it is sent`() {
        assertEquals("L113-119", Selection("/doc.md", 112, 118).label(0))
    }

    @Test
    fun `one line is drawn as one number`() {
        assertEquals("L1", Selection("/doc.md", 0, 0).label(0))
    }

    @Test
    fun `a fenced source is drawn at the file's line, not the document's`() {
        // documentFor wraps source in a fence, so the file's line 0 is the
        // document's line 1 and the offset between them is minus one.
        assertEquals("L1-34", Selection("/Foo.kt", 1, 34).label(-1))
    }

    @Test
    fun `a described document draws no range at all`() {
        assertNull(Selection("/blob.bin", 0, 0).label(null))
    }

    @Test
    fun `a long press takes the unit it landed on and nothing else`() {
        val target = unitOf(3, Spanned(MarkdownBlock.Prose("a"), 8..11))
        val held = Selection("/doc.md", 0, 2)
        val next = pointAt("/doc.md", anchor = null, selection = held, target, anchoring = true)
        assertEquals(Selection("/doc.md", 8, 11), next)
    }

    @Test
    fun `a tap extends from the anchor to the unit it landed on`() {
        val anchor = unitOf(0, Spanned(MarkdownBlock.Prose("a"), 2..3))
        val target = unitOf(2, Spanned(MarkdownBlock.Prose("b"), 8..11))
        val held = Selection("/doc.md", 2, 3)
        assertEquals(
            Selection("/doc.md", 2, 11),
            pointAt("/doc.md", anchor, held, target, anchoring = false),
        )
    }

    @Test
    fun `a tap above the anchor extends upwards`() {
        val anchor = unitOf(2, Spanned(MarkdownBlock.Prose("b"), 8..11))
        val target = unitOf(0, Spanned(MarkdownBlock.Prose("a"), 2..3))
        val held = Selection("/doc.md", 8, 11)
        assertEquals(
            Selection("/doc.md", 2, 11),
            pointAt("/doc.md", anchor, held, target, anchoring = false),
        )
    }

    @Test
    fun `a tap on the first of two selected rows leaves the second selected`() {
        // A table at lines 2..7: header and divider, then a row per line.
        val apple = itemUnit(0, Item(4..4, emptyList()))
        val banana = itemUnit(0, Item(5..5, emptyList()))
        val held = pointAt("/doc.md", apple, Selection("/doc.md", 4, 4), banana, anchoring = false)
        assertEquals(Selection("/doc.md", 4, 5), held)
        assertEquals(
            Selection("/doc.md", 5, 5),
            pointAt("/doc.md", apple, held, apple, anchoring = false),
        )
    }

    @Test
    fun `a tap on the last of two selected items leaves the first selected`() {
        val first = itemUnit(1, Item(9..9, emptyList()))
        val second = itemUnit(1, Item(10..10, emptyList()))
        assertEquals(
            Selection("/doc.md", 9, 9),
            pointAt("/doc.md", first, Selection("/doc.md", 9, 10), second, anchoring = false),
        )
    }

    @Test
    fun `a tap on the only selected unit drops the selection`() {
        val target = unitOf(1, Spanned(MarkdownBlock.Prose("b"), 4..5))
        assertNull(pointAt("/doc.md", target, Selection("/doc.md", 4, 5), target, anchoring = false))
    }

    @Test
    fun `a tap on a selected fence line at an edge drops that line alone`() {
        val fence = Spanned(MarkdownBlock.Code("kotlin", "a\nb\nc"), 10..14)
        assertEquals(
            Selection("/doc.md", 12, 13),
            pointAt("/doc.md", null, Selection("/doc.md", 11, 13), fenceUnit(0, fence, 0), anchoring = false),
        )
    }

    @Test
    fun `a tap with no anchor and no selection takes the unit alone`() {
        val target = unitOf(1, Spanned(MarkdownBlock.Prose("b"), 4..5))
        assertEquals(
            Selection("/doc.md", 4, 5),
            pointAt("/doc.md", anchor = null, selection = null, target, anchoring = false),
        )
    }

    @Test
    fun `the first tap after a restore extends from where the selection starts`() {
        // A restored document has a selection and no anchor: the run of pointing
        // that made it ended when the panel was put away.
        val held = Selection("/doc.md", 4, 5)
        val target = unitOf(3, Spanned(MarkdownBlock.Prose("c"), 10..12))
        assertEquals(
            Selection("/doc.md", 4, 12),
            pointAt("/doc.md", anchor = null, selection = held, target, anchoring = false),
        )
    }

    @Test
    fun `a fence draws its own body lines rather than the document's`() {
        val fence = Spanned(MarkdownBlock.Code("kotlin", "a\nb\nc"), 10..14)
        assertEquals(1..2, bodyLinesOf(fence, 12..13))
    }

    @Test
    fun `a fence taken whole draws from its first body line`() {
        val fence = Spanned(MarkdownBlock.Code("kotlin", "a\nb\nc"), 10..14)
        assertEquals(0..3, bodyLinesOf(fence, 10..14))
    }

    @Test
    fun `a selection ending above a fence draws nothing in it`() {
        val fence = Spanned(MarkdownBlock.Code("kotlin", "a"), 10..12)
        assertEquals(null, bodyLinesOf(fence, 2..9))
    }

    @Test
    fun `a selection starting below a fence draws nothing in it`() {
        val fence = Spanned(MarkdownBlock.Code("kotlin", "a"), 10..12)
        assertEquals(null, bodyLinesOf(fence, 13..20))
    }

    @Test
    fun `a selection reaching into a fence from above draws its first lines`() {
        val fence = Spanned(MarkdownBlock.Code("kotlin", "a\nb\nc"), 10..14)
        assertEquals(0..1, bodyLinesOf(fence, 4..12))
    }

    @Test
    fun `the same item twice is the same unit`() {
        val item = Item(4..6, emptyList())
        // Two touches on one item give one Unit, which is what makes a tap on
        // what is already selected drop it.
        assertEquals(itemUnit(2, item), itemUnit(2, item))
    }

    @Test
    fun `an item's unit spans its subtree`() {
        val parent = Item(4..6, listOf(Item(5..5, emptyList()), Item(6..6, emptyList())))
        assertEquals(4..6, itemUnit(2, parent).lines)
    }

    @Test
    fun `a long press on an item takes it and everything under it`() {
        val parent = Item(4..6, listOf(Item(5..5, emptyList())))
        val next = pointAt("/doc.md", null, null, itemUnit(2, parent), anchoring = true)
        assertEquals(Selection("/doc.md", 4, 6), next)
    }

    @Test
    fun `a span from a paragraph to an item covers both`() {
        val paragraph = unitOf(0, Spanned(MarkdownBlock.Prose("a"), 0..1))
        val item = itemUnit(1, Item(4..6, emptyList()))
        assertEquals(0..6, spanOf(paragraph, item))
    }

    @Test
    fun `a span from an item to a paragraph covers both, the same way round`() {
        val item = itemUnit(1, Item(4..6, emptyList()))
        val paragraph = unitOf(3, Spanned(MarkdownBlock.Prose("b"), 9..10))
        assertEquals(4..10, spanOf(item, paragraph))
    }

    @Test
    fun `a span from an item in one list to an item in another covers both`() {
        val first = itemUnit(1, Item(4..5, emptyList()))
        val second = itemUnit(5, Item(20..22, emptyList()))
        assertEquals(4..22, spanOf(first, second))
    }

    @Test
    fun `a tap on a middle unit keeps the side holding the anchor below it`() {
        val anchor = itemUnit(0, Item(7..7, emptyList()))
        val middle = itemUnit(0, Item(5..5, emptyList()))
        assertEquals(
            Selection("/doc.md", 6, 7),
            pointAt("/doc.md", anchor, Selection("/doc.md", 4, 7), middle, anchoring = false),
        )
    }

    @Test
    fun `a tap on a middle unit keeps the side holding the anchor above it`() {
        val anchor = itemUnit(0, Item(4..4, emptyList()))
        val middle = itemUnit(0, Item(6..6, emptyList()))
        assertEquals(
            Selection("/doc.md", 4, 5),
            pointAt("/doc.md", anchor, Selection("/doc.md", 4, 7), middle, anchoring = false),
        )
    }

    @Test
    fun `a tap on a middle unit with no anchor keeps the side above`() {
        val middle = itemUnit(0, Item(6..6, emptyList()))
        assertEquals(
            Selection("/doc.md", 4, 5),
            pointAt("/doc.md", null, Selection("/doc.md", 4, 7), middle, anchoring = false),
        )
    }

    @Test
    fun `a tap on a child of a selected parent leaves the other child`() {
        val blocks = markdownBlocks("- p\n  - c1\n  - c2\n")
        val parent = itemUnit(0, blocks[0].items[0])
        val last = itemUnit(0, blocks[0].items[0].children[1])
        // The parent's own line is held only with its whole subtree, so what is
        // left is the child still selected on screen.
        assertEquals(
            Selection("/doc.md", 1, 1),
            pointAt("/doc.md", parent, Selection("/doc.md", 0, 2), last, anchoring = false, unitsIn(blocks)),
        )
    }

    @Test
    fun `a tap on the first row of a selected table leaves the rows, not the header`() {
        val blocks = markdownBlocks("| a | b |\n|---|---|\n| 1 | 2 |\n| 3 | 4 |\n| 5 | 6 |\n")
        val table = unitOf(0, blocks[0])
        val first = itemUnit(0, blocks[0].items[0])
        assertEquals(
            Selection("/doc.md", 3, 4),
            pointAt("/doc.md", table, Selection("/doc.md", 0, 4), first, anchoring = false, unitsIn(blocks)),
        )
    }

    @Test
    fun `a moved edge skips the blank line between two paragraphs`() {
        val blocks = markdownBlocks("a\nb\n\nc\nd\n")
        val first = unitOf(0, blocks[0])
        assertEquals(
            Selection("/doc.md", 3, 4),
            pointAt("/doc.md", first, Selection("/doc.md", 0, 4), first, anchoring = false, unitsIn(blocks)),
        )
    }

    @Test
    fun `a side holding only a fence's marker is no side`() {
        val blocks = markdownBlocks("```\nx\ny\n```\n")
        // The selection holds the opening marker and the first body line; the
        // line taken out leaves the marker alone, which nothing can point at.
        assertNull(
            pointAt("/doc.md", null, Selection("/doc.md", 0, 1), fenceUnit(0, blocks[0], 0), anchoring = false, unitsIn(blocks)),
        )
    }

    @Test
    fun `the units of a closed fence are its body lines`() {
        assertEquals(listOf(1..1, 2..2), unitsIn(markdownBlocks("```\nx\ny\n```\n")))
    }

    @Test
    fun `the units of an unclosed fence run to the end of the document`() {
        assertEquals(listOf(1..1, 2..2), unitsIn(markdownBlocks("```\nx\ny\n")))
    }

    @Test
    fun `an empty fence has the one line its body lays out`() {
        val blocks = markdownBlocks("```\n```\n")
        assertEquals(listOf(fenceUnit(0, blocks[0], 0).lines), unitsIn(blocks))
    }

    @Test
    fun `a tap above a restored selection keeps all of it`() {
        val target = unitOf(0, Spanned(MarkdownBlock.Prose("a"), 0..1))
        assertEquals(
            Selection("/doc.md", 0, 9),
            pointAt("/doc.md", null, Selection("/doc.md", 4, 9), target, anchoring = false),
        )
    }

    @Test
    fun `an anchor is held only while the selection holds all of it`() {
        val parent = itemUnit(2, Item(4..6, emptyList()))
        assertTrue(Selection("/doc.md", 4, 6).holds(parent))
        assertFalse(Selection("/doc.md", 4, 5).holds(parent))
        assertFalse((null as Selection?).holds(parent))
    }

    @Test
    fun `two items of one list are different units`() {
        assert(itemUnit(2, Item(4..4, emptyList())) != itemUnit(2, Item(5..5, emptyList())))
    }
}
