package io.github.kamiiroawase.markdownv2

import org.commonmark.ext.footnotes.FootnoteDefinition
import org.commonmark.ext.footnotes.FootnoteReference
import org.commonmark.ext.gfm.tables.TableBlock
import org.commonmark.ext.gfm.tables.TableBody
import org.commonmark.ext.gfm.tables.TableCell
import org.commonmark.ext.gfm.tables.TableHead
import org.commonmark.ext.gfm.tables.TableRow
import org.commonmark.ext.task.list.items.TaskListItemMarker
import org.commonmark.node.BlockQuote
import org.commonmark.node.BulletList
import org.commonmark.node.Code
import org.commonmark.node.FencedCodeBlock
import org.commonmark.node.HardLineBreak
import org.commonmark.node.Heading
import org.commonmark.node.HtmlBlock
import org.commonmark.node.HtmlInline
import org.commonmark.node.Image
import org.commonmark.node.IndentedCodeBlock
import org.commonmark.node.Link
import org.commonmark.node.ListItem
import org.commonmark.node.Node
import org.commonmark.node.OrderedList
import org.commonmark.node.Paragraph
import org.commonmark.node.SoftLineBreak
import org.commonmark.node.Text
import org.commonmark.node.ThematicBreak

/**
 * Iterative plain-text extraction (explicit stack, no recursion that grows with node nesting
 * depth), shared by table cells, inline-group truncation fallbacks and deep-structure
 * flattening. Block-level siblings of a flattened subtree separate with the same blank
 * line the rendered formats place between blocks ("\n\n"), and line-level siblings —
 * list items, table rows and cells — with a single newline: without those separators the
 * truncation and chunking fallback paths welded adjacent blocks' words together
 * ("alphabeta"), corrupting the text the losslessness guarantee promises to keep. A
 * link or image renders as `label (url)` — mirroring deformat's link handling
 * so the flattening paths never silently drop a link target — and one whose children
 * contribute no visible text falls back to its destination, mirroring the renderer's
 * empty-label degradation to the bare escaped URL (without it the truncation/chunking
 * fallbacks would drop such content entirely). Two carve-outs keep the flattened text at the
 * text Telegram actually displays: a label that IS the destination (an autolink, or an
 * `[u](u)` spelling) never gains the suffix — the URL is already the visible text, and the
 * suffix would duplicate it — and the custom emoji image spelling (`tg://emoji?id=…`)
 * never carries the ` (url)` suffix beside a non-blank fallback (the fallback IS the
 * visible text; the internal URL never surfaces there, the line deformat draws too),
 * while a blank fallback still degrades to the bare destination like every other blank
 * label (the renderer's own empty-fallback trade). A run of sibling inline nodes walks
 * as one sequence through [plainText] — a tag pair spanning siblings must resolve
 * within a single walk (see appendPlainSequence).
 */
internal fun appendPlainText(
    sb: StringBuilder,
    node: Node,
) {
    appendPlainSequence(sb, listOf(node))
}

// The sequence twin carrying ONE walk over several sibling nodes — the shape every
// flatten fallback feeds it: an inline group's atoms. A raw tag pair spanning sibling
// nodes (what the pair-unit machinery keeps together, and a line group holds whole)
// resolves inside the walk exactly as the renderer resolves it in one output; walked
// per node, an anchor opener alone finds no label behind it and degrades to its bare
// URL while the label still waits in the next atom, and the closer literalizes — the
// pair tears in the flattened text
private fun appendPlainSequence(
    sb: StringBuilder,
    nodes: List<Node>,
) {
    val stack = ArrayDeque<Any>()
    // Push reversed so the nodes pop in document order, their children beneath (the
    // pushChildrenReversed order)
    nodes.asReversed().forEach(stack::addLast)
    // Open raw-HTML tags this walk has entered: the tag kinds the renderers map resolve
    // like their formatted display does (see resolveOpenTag), a matched closer resolving
    // its opener and an unclosed one at end of walk mirroring the output-time completion.
    // LIFO: the renderers' entities close innermost first
    val openTags = ArrayDeque<PlainOpenTag>()
    // Depth of open link/image scopes: CommonMark cannot nest them, so this stays 0/1 in
    // practice — hand-built ASTs may nest, and there only the outermost target survives,
    // matching the renderer's nested-link degradation to label text
    var openLinks = 0
    while (stack.isNotEmpty()) {
        val current = stack.removeLast()
        when (current) {
            is PlainBlockSeparator -> {
                // Only a boundary with output on its left separates anything, and the
                // trailing newline run normalizes away first: a code-block literal ends
                // with its own newline, and a no-content sibling (a comment-only block)
                // leaves two adjacent boundaries — re-emitting the separator over
                // whatever run is already there would stack blank lines the rendered
                // formats never show
                if (sb.isNotEmpty()) {
                    var length = sb.length
                    while (length > 0 && sb[length - 1] == '\n') length--
                    sb.setLength(length)
                    sb.append(current.separator)
                }
            }

            is UrlFallback -> {
                openLinks--
                // The label region as appended: the children were processed before this
                // marker popped, so everything from the push position is their text
                val label = sb.substring(current.start)
                if (label.isBlank()) {
                    // The renderer's blank-label trade: the outermost link/image degrades
                    // to its bare destination, while one nested behind a real link drops
                    // the destination with the label (nothing displays — the nested
                    // label never becomes a link, so its URL has nowhere to show)
                    if (openLinks == 0) {
                        sb.setLength(current.start)
                        sb.append(current.url)
                    }
                } else if (current.suffixWithUrl && openLinks == 0 && label != current.url) {
                    // A label that IS the destination (an autolink, or an [u](u) spelling)
                    // already shows the URL as its visible text — the suffix would
                    // duplicate it (deformat's link handling draws the same line)
                    sb.append(" (").append(current.url).append(')')
                }
            }

            is Text -> {
                sb.append(current.literal)
            }

            is Code -> {
                sb.append(current.literal)
            }

            is SoftLineBreak, is HardLineBreak -> {
                sb.append(' ')
            }

            is HtmlInline -> {
                // Comments, declarations and processing instructions carry no visible
                // text — the same "<!"/"<?" prefixes the renderer drops
                // (renderHtmlInline). The tags the renderers map resolve to the text
                // their formatted display shows: matched pairs contribute no markup
                // themselves (formatting is invisible in plain text), <br> breaks the
                // line, a matched anchor resolves to `label (url)` — the same
                // no-target-loss trade the Link branch makes — and a matched custom-emoji
                // tag to its fallback (blank fallback degrading to the bare URL, the
                // image carve-out). An orphan closer, an unknown or self-closing tag
                // stays literal — exactly what the renderer displays for it; an anchor
                // nested inside a link stays literal too (the renderer literalizes it,
                // links cannot nest), and a custom-emoji tag inside a link keeps its
                // fallback text alone
                val literal = current.literal.trim()
                if (!literal.startsWith("<!") && !literal.startsWith("<?")) {
                    val tag = parseHtmlTag(literal)
                    when {
                        tag == null || tag.selfClosing -> {
                            sb.append(current.literal)
                        }

                        tag.name == "br" && !tag.closing -> {
                            sb.append('\n')
                        }

                        tag.closing -> {
                            val kind = plainTagKindOf(tag)
                            if (kind == null || !resolveOpenTag(sb, openTags, kind)) {
                                sb.append(current.literal)
                            }
                        }

                        else -> {
                            when (val kind = plainTagKindOf(tag)) {
                                null -> {
                                    sb.append(current.literal)
                                }

                                PlainTagKind.ANCHOR -> {
                                    if (openLinks > 0) {
                                        sb.append(current.literal)
                                    } else {
                                        openTags.addLast(
                                            PlainOpenTag(kind, extractAttribute(tag.attrs, "href")?.let(::decodeHtmlEntities), sb.length),
                                        )
                                    }
                                }

                                PlainTagKind.CUSTOM_EMOJI -> {
                                    // An id-less or invalid id literalizes in the render
                                    // (the server ignores such an entity), so the plain
                                    // view keeps the tag text and pushes nothing — the
                                    // orphan closer literalizes the same way
                                    if (openLinks > 0 || tgEmojiIdOf(tag.attrs) == null) {
                                        sb.append(current.literal)
                                    } else {
                                        openTags.addLast(
                                            PlainOpenTag(
                                                kind,
                                                extractAttribute(tag.attrs, "emoji-id")
                                                    ?.let(::decodeHtmlEntities)
                                                    ?.let { TG_EMOJI_URL_PREFIX + it },
                                                sb.length,
                                            ),
                                        )
                                    }
                                }

                                else -> {
                                    openTags.addLast(PlainOpenTag(kind, null, sb.length))
                                }
                            }
                        }
                    }
                }
            }

            is TaskListItemMarker -> {
                // The checkbox marker is visible text in every output format — the
                // fallback paths must not drop it from an item's plain view
                sb.append(if (current.isChecked) "[x] " else "[ ] ")
            }

            is FootnoteReference -> {
                sb.append("[^${current.label}]")
            }

            is FootnoteDefinition -> {
                sb.append("[^${current.label}]: ")
                pushBlockChildrenReversed(current as Node, stack)
            }

            is FencedCodeBlock -> {
                sb.append(current.literal.orEmpty())
            }

            is IndentedCodeBlock -> {
                sb.append(current.literal)
            }

            is HtmlBlock -> {
                // Same leaf-with-literal shape as the code blocks: without this branch the
                // plain-text fallbacks (truncation, chunking, deep flattening) would drop
                // the block's content entirely. Comment/declaration/PI blocks skip like
                // visit(htmlBlock) does, so the fallback cannot resurrect markup the
                // renderer itself never emits
                val literal = current.literal.orEmpty().trim()
                if (literal.isNotEmpty() && !literal.startsWith("<!") && !literal.startsWith("<?")) {
                    sb.append(current.literal.orEmpty())
                }
            }

            is Link -> {
                val destination = current.destination
                if (!destination.isNullOrEmpty()) {
                    stack.addLast(UrlFallback(destination, sb.length, suffixWithUrl = true))
                    openLinks++
                }
                pushChildrenReversed(current, stack)
            }

            is Image -> {
                val destination = current.destination
                // The Bot API's custom emoji spelling (tg://emoji?id=…, see
                // tgEmojiUrlIdOf): the renderer emits the fallback as a custom_emoji range
                // and never displays the destination beside it, so the plain view never
                // carries the " (url)" suffix either — but a fallback that renders no
                // visible text still degrades to the bare destination, the exact trade
                // visit(image) makes there (the rewind drops the whole custom-emoji shape
                // and the URL is the only text left). Any other destination — an invalid
                // id the renderer itself treats as an ordinary image included — keeps
                // the ordinary image handling. An image nested inside a link (the README
                // badge shape [![alt](img)](target)) degrades to its alt text only — the
                // img URL never displays, so the suffix suppresses exactly where the
                // renderer suppresses it (a blank alt still degrades to the destination,
                // the only shape the nested render shows it at)
                if (!destination.isNullOrEmpty() && tgEmojiUrlIdOf(destination) == null) {
                    stack.addLast(UrlFallback(destination, sb.length, suffixWithUrl = openLinks == 0))
                    openLinks++
                } else if (!destination.isNullOrEmpty()) {
                    stack.addLast(UrlFallback(destination, sb.length, suffixWithUrl = false))
                    openLinks++
                }
                pushChildrenReversed(current, stack)
            }

            else -> {
                pushBlockChildrenReversed(current as Node, stack)
            }
        }
    }
    // Tags still open at end of walk: the renderers complete them at output time over
    // whatever text followed, so their resolution runs here — an anchor's label gains the
    // " (url)" tail, a custom emoji's blank fallback degrades to the bare URL, formatting
    // kinds resolve to their text as-is. LIFO, the order the completions close in
    while (openTags.isNotEmpty()) {
        resolvePlainOpenTag(sb, openTags.removeLast())
    }
}

// The canonical kind a raw inline tag resolves to in the plain view — the renderers'
// mapped vocabulary, with <span> admitted only as the tg-spoiler alias: an opening tag
// must carry class="tg-spoiler" (any other span literalizes, tdlib 400s on it), while
// its closing tag matches by name alone
private fun plainTagKindOf(tag: TagParts): PlainTagKind? =
    when {
        tag.name == "span" -> {
            if (tag.closing || extractAttribute(tag.attrs, "class") == "tg-spoiler") {
                PlainTagKind.FORMATTING
            } else {
                null
            }
        }

        tag.name in setOf("b", "strong", "i", "em", "s", "strike", "del", "u", "ins", "code", "kbd", "samp", "tt", "tg-spoiler") -> {
            PlainTagKind.FORMATTING
        }

        tag.name == "a" -> {
            PlainTagKind.ANCHOR
        }

        tag.name == "tg-emoji" -> {
            PlainTagKind.CUSTOM_EMOJI
        }

        else -> {
            null
        }
    }

private enum class PlainTagKind {
    FORMATTING,
    ANCHOR,
    CUSTOM_EMOJI,
}

// One open raw-HTML tag the walk has entered: its kind, the URL an ANCHOR/CUSTOM_EMOJI
// resolves to (null when there is none to show — href-less, or suppressed inside a
// link), and where its label region starts in the output
private class PlainOpenTag(
    val kind: PlainTagKind,
    val url: String?,
    val start: Int,
)

// Resolves the innermost open tag of [kind]: crossed openers pop silently (the
// renderers close them in order, their text already placed); false when nothing open
// matches — the closer is an orphan the caller keeps literal, exactly what the renderer
// displays for it
private fun resolveOpenTag(
    sb: StringBuilder,
    openTags: ArrayDeque<PlainOpenTag>,
    kind: PlainTagKind,
): Boolean {
    while (openTags.isNotEmpty()) {
        val open = openTags.removeLast()
        if (open.kind == kind) {
            resolvePlainOpenTag(sb, open)
            return true
        }
    }
    return false
}

// The display a mapped tag's region resolves to: formatting kinds contribute their text
// alone; an anchor resolves like the Link branch — `label (url)`, a blank label degrading
// to the bare URL, a label equal to its URL (an autolink's shape) staying the single URL;
// a custom emoji tag resolves to its fallback alone (a blank fallback degrading to the
// bare URL, the visit(image) trade)
private fun resolvePlainOpenTag(
    sb: StringBuilder,
    open: PlainOpenTag,
) {
    val url = open.url ?: return
    if (url.isEmpty()) return
    val label = sb.substring(open.start)
    when (open.kind) {
        PlainTagKind.ANCHOR -> {
            if (label.isBlank()) {
                sb.setLength(open.start)
                sb.append(url)
            } else if (label != url) {
                sb.append(" (").append(url).append(')')
            }
        }

        PlainTagKind.CUSTOM_EMOJI -> {
            if (label.isBlank()) {
                sb.setLength(open.start)
                sb.append(url)
            }
        }

        else -> {}
    }
}

// Popped right after a Link/Image's own children (pushed beneath them): when they added no
// visible text, the extraction rewinds to the pre-link position and falls back to the URL.
// suffixWithUrl: whether a non-blank label gains the " (url)" suffix — links and ordinary
// images do; the custom emoji spelling does not (the fallback alone is the visible text)
private class UrlFallback(
    val url: String,
    val start: Int,
    val suffixWithUrl: Boolean,
)

// Popped between two adjacent block-level (or line-level) children a container pushed —
// the separator of the boundary (see appendPlainText's header); carries its own string
// because block boundaries and line boundaries take different ones
private class PlainBlockSeparator(
    val separator: String,
)

// Multi-node convenience for the truncation and chunking fallback paths, which flatten
// whole nodes or node groups; the nodes are an inline group's atoms, so no boundary
// separates them (the space between them is their own leading/trailing whitespace,
// content the losslessness guarantee keeps). ONE walk carries them all (see
// appendPlainSequence): per-node walks would tear a raw tag pair that spans siblings —
// the opener's walk completing alone and the closer's finding nothing to match
internal fun plainText(nodes: List<Node>): String {
    val sb = StringBuilder()
    appendPlainSequence(sb, nodes)
    return sb.toString()
}

private fun pushChildrenReversed(
    node: Node,
    stack: ArrayDeque<Any>,
) {
    val children = mutableListOf<Node>()
    var child = node.firstChild
    while (child != null) {
        children += child
        child = child.next
    }
    // Push children reversed so they pop off the stack in document order
    children.asReversed().forEach(stack::addLast)
}

// The container variant: a separator sentinel rides between adjacent children whose
// boundary is block-level or line-level, popping after the left child and before the
// right one. Inline-only boundaries (emphasis siblings inside a paragraph, say) keep the
// old separator-free join — the whitespace between inline atoms is their own content.
// Unknown custom nodes from third-party extensions classify as neither and join
// separator-free, the pre-separator behavior, so extension content never gains
// Telegram-shaped separators by accident
private fun pushBlockChildrenReversed(
    node: Node,
    stack: ArrayDeque<Any>,
) {
    val children = mutableListOf<Node>()
    var child = node.firstChild
    while (child != null) {
        children += child
        child = child.next
    }
    for (index in children.indices.reversed()) {
        stack.addLast(children[index])
        if (index > 0) {
            val separator = plainSeparatorBetween(children[index - 1], children[index])
            if (separator != null) stack.addLast(PlainBlockSeparator(separator))
        }
    }
}

// Block boundaries take the blank line the rendered formats place between blocks; line
// boundaries (list items, table rows and cells) take the single newline those structures
// render their lines with — the closest a structure-less plain view comes to their shape.
// Either side being block-level makes the boundary block-level: a paragraph behind a list
// item must not take the item's line join
private fun plainSeparatorBetween(
    left: Node,
    right: Node,
): String? =
    when {
        isPlainBlockBoundary(left) || isPlainBlockBoundary(right) -> "\n\n"
        isPlainLineBoundary(left) || isPlainLineBoundary(right) -> "\n"
        else -> null
    }

private fun isPlainBlockBoundary(node: Node): Boolean =
    node is Paragraph ||
        node is Heading ||
        node is BlockQuote ||
        node is BulletList ||
        node is OrderedList ||
        node is ThematicBreak ||
        node is FencedCodeBlock ||
        node is IndentedCodeBlock ||
        node is HtmlBlock ||
        node is TableBlock ||
        node is FootnoteDefinition

private fun isPlainLineBoundary(node: Node): Boolean =
    node is ListItem || node is TableRow || node is TableCell || node is TableHead || node is TableBody
