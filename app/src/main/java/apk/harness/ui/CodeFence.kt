package apk.harness.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Small enough to fit a useful number of columns on a phone, large enough to
// read. Tunable.
private val CodeSize = 12.sp

// The gap between the numbers and the code they belong to.
private val GutterGap = 10.dp

/**
 * A run of a fenced block's lines, numbered and coloured.
 *
 * A fence is drawn as one or more of these, one per [Piece], so a list lays out
 * only the runs on screen. Two text layouts per run and not two per line: the
 * numbers are one string of every line number joined by newlines, and the code
 * is one [AnnotatedString]. Both are the same monospace font at the same size,
 * so their lines sit at the same heights without either being told about the
 * other.
 *
 * [code] is this run's lines, coloured or plain; [firstLine] is the body line it
 * starts on, so its numbers continue the fence's; [numberWidth] is the width of
 * the fence's largest number, so every run's numbers line up. [opens] and
 * [closes] say whether this run is the fence's first and last, which is where
 * the fence's rounded ends and its padding go; runs of one fence meet with no
 * gap.
 *
 * Only the code scrolls sideways. A long line takes itself off the screen and
 * leaves the numbers where they are. [scroll] is shared by every run of one
 * fence and [codeWidth] is the fence's widest line, so each run has the same
 * scroll range and the fence moves as one.
 *
 * [selected] is counted in this run's own lines, from zero at its first. The
 * caller converts, so a run draws a selection without ever learning where in a
 * document it sits. [onPointLine] answers in the same numbers: the line a touch
 * landed on, and whether it was a long press. What that does to the selection is
 * decided by whoever holds the anchor.
 */
@Composable
fun CodeFence(
    code: AnnotatedString,
    firstLine: Int,
    numberWidth: Int,
    codeWidth: Dp?,
    scroll: ScrollState,
    opens: Boolean,
    closes: Boolean,
    modifier: Modifier = Modifier,
    selected: IntRange? = null,
    onPointLine: ((line: Int, anchoring: Boolean) -> Unit)? = null,
) {
    val lineCount = remember(code) { bodyLineCount(code.text) }
    val accent = MaterialTheme.colorScheme.primary
    // One string for every number, with a span over the selected ones. Asking a
    // second layout which numbers to colour would be two layouts that have to
    // agree about where a line is.
    val gutter = remember(lineCount, firstLine, numberWidth, selected, accent) {
        buildAnnotatedString {
            append((firstLine + 1..firstLine + lineCount).joinToString("\n") { it.toString().padStart(numberWidth) })
            val band = selected?.clampedTo(lineCount) ?: return@buildAnnotatedString
            // Every number is padded to the same width and joined by a single
            // newline, so a line's own characters start at a fixed stride.
            val stride = numberWidth + 1
            addStyle(SpanStyle(color = accent), band.first * stride, band.last * stride + numberWidth)
        }
    }

    // The layout that drew the body: it is what turns a touch into a line and a
    // line into the height a band is drawn at, exactly, rather than inferred
    // from a font size the layout was free to adjust.
    var layout by remember(code) { mutableStateOf<TextLayoutResult?>(null) }
    // A gesture outlives the composition that started it, so the handler is
    // taken as it is when the touch lands rather than as it was then.
    val point by rememberUpdatedState(onPointLine)
    val highlight = accent.copy(alpha = SELECTION_ALPHA)
    val corner = 4.dp
    val shape = RoundedCornerShape(
        topStart = if (opens) corner else 0.dp,
        topEnd = if (opens) corner else 0.dp,
        bottomStart = if (closes) corner else 0.dp,
        bottomEnd = if (closes) corner else 0.dp,
    )
    val edge = 8.dp

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = if (opens) edge else 0.dp, bottom = if (closes) edge else 0.dp)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(top = if (opens) edge else 0.dp, bottom = if (closes) edge else 0.dp),
    ) {
        Text(
            text = gutter,
            modifier = Modifier.padding(start = 8.dp, end = GutterGap),
            fontFamily = FontFamily.Monospace,
            fontSize = CodeSize,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            softWrap = false,
        )
        Text(
            text = code,
            // The scroll is on the text rather than around the row, so the
            // numbers stay put while the code moves.
            modifier = Modifier
                .horizontalScroll(scroll)
                .padding(end = 8.dp)
                .then(if (codeWidth == null) Modifier else Modifier.width(codeWidth))
                // Both of these sit inside the scroll, where the width is the
                // longest line's rather than the window's: a band covers the
                // whole of the lines it marks, and a touch arrives in the
                // text's own coordinates. Only the vertical offset is read, and
                // a horizontal scroll leaves that alone either way.
                .drawBehind {
                    val lines = layout ?: return@drawBehind
                    val band = selected?.clampedTo(lines.lineCount) ?: return@drawBehind
                    val top = lines.getLineTop(band.first)
                    drawRect(
                        color = highlight,
                        topLeft = Offset(0f, top),
                        size = Size(size.width, lines.getLineBottom(band.last) - top),
                    )
                }
                .then(
                    if (onPointLine == null) Modifier
                    else Modifier.pointerInput(code) {
                        detectTapGestures(
                            onLongPress = { at -> report(layout, at.y, true, point) },
                            onTap = { at -> report(layout, at.y, false, point) },
                        )
                    }
                ),
            onTextLayout = { layout = it },
            fontFamily = FontFamily.Monospace,
            fontSize = CodeSize,
            color = MaterialTheme.colorScheme.onSurface,
            // Never wrapped: a wrapped line would put itself opposite the wrong
            // number, and every number after it.
            softWrap = false,
        )
    }
}

/** The style a fence's code is laid out in, for measuring its widest line. */
internal val CodeStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = CodeSize)

/**
 * The lines of a body that were laid out, or null when the range names none.
 *
 * A fence's span runs to its closing marker, so a selection over the whole fence
 * asks for one line more than the body has, and a selection that reaches the
 * fence from below can name only that marker. The layout is the authority on how
 * many lines there are.
 */
private fun IntRange.clampedTo(lineCount: Int): IntRange? {
    if (first > lineCount - 1 || last < 0) return null
    val from = first.coerceAtLeast(0)
    return from..last.coerceIn(from, lineCount - 1)
}

/** The line [y] fell on, told to [point]. Without a layout there is no line. */
private fun report(
    layout: TextLayoutResult?,
    y: Float,
    anchoring: Boolean,
    point: ((Int, Boolean) -> Unit)?,
) {
    val lines = layout ?: return
    point?.invoke(lines.getLineForVerticalPosition(y), anchoring)
}

// Against the fence's own background, which is the scheme's surfaceVariant.
// Dimmer than the code, clearly so.
private val CommentColour = Color(0xFF7E7466)

// A string, in the one hue nothing else here uses.
private val TextColour = Color(0xFF9FCF87)

// A literal: warm, and apart from both the keyword accent and the string.
private val NumberColour = Color(0xFFD9B45B)

/** What each kind of token is drawn in. */
data class Palette(
    val comment: Color,
    val text: Color,
    val number: Color,
    val keyword: Color,
)

/** The palette a fence is coloured in, its keywords in the theme's [accent]. */
fun paletteOf(accent: Color) = Palette(CommentColour, TextColour, NumberColour, accent)

/**
 * `[start, end)` of [source], with a span over each part of a token that falls
 * in it, or plain when [tokens] is null.
 *
 * [tokens] are in order and do not overlap, so the first that reaches into the
 * slice is found by a binary search and the walk stops at the first that starts
 * past it: a slice costs its own tokens, not the fence's.
 */
fun colourSlice(source: String, tokens: List<Token>?, start: Int, end: Int, palette: Palette): AnnotatedString {
    val text = source.substring(start, end)
    if (tokens == null) return AnnotatedString(text)
    return buildAnnotatedString {
        append(text)
        var at = tokens.binarySearch { if (it.end <= start) -1 else if (it.start >= end) 1 else 0 }
            .let { if (it < 0) -(it + 1) else it }
        // A hit may land on any token inside the slice; step back to the first.
        while (at > 0 && tokens[at - 1].end > start) at--
        while (at < tokens.size && tokens[at].start < end) {
            val token = tokens[at++]
            val shade = when (token.kind) {
                TokenKind.Comment -> palette.comment
                TokenKind.Text -> palette.text
                TokenKind.Number -> palette.number
                TokenKind.Keyword -> palette.keyword
            }
            addStyle(SpanStyle(color = shade), maxOf(token.start, start) - start, minOf(token.end, end) - start)
        }
    }
}
