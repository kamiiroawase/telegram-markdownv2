package io.github.kamiiroawase.markdownv2

import org.commonmark.node.ListItem
import org.commonmark.node.Node

// The entities twin of Blocks.kt/HtmlBlocks.kt: the block-level kernel shared by the
// entities truncation (EntityTruncation.kt) and chunking (EntityChunking.kt) pipelines.
// The block-shape classification (isFenceWrappedBlock), applyPrefix, the plain list
// marker and the plain heading prefix are the very functions the other kernels export —
// a block's kind and an item's line shape do not depend on the output format; here live
// only the pieces that are EntityText-specific: composition with offset shifting, the
// offset-aware list-item prefixing, trimming and clamping.

/** Appends [piece]'s text behind [separator] into an accumulating render, shifting its entity offsets by the insertion position. */
internal fun appendEntityText(
    sb: StringBuilder,
    entities: MutableList<MessageEntity>,
    separator: String,
    piece: EntityText,
) {
    sb.append(separator)
    val base = sb.length
    sb.append(piece.text)
    piece.entities.forEach { entity ->
        entities +=
            MessageEntity(
                entity.type,
                entity.offset + base,
                entity.length,
                entity.url,
                entity.language,
                entity.customEmojiId,
            )
    }
}

/** The accumulating render the entities pipelines compose pieces into. */
internal class EntityBuilder {
    val sb = StringBuilder()
    val entities = mutableListOf<MessageEntity>()

    val length: Int
        get() = sb.length

    fun isEmpty(): Boolean = sb.isEmpty()

    fun append(
        separator: String,
        piece: EntityText,
    ) {
        appendEntityText(sb, entities, separator, piece)
    }

    fun appendVerbatim(text: String) {
        sb.append(text)
    }

    // toList: the builder keeps mutating its list after a build (the accumulator clears
    // it on flush) — a shared reference would empty the pieces already handed out
    fun build(): EntityText = EntityText(sb.toString(), entities.toList())
}

/**
 * Renders one block node through a fresh EntityVisitor; nesting-depth capping happens
 * inside the visitor itself (renderChild for structure, enterInline for inline emphasis).
 * Trailing block separators trim away — with entities clamped to the trimmed length, so
 * no range points past the text it claims to cover.
 */
internal fun renderEntityBlock(
    node: Node,
    depth: Int,
    options: RenderOptions,
): EntityText {
    val visitor = EntityVisitor(depth, options)
    node.accept(visitor)
    return trimTrailingNewlines(visitor.output())
}

// A fresh visitor per group: ranges left unclosed within the group complete by its own
// output(), never leaking into the next. Untrimmed: an inline group holds no block
// separators, so its trailing whitespace is content (the space before the next node's
// text at a chunking seam) — trimming it here used to drop exactly that character from
// the chunk-joined text
internal fun renderEntityInlineGroup(
    nodes: List<Node>,
    options: RenderOptions,
): EntityText {
    val visitor = EntityVisitor(options = options)
    nodes.forEach { it.accept(visitor) }
    return visitor.outputUntrimmed()
}

// Trims trailing newlines off a render's text, clamping entity ranges to the trimmed
// length: entities never cover the separators their blocks appended, so the clamp only
// ever shortens ranges that a rewinding degradation left hanging
internal fun trimTrailingNewlines(piece: EntityText): EntityText {
    val trimmed = piece.text.trimEnd('\n')
    if (trimmed.length == piece.text.length) return piece
    return EntityText(trimmed, piece.entities.clampedTo(trimmed.length))
}

/**
 * Clamps the entity list to a text cut at [limit] (a boundary the calling machinery
 * guarantees is surrogate-safe): a range fully beyond the cut drops, one straddling it
 * shortens to the cut — the formatting survives on the kept part, exactly the trade the
 * string formats make when they close an entity at a cut.
 */
internal fun List<MessageEntity>.clampedTo(limit: Int): List<MessageEntity> =
    mapNotNull { entity ->
        if (entity.offset >= limit) {
            null
        } else {
            val end = minOf(entity.offset + entity.length, limit)
            if (end == entity.offset) {
                null
            } else {
                MessageEntity(
                    entity.type,
                    entity.offset,
                    end - entity.offset,
                    entity.url,
                    entity.language,
                    entity.customEmojiId,
                )
            }
        }
    }

/**
 * Reorders the ranges into the documented close order — nested ranges before the ranges
 * containing them — keeping non-overlapping ranges in document order. The truncation and
 * chunking pipelines assemble ranges from independently rendered pieces, and a container range
 * completing after the nested one it wraps (an unclosed input-HTML tag shrunk across a seam) can
 * emit the pair swapped; the Bot API re-sorts by offset either way, this keeps the [EntityText]
 * contract honest for consumers that validate strictly. Crossing ranges (a shape the pipelines
 * never ship) have no close order — the forest walk still totals every input deterministically,
 * but only containment-or-disjoint shapes (everything the pipelines ship) carry the documented
 * order guarantees.
 */
internal fun List<MessageEntity>.inCloseOrder(): List<MessageEntity> {
    if (size < 2) return this
    // The containment forest over document-ordered ranges; the round-based predecessor
    // emitted one containment layer per round, which kept the nested-before-container
    // guarantee but reordered two non-overlapping ranges around a slow container — a
    // sibling already "ready" in round 1 shipped before the round-2 container even when
    // it started later in the document. Post-order DFS over the forest keeps every
    // non-overlapping pair in document order: roots and siblings walk in (offset,
    // original index) order, a container's children walk right before it. Same-offset
    // ranges sort longer-first: at one offset non-crossing ranges can only nest, and a
    // container must precede its children in the walk for the stack to see them — the
    // input list itself can carry the pair swapped (that is the shape this function
    // repairs), so the original index cannot serve as the tiebreak above the equal case
    val sorted =
        indices.sortedWith(
            compareBy(
                { this[it].offset },
                { -(this[it].offset + this[it].length) },
                { it },
            ),
        )
    val count = sorted.size
    val children = Array(count) { ArrayList<Int>() }
    // Identical spans travel as one equal group: an italic and a text_link can render the
    // exact same span, and a range strictly inside that span must precede BOTH — the group
    // emits its members together (document order within) after everything nested inside,
    // where hanging the later member off the earlier one as a child would strand the
    // inner range behind the first member instead
    val group = Array(count) { ArrayList<Int>() }
    val groupMember = BooleanArray(count)
    val child = BooleanArray(count)
    val stack = IntArray(count)
    var depth = 0
    for (position in 0 until count) {
        val start = this[sorted[position]].offset
        val end = start + this[sorted[position]].length
        while (depth > 0) {
            val top = stack[depth - 1]
            val topStart = this[sorted[top]].offset
            val topEnd = topStart + this[sorted[top]].length
            if (topStart == start && topEnd == end) {
                group[top] += position
                groupMember[position] = true
                break
            }
            if (topStart <= start && end <= topEnd && (topStart < start || topEnd > end)) break
            depth--
        }
        if (depth > 0 && !groupMember[position]) {
            child[position] = true
            children[stack[depth - 1]] += position
        }
        if (!groupMember[position]) {
            group[position] += position
            stack[depth++] = position
        }
    }
    val result = ArrayList<MessageEntity>(size)
    // Iterative post-order DFS: children first (document order), then the container's own
    // equal group; roots walk in document order
    val frame = ArrayDeque<Pair<Int, Int>>()
    for (root in 0 until count) {
        if (child[root] || groupMember[root]) continue
        frame.clear()
        frame.addLast(root to 0)
        while (frame.isNotEmpty()) {
            val (position, index) = frame.last()
            if (index < children[position].size) {
                frame[frame.size - 1] = position to (index + 1)
                frame.addLast(children[position][index] to 0)
            } else {
                for (member in group[position]) result += this[sorted[member]]
                frame.removeLast()
            }
        }
    }
    return result
}

/** The [EntityText] twin of [inCloseOrder]: the entities list alone is reordered. */
internal fun EntityText.withEntitiesInCloseOrder(): EntityText = copy(entities = entities.inCloseOrder())

/**
 * Drops the inner range of a strictly nested same-type formatting pair (the spanning types:
 * bold, italic, underline, strikethrough, spoiler) — the repair the Bot API itself applies at
 * send time (fix_entities keeps the outer range). Defensive normalization: today's pipelines
 * cannot emit the shape — the full render degrades a same-type tag into the outer range instead
 * (the inherited-type degrade in EntityVisitor), and every truncation/chunking assembly renders
 * its pieces through fresh visitors whose unclosed tags complete at each piece's own boundary,
 * so ranges from independent pieces are disjoint siblings, never nested. The drop guards the
 * [EntityText] contract against future assembly changes: a shape the server would rewrite
 * silently never reaches a strict consumer. Blockquote pairs keep the documented quote-in-quote
 * overlap (the server's own blockquote repair is separate and the README pins the overlap's
 * existence for strict consumers).
 *
 * One pass over the ranges sorted by (offset, wider end first): the pipelines ship only
 * containment-or-disjoint geometry (crossing shapes carry no order guarantee), so a container
 * always precedes what it contains and an explicit containment stack answers each same-type
 * comparison in O(1) — the pairwise double scan this replaces cost O(n²) on entity-dense
 * documents and dominated the whole entities render there (six-figure ranges measured in
 * seconds while the string formats stayed in milliseconds). Identical spans never drop each
 * other (the non-strict containment the close-order contract documents).
 */
internal fun List<MessageEntity>.withoutSameTypeNesting(): List<MessageEntity> {
    if (size < 2) return this
    val sorted = indices.sortedWith(compareBy({ this[it].offset }, { -(this[it].offset + this[it].length) }, { it }))
    val dropped = BooleanArray(size)
    // Positions into `sorted` of the spanning-type ranges still open at the scan point —
    // each strictly contains everything pushed above it
    val open = ArrayDeque<Int>()
    for (position in sorted) {
        val entity = this[position]
        val end = entity.offset + entity.length
        while (open.isNotEmpty() && this[open.last()].offset + this[open.last()].length <= entity.offset) {
            open.removeLast()
        }
        if (entity.type in SPANNING_FORMAT_TYPES) {
            val outer = open.lastOrNull()?.let(this::get)
            val strictlyInside =
                outer != null &&
                    outer.offset <= entity.offset &&
                    end <= outer.offset + outer.length &&
                    (outer.offset < entity.offset || outer.offset + outer.length > end)
            if (outer != null && outer.type == entity.type && strictlyInside) {
                dropped[position] = true
            } else {
                open.addLast(position)
            }
        }
    }
    if (dropped.none { it }) return this
    return filterIndexed { index, _ -> !dropped[index] }
}

/**
 * The assembly-boundary normalization of [TelegramEntities]' outputs: same-type nested ranges
 * drop (see [withoutSameTypeNesting]) and the survivors order into the documented close order
 * (see [inCloseOrder]).
 */
internal fun EntityText.withEntitiesNormalized(): EntityText = copy(entities = entities.withoutSameTypeNesting().inCloseOrder())

/**
 * The offset-shifting twin of [applyPrefix]: prefixes the item's first line with the
 * marker and indents continuation lines to the marker width, shifting the item's entity
 * ranges onto the prefixed text. Insertions sit at the head of line 0 (the marker) and
 * at the head of every non-empty continuation line (the indent); an entity START at an
 * insertion point moves past it (its first character is that line's content) while an
 * END at one does not (the range closed at the previous line's newline) — so starts and
 * ends shift by their own insertion counts, and a range crossing a line boundary grows
 * by the indents inside it.
 */
internal fun applyEntityPrefix(
    prefix: String,
    body: EntityText,
): EntityText {
    val text = applyPrefix(prefix, body.text)
    val indent = prefix.count { it != '\\' }

    val lines = body.text.lines()
    // Line start offsets in the un-prefixed text. lines() folds every separator — \n, a
    // lone \r, a \r\n pair — into one boundary, but these offsets index the original
    // text, where a \r\n pair consumes TWO characters: the separator length comes from
    // the text itself, never the +1 a \n-only body would justify (pre-fix an entity past
    // a &#13;&#10; pair shifted one character per pair and pointed past the text it
    // claimed to cover)
    val starts = IntArray(lines.size)
    // \r\n pairs before each line start: applyPrefix re-joins the lines with plain \n,
    // so every pair compresses the prefixed text by one character — the shift below
    // hands that character back
    val pairsBefore = IntArray(lines.size)
    var acc = 0
    var pairs = 0
    for (index in lines.indices) {
        starts[index] = acc
        pairsBefore[index] = pairs
        acc += lines[index].length
        if (index + 1 < lines.size) {
            if (body.text[acc] == '\r' && body.text.getOrNull(acc + 1) == '\n') {
                pairs++
                acc += 2
            } else {
                acc++
            }
        }
    }

    // The continuation-line starts that carry the indent, ascending — a binary-searched
    // prefix count replaces the per-endpoint linear rescan (two per entity: an item
    // with E entities over L lines used to cost O(E·L), quadratic when both grow)
    val indentedStarts =
        (1 until lines.size)
            .filter { lines[it].isNotEmpty() }
            .map { starts[it] }
            .toIntArray()

    // How many indented line starts lie at or before [point]
    fun indentsPassed(point: Int): Int {
        var low = 0
        var high = indentedStarts.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (indentedStarts[mid] <= point) low = mid + 1 else high = mid
        }
        return low
    }

    // How many \r\n pairs lie before [point]: the pair(s) before a point are exactly the
    // pairs before its line's start (a separator never opens inside a line), so the
    // cumulative count of the line [point] sits on answers — the same binary search
    // indentsPassed runs over starts
    fun pairsPassed(point: Int): Int {
        var low = 0
        var high = starts.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (starts[mid] <= point) low = mid + 1 else high = mid
        }
        return if (low == 0) 0 else pairsBefore[low - 1]
    }

    // Insertions a shifted point passes: the marker at 0 for every point, plus the
    // indent at each non-empty continuation line start the point lies at or beyond
    // ([inclusive] — the marker/indent precede the content a START indexes into, while
    // an END at one closed before that line's indent); every \r\n pair passed
    // compressed the text by one character and comes back off
    fun shift(
        point: Int,
        inclusive: Boolean,
    ): Int = point - pairsPassed(point) + prefix.length + indentsPassed(if (inclusive) point else point - 1) * indent

    val entities =
        body.entities.map { entity ->
            val start = shift(entity.offset, inclusive = true)
            val end = shift(entity.offset + entity.length, inclusive = false)
            MessageEntity(
                entity.type,
                start,
                end - start,
                entity.url,
                entity.language,
                entity.customEmojiId,
            )
        }
    return EntityText(text, entities)
}

/**
 * Walks a list's items the way every rendering path must: non-ListItem children skip,
 * the marker is taken — its number consumed — for every item including ones whose body
 * drops out, and a body that renders to nothing but whitespace is no-content and skips
 * too (EntityVisitor.renderList makes the same walk). [visit] receives each surviving
 * item with its marker and pre-rendered body; returning false stops the walk.
 */
internal fun forEachEntityListItem(
    list: Node,
    depth: Int,
    options: RenderOptions,
    visit: (item: ListItem, prefix: String, body: EntityText) -> Boolean,
) {
    val marker = plainListMarkerOf(list)
    var item = list.firstChild
    while (item != null) {
        if (item is ListItem) {
            val prefix = marker()
            val body = renderEntityBlock(item, depth + 1, options)
            if (body.text.isNotBlank() && !visit(item, prefix, body)) break
        }
        item = item.next
    }
}

// The plain-text unit floor of the entities pipeline: no escape sequences exist, so the
// only atomic unit is a surrogate pair (2 chars) — the same floor MarkdownV2 chunking
// works with
internal const val MIN_PLAIN_UNIT = 2

/**
 * Appends plain text truncated to [maxLength]; surrogate pairs advance as atomic units
 * and are never split.
 */
internal fun appendPlainTruncated(
    sb: StringBuilder,
    text: String,
    maxLength: Int,
) {
    var used = 0
    var index = 0
    while (index < text.length) {
        val unit = if (isSurrogatePairAt(text, index)) 2 else 1
        if (used + unit > maxLength) break
        sb.append(text, index, index + unit)
        used += unit
        index += unit
    }
}

/**
 * Cuts plain text into pieces of at most [limit] chars without splitting surrogate
 * pairs; [limit] must be at least [MIN_PLAIN_UNIT] and is checked. The concatenation of
 * all pieces equals [text].
 */
internal fun plainChunks(
    text: String,
    limit: Int,
): List<String> {
    require(limit >= MIN_PLAIN_UNIT) { "limit must be at least $MIN_PLAIN_UNIT: $limit" }
    if (text.isEmpty()) return listOf("")
    val chunks = mutableListOf<String>()
    val sb = StringBuilder()
    var index = 0
    while (index < text.length) {
        val unit = if (isSurrogatePairAt(text, index)) 2 else 1
        if (sb.length + unit > limit) {
            chunks += sb.toString()
            sb.clear()
        }
        sb.append(text, index, index + unit)
        index += unit
    }
    if (sb.isNotEmpty()) chunks += sb.toString()
    return chunks
}

// The flatten seam's text source: the node's plain text when it carries any, otherwise
// the render's own text — which IS plain in this pipeline, so no de-formatting step
// exists (a thematic break extracts to no plain text but renders a visible em-dash line)
internal fun flattenTextOfEntity(
    node: Node,
    depth: Int,
    options: RenderOptions,
): String {
    val text = plainText(listOf(node))
    if (text.isNotBlank()) return text
    return renderEntityBlock(node, depth, options).text
}
