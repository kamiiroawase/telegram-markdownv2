package io.github.kamiiroawase.markdownv2

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Lossless chunking — `TelegramHtml.renderChunked`: every piece is at most maxLength
 * long and independently valid Telegram HTML, blocks pack whole where they fit, code
 * lines distribute across closed fences, list numbering runs across chunks, and the
 * flatten seams never split an escape unit or a surrogate pair.
 */
class HtmlChunkingTest {
    @Test
    fun shortContentYieldsSingleChunk() {
        assertEquals(listOf("hello <b>world</b>"), TelegramHtml.renderChunked("hello **world**"))
    }

    @Test
    fun emptyRenderYieldsEmptyList() {
        assertEquals(emptyList(), TelegramHtml.renderChunked("<!-- nothing -->"))
    }

    @Test
    fun belowMinChunkLengthReturnsFullRender() {
        // Chunking needs room for one escape unit — the five characters of "&amp;";
        // below that the full render returns as a single chunk
        val content = "a & b < c"
        assertEquals(listOf(TelegramHtml.render(content)), TelegramHtml.renderChunked(content, 4))
        assertEquals(listOf(TelegramHtml.render(content)), TelegramHtml.renderChunked(content, 1))
    }

    @Test
    fun longContentSplitsWithinLimit() {
        val content = "word ".repeat(2000)
        val chunks = TelegramHtml.renderChunked(content, maxMessageLength)
        assertTrue(chunks.size > 1)
        chunks.forEach { chunk ->
            assertTrue(chunk.length <= maxMessageLength, "chunk of ${chunk.length}")
            assertTelegramHtmlParseable(chunk, "longContent")
        }
        // Losslessness: joining the pieces reproduces the full render
        assertEquals(TelegramHtml.render(content), chunks.joinToString(""))
    }

    @Test
    fun whitespaceRunNeverYieldsABlankChunk() {
        // A whitespace-only flattened piece can never be sent — the server trims message
        // text and rejects blank text with a 400 — so it drops; pre-fix a 700-space run
        // with a 300 limit shipped blank chunks. The joined text loses only whitespace
        // Telegram would never display
        val chunks = TelegramHtml.renderChunked("a" + " ".repeat(700) + "b", 300)
        assertTrue(chunks.size >= 2)
        chunks.forEach { chunk ->
            assertTrue(chunk.isNotBlank(), "blank chunk")
            assertTrue(chunk.length <= 300, "chunk of ${chunk.length}")
            assertTelegramHtmlParseable(chunk, "whitespaceRun")
        }
        assertTrue(chunks.first().startsWith("a"))
        assertTrue(chunks.last().endsWith("b"))
    }

    @Test
    fun codeBlockLinesDistributeAcrossClosedPres() {
        val code = (1..1000).joinToString("\n") { "line $it" }
        val content = "```\n$code\n```"
        val chunks = TelegramHtml.renderChunked(content, maxMessageLength)
        assertTrue(chunks.size > 1)
        chunks.forEach { chunk ->
            assertTrue(chunk.length <= maxMessageLength)
            assertTrue(chunk.startsWith("<pre>"), "chunk not fence-opened: ${chunk.take(20)}")
            assertTrue(chunk.endsWith("</pre>"), "chunk not fence-closed: ${chunk.takeLast(20)}")
            assertTelegramHtmlParseable(chunk, "codeBlockDistribution")
        }
        // No line was lost or duplicated across the fence-per-chunk split: the code
        // lines survive exactly once, in order, spread over the chunks (consecutive
        // chunks glue their fences with no separator — undo the seam before comparing)
        val seen =
            chunks
                .joinToString("")
                .replace("</pre><pre>", "\n")
                .split('\n')
                .map { it.removePrefix("<pre>").removeSuffix("</pre>") }
                .filter { it.startsWith("line ") }
        assertEquals((1..1000).map { "line $it" }, seen)
    }

    @Test
    fun fencedCodeWithLanguageKeepsWrapperPerChunk() {
        val code = (1..1000).joinToString("\n") { "line $it" }
        val content = "```kotlin\n$code\n```"
        val chunks = TelegramHtml.renderChunked(content, maxMessageLength)
        chunks.forEach { chunk ->
            assertTrue(chunk.startsWith("<pre><code class=\"language-kotlin\">"))
            assertTrue(chunk.endsWith("</code></pre>"))
            assertTelegramHtmlParseable(chunk, "fencedWrapperPerChunk")
        }
    }

    @Test
    fun listNumberingContinuesAcrossChunks() {
        val content = (1..2000).joinToString("\n") { "$it. item $it" }
        val chunks = TelegramHtml.renderChunked(content, maxMessageLength)
        assertTrue(chunks.size > 1)
        chunks.forEach { chunk ->
            assertTrue(chunk.length <= maxMessageLength)
            assertTelegramHtmlParseable(chunk, "listNumbering")
        }
        // Numbering runs across chunks: the number after a chunk's last item is exactly
        // one greater — a renumbered chunk would restart at 1
        val lastOfFirst =
            Regex("(\\d+)\\. ")
                .findAll(chunks.first())
                .last()
                .groupValues[1]
                .toInt()
        val firstOfSecond = Regex("^(\\d+)\\. ").find(chunks[1])!!.groupValues[1].toInt()
        assertEquals(lastOfFirst + 1, firstOfSecond)
        // And no item was lost: every one of the 2000 markers survives exactly once
        // (MULTILINE via the option — the inline (?m) flag is not portable to JS)
        val marker = Regex("^\\d+\\. ", setOf(RegexOption.MULTILINE))
        assertEquals(2000, marker.findAll(chunks.joinToString("\n")).count())
    }

    @Test
    fun quoteWrapperClosesPerChunk() {
        val content = "> " + (1..2000).joinToString("\n> ") { "quote $it" }
        val chunks = TelegramHtml.renderChunked(content, maxMessageLength)
        assertTrue(chunks.size > 1)
        chunks.forEach { chunk ->
            assertTrue(chunk.length <= maxMessageLength)
            assertTrue(chunk.startsWith("<blockquote>"), "chunk not quote-opened: ${chunk.take(30)}")
            assertTrue(chunk.endsWith("</blockquote>"), "chunk not quote-closed: ${chunk.takeLast(30)}")
            assertTelegramHtmlParseable(chunk, "quoteWrapperPerChunk")
        }
    }

    @Test
    fun quoteInsideListItemChunksAsAQuote() {
        // Many small items, each holding a short quote: every item fits whole, so the
        // chunks keep the "• <blockquote>…</blockquote>" shape (an item larger than the
        // limit alone would flatten to text, the documented list-item trade)
        val content = (1..200).joinToString("\n") { "- > quoted item $it" }
        val chunks = TelegramHtml.renderChunked(content, 200)
        assertTrue(chunks.size > 1)
        chunks.forEach { chunk ->
            assertTrue(chunk.length <= 200)
            assertTelegramHtmlParseable(chunk, "quoteInsideListItemChunking")
        }
        assertTrue(chunks.first().startsWith("• <blockquote>"), "structure lost: ${chunks.first().take(40)}")
    }

    @Test
    fun inlineNodesPackWithoutSplittingTags() {
        val content = (1..500).joinToString(" ") { "**bold $it** and `code $it` end" }
        val chunks = TelegramHtml.renderChunked(content, 300)
        chunks.forEach { chunk ->
            assertTrue(chunk.length <= 300)
            assertTelegramHtmlParseable(chunk, "inlineNodePacking")
        }
    }

    @Test
    fun hugeWordFlattensAtEscapeUnitBoundaries() {
        val content = "a&b<c>" + "x".repeat(5000)
        val chunks = TelegramHtml.renderChunked(content, 40)
        assertTrue(chunks.size > 1)
        chunks.forEach { chunk ->
            assertTrue(chunk.length <= 40, "chunk of ${chunk.length}")
            assertTelegramHtmlParseable(chunk, "hugeWordFlatten")
        }
        // Losslessness of the flatten seam: stripped of tags and entities, the pieces
        // join back to the original text
        assertEquals("a&b<c>" + "x".repeat(5000), deformatHtmlForTest(chunks.joinToString("")))
    }

    @Test
    fun unclosedAnchorFlushesItsHrefAtEndOfInput() {
        // deformatHtml's no-target-loss trade: an anchor that never closes still owns
        // its href — the remaining stack flushes at end of input, innermost first (the
        // order a run of matching closes would take). Pre-fix the href dropped entirely
        // ("label"), where the MarkdownV2 twin keeps the target ("[a](u" → "[a](u")
        assertEquals("label (u)", deformatHtml("<a href=\"u\">label"))
        assertEquals("xy (u2) (u1)", deformatHtml("<a href=\"u1\">x<a href=\"u2\">y"))
        // An empty href emits no tail, exactly like a matched close
        assertEquals("label", deformatHtml("<a href=\"\">label"))
        // A matched close still takes its tail at the tag, not at the end
        assertEquals("a (u) b", deformatHtml("<a href=\"u\">a</a> b"))
    }

    @Test
    fun oversizedItemKeepsNestedListMarkers() {
        // The MarkdownV2 twin's own defect: the list flatten seam's text source is the
        // item body's de-formatted render (nested markers live only in rendered
        // output), so a nested ordered marker or bullet survives a limit that holds
        // it — pre-fix the AST plain extraction dropped it at any fitting limit
        val ordered = TelegramHtml.renderChunked("- 1. " + "a".repeat(60), 40)
        assertEquals(listOf("• 1. " + "a".repeat(35), "a".repeat(25)), ordered)
        val nested = TelegramHtml.renderChunked("- - " + "c".repeat(60), 30)
        assertEquals(listOf("• • " + "c".repeat(26), "c".repeat(28), "c".repeat(6)), nested)
        (ordered + nested).forEach { assertTelegramHtmlParseable(it, "nestedMarkerFlatten") }
    }

    @Test
    fun autolinkDedupComparesDecodedUrls() {
        // A URL holding a double quote renders attribute-escaped ("&quot;") while its
        // label renders text-escaped (the quote stays raw): comparing the encoded
        // spellings never matched, and the " (url)" tail duplicated a URL the label
        // already showed. The comparison decodes the href first — the MarkdownV2
        // twin's and appendPlainText's own label-equals-destination rule
        assertEquals("\"x\"", deformatHtml(TelegramHtml.render("""["x"]("x")""")))
    }

    @Test
    fun autolinkDedupDecodesTheLabelToo() {
        // '&', '<' and '>' spell "&amp;"/"&lt;"/"&gt;" in BOTH the text and the
        // attribute encoding, so decoding the href alone still compared an encoded
        // label against a decoded URL — an autolink with a query string ("?a=1&b=2",
        // the shape every GFM autolink of a real URL takes) shipped its URL twice
        // where the MarkdownV2 twin keeps the single URL. Both sides decode now
        assertEquals("https://e.com/?a=1&b=2", deformatHtml(TelegramHtml.render("https://e.com/?a=1&b=2")))
        assertEquals("a<b", deformatHtml(TelegramHtml.render("""[a<b](a<b)""")))
    }

    @Test
    fun entityHeavyTextNeverSplitsAnEntity() {
        val content = "&<>".repeat(2000)
        val chunks = TelegramHtml.renderChunked(content, 17)
        chunks.forEach { chunk ->
            assertTrue(chunk.length <= 17, "chunk of ${chunk.length}")
            assertTelegramHtmlParseable(chunk, "entityHeavy")
        }
    }

    @Test
    fun surrogatePairsStayWhole() {
        val content = "😀".repeat(3000)
        val chunks = TelegramHtml.renderChunked(content, 101)
        chunks.forEach { chunk ->
            assertTrue(chunk.length <= 101, "chunk of ${chunk.length}")
            assertEquals(0, chunk.count { it.isHighSurrogate() } - chunk.count { it.isLowSurrogate() })
        }
        assertEquals(TelegramHtml.render(content), chunks.joinToString(""))
    }

    @Test
    fun blocksPackWholeWhereTheyFit() {
        val paragraph = "first paragraph"
        val code = "```\ncode line\nmore code\n```"
        val content = "$paragraph\n\n$code\n\nlast paragraph"
        val chunks = TelegramHtml.renderChunked(content, maxMessageLength)
        // Everything fits one chunk: the paragraph packs alongside the code block and
        // the trailing paragraph, separators intact
        assertEquals(listOf(TelegramHtml.render(content)), chunks)
        assertTrue(chunks.single().startsWith("$paragraph\n\n<pre>"))
    }

    @Test
    fun unclosedTagInsideOversizedParagraphChunksBalanced() {
        val content = "a <b>" + "x".repeat(4000)
        val chunks = TelegramHtml.renderChunked(content, 100)
        chunks.forEach { chunk ->
            assertTrue(chunk.length <= 100)
            assertTelegramHtmlParseable(chunk, "unclosedTagChunking")
        }
    }

    @Test
    fun singleBlockDocumentChunksThatBlockAlone() {
        val document = MarkdownV2.defaultParser.parse("first\n\nsecond\n\n" + "word ".repeat(2000))!!
        val paragraph = document.firstChild!!
        val chunks = TelegramHtml.renderChunked(paragraph, maxMessageLength)
        assertTrue(chunks.size == 1)
        assertEquals("first", chunks.single())
    }

    @Test
    fun lengthBoundHoldsAcrossLimitSweep() {
        for (content in sweepContents()) {
            for (length in TelegramHtml.MIN_CHUNK_LENGTH..96) {
                val chunks = TelegramHtml.renderChunked(content, length)
                chunks.forEach { chunk ->
                    assertTrue(
                        chunk.length <= length,
                        "len=$length gave ${chunk.length}: ${chunk.take(50).replace("\n", "\\n")}",
                    )
                    assertTelegramHtmlParseable(
                        chunk,
                        "sweep len=$length of ${content.replace("\n", "\\n")}",
                    )
                }
                assertTrue(chunks.isNotEmpty(), "len=$length dropped all content")
            }
        }
    }

    @Test
    fun blankFirstFenceLineNeverChunksAnEmptyTagPair() {
        // A blank first line counts as placed (else the joining newline would be lost)
        // but carries no content: when a later over-long line forces the split, the
        // pending blank must not flush as a standalone "<pre></pre>" message — pre-fix
        // the piece guard keyed on "a line was placed" instead of "content was placed",
        // at the split and at the tail alike (a textless message is one the Bot API
        // rejects)
        val content = "```\n\n" + "a".repeat(31) + "\n```"
        val chunks = TelegramHtml.renderChunked(content, 20)
        assertTrue(chunks.size > 1)
        chunks.forEach { chunk ->
            assertTrue(chunk.length <= 20)
            assertFalse(chunk == "<pre></pre>", "textless chunk: $chunk")
            assertTelegramHtmlParseable(chunk, "blankFirstFenceLine")
        }
    }

    @Test
    fun trailingWhitespaceShapesChunkToTheFullRender() {
        // See the MarkdownV2 twin: a single chunk at a huge limit equals the full render
        // for every trailing-whitespace shape (spaces inside code entities are content
        // the whole-string trim cannot reach)
        for (content in listOf(
            "hello\n\n` x  `",
            "text\n\n    indented code  ",
            "```\ncode line with trailing spaces   \n```",
            "para one  \npara two after hard break",
            "> quoted with trailing   \n\nfinal para",
        )) {
            assertEquals(listOf(TelegramHtml.render(content)), TelegramHtml.renderChunked(content, 100000))
        }
    }

    // ---------- blank chunks never ship / heading bodies never drop (fourth audit) ----------

    @Test
    fun footnoteWhitespaceRunNeverYieldsABlankChunk() {
        // appendHtmlVerbatimChunks used to ship whitespace-only middle pieces — the
        // server trims message text and rejects blank text with a 400
        val pieces = TelegramHtml.renderChunked("[^1]: a&" + " ".repeat(30) + "&b", 6)
        assertTrue(pieces.size >= 2, "expected a split: $pieces")
        pieces.forEach { piece ->
            assertTrue(piece.isNotBlank(), "blank chunk shipped: $pieces")
            assertTrue(piece.length <= 6, "over-long chunk: $piece")
            assertTelegramHtmlParseable(piece, "footnoteWhitespaceChunk")
        }
    }

    @Test
    fun inlineSeamWhitespaceNeverYieldsABlankChunk() {
        // The shared accumulator's flushRaw at the inline seam used to ship the
        // whitespace tail of a flattened node as its own chunk
        val pieces = TelegramHtml.renderChunked("hello *world* and <b>code</b> here", 5)
        pieces.forEach { piece ->
            assertTrue(piece.isNotBlank(), "blank chunk shipped: $pieces")
            assertTrue(piece.length <= 5, "over-long chunk: $piece")
        }
    }

    @Test
    fun headingBodyNeverLostAtSmallLimits() {
        // The lead is tracked by flag, not length — only the marker may drop, never the
        // body text (pre-fix content exactly as long as the lead read as the lead and
        // flattenWithHtmlLead deleted it)
        for (limit in 5..13) {
            val pieces = TelegramHtml.renderChunked("# abcdefgh<b>z</b>", limit)
            assertTrue(pieces.isNotEmpty(), "no chunks at $limit")
            val joined = pieces.joinToString("")
            assertTrue(joined.contains("abcdefgh"), "body lost at $limit: $pieces")
            assertTrue(joined.contains("z"), "tail lost at $limit: $pieces")
            pieces.forEach { piece ->
                assertTrue(piece.isNotBlank(), "blank chunk at $limit: $pieces")
                assertTrue(piece.length <= limit, "over-long chunk at $limit: $piece")
                assertTelegramHtmlParseable(piece, "headingBody at $limit")
            }
        }
    }

    @Test
    fun fenceSeamNeverShipsABlankPiece() {
        // Pending blank lines at the top of an oversized fence, and a whitespace-only
        // code line too long for one piece, used to ship as <pre>-wrapped pieces whose
        // visible text is blank — the server trims message text and rejects blank text
        // with a 400, so "every piece independently sendable" was broken. Both shapes
        // drop now (the one lossless-chunking exception), exactly as the verbatim and
        // flatten seams drop theirs
        val topBlanks = TelegramHtml.renderChunked("```\n\n\n\n" + "x".repeat(300) + "\n```", 100)
        assertTrue(topBlanks.size > 1)
        topBlanks.forEach { chunk ->
            assertTrue(chunk.length <= 100, "over-long chunk: $chunk")
            assertTrue(decodeEntitiesForTest(chunk).trim().isNotEmpty(), "blank chunk: $chunk")
            assertTelegramHtmlParseable(chunk, "fenceTopBlankSeam")
        }

        val blankLine = TelegramHtml.renderChunked("```\n" + " ".repeat(300) + "\nreal\n```", 100)
        assertEquals(listOf("<pre>real</pre>"), blankLine)
        blankLine.forEach { assertTelegramHtmlParseable(it, "fenceBlankLineSeam") }
    }

    // ---------- nested quotes keep one wrapper level per piece ----------

    @Test
    fun nestedQuoteChunksFlattenedIntoSingleWrappers() {
        // The chunking twin of the truncation seam's flattening: the full render flattens
        // a nested quote into one wrapper, so every piece carries at most one level —
        // pre-fix the quote seam wrapped the inner quote's own <blockquote> inside the
        // outer wrapper whenever the inner level happened to fit
        val content = "> > small\n>\n> " + "y".repeat(100)
        val chunks = TelegramHtml.renderChunked(content, 60)
        assertEquals(
            listOf(
                "<blockquote>small</blockquote>",
                "<blockquote>" + "y".repeat(35) + "</blockquote>",
                "<blockquote>" + "y".repeat(35) + "</blockquote>",
                "<blockquote>" + "y".repeat(30) + "</blockquote>",
            ),
            chunks,
        )
        chunks.forEach { assertTelegramHtmlParseable(it, "nestedQuoteChunkFlatten") }
    }

    @Test
    fun tripleNestedQuoteChunksOneWrapperPerPiece() {
        val chunks = TelegramHtml.renderChunked("> > > " + "x".repeat(80), 30)
        assertTrue(chunks.isNotEmpty())
        chunks.forEach { chunk ->
            assertTrue(chunk.length <= 30, "over-long chunk: $chunk")
            assertEquals(1, Regex("<blockquote>").findAll(chunk).count(), "nested wrapper: $chunk")
            assertTelegramHtmlParseable(chunk, "tripleNestedQuoteChunk")
        }
    }

    @Test
    fun quoteBehindListItemInsideQuoteDegradesInChunkedPieces() {
        // The chunker's quote seam re-renders the flattened children — a list child through
        // renderHtmlBlock, whose inQuote flag the seam used to drop: the item's quote took
        // the wrapper path again and shipped <blockquote> nested inside the piece's own
        // wrapper, the entity nesting the Bot API bars and the full render degrades.
        //
        // The shape must reach the DIRECT placement: a short list child (its own render is
        // what the seam places into the wrapper) beside a long sibling INSIDE the quote
        // (so the quote must split at all). A long list re-renders through its own seam
        // instead, and a long paragraph OUTSIDE the quote lets the whole quote pack into
        // one piece — an earlier transcription of this trigger did the latter and passed
        // with the flag removed (the mutation sweep showed the test killed nothing)
        val content = "> - > aaa\n>\n> 0123456789012345678901234567890123456789"
        // Full render: one wrapper, the inner quote degraded to its paragraph
        assertEquals(
            "<blockquote>• aaa\n\n0123456789012345678901234567890123456789</blockquote>",
            TelegramHtml.render(content),
        )
        for (limit in TelegramHtml.MIN_CHUNK_LENGTH..96) {
            TelegramHtml.renderChunked(content, limit).forEach { chunk ->
                assertTrue(chunk.length <= limit, "over-long chunk at $limit: $chunk")
                // 0 is legitimate too — at a limit too small for the wrapper the whole
                // quote flattens to text; more than one is the forbidden nesting
                assertTrue(Regex("<blockquote").findAll(chunk).count() <= 1, "nested wrapper at $limit: $chunk")
                assertTelegramHtmlParseable(chunk, "quoteInListItemInQuoteChunk at $limit")
            }
        }
        // The direct placement itself, pinned exactly: at 55 the list child fits a
        // wrapper alone (12 + 5 + 13) and the paragraph overflows into the next piece.
        // Pre-fix the first piece read "<blockquote>• <blockquote>aaa</blockquote>
        // </blockquote>" — the nested wrapper, 55 characters to the byte
        assertEquals(
            listOf(
                "<blockquote>• aaa</blockquote>",
                "<blockquote>012345678901234567890123456789</blockquote>",
                "<blockquote>0123456789</blockquote>",
            ),
            TelegramHtml.renderChunked(content, 55),
        )
    }
}

// The plain-text view of rendered HTML, for the losslessness assertions: strips the
// tags this library emits and resolves its entities (a test-side twin of the internal
// deformatHtml)
private fun deformatHtmlForTest(rendered: String): String =
    rendered
        .replace(Regex("</?[a-zA-Z][a-zA-Z0-9-]*( [^>]*)?>"), "")
        .let(::decodeEntitiesForTest)

private fun decodeEntitiesForTest(text: String): String =
    text
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&amp;", "&")
