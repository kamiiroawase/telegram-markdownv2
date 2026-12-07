package io.github.kamiiroawase.markdownv2

import org.commonmark.ext.footnotes.FootnotesExtension
import org.commonmark.ext.gfm.tables.TableBlock
import org.commonmark.node.BlockQuote
import org.commonmark.node.BulletList
import org.commonmark.node.Code
import org.commonmark.node.HtmlBlock
import org.commonmark.node.HtmlInline
import org.commonmark.node.ListItem
import org.commonmark.node.Paragraph
import org.commonmark.node.Text
import org.commonmark.parser.Parser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Lossless chunking — `MarkdownV2.renderChunked`: blocks packed whole while they fit,
 * natural-seam splits (code lines, list items, quote children, paragraph lines, inline
 * nodes), escaped-text flattening that keeps every character, and per-chunk validity
 * and length bounds.
 */
class ChunkingTest {
    @Test
    fun renderChunkedPassesParserAndOptionsThrough() {
        val parser =
            Parser
                .builder()
                .extensions(MarkdownV2.defaultExtensions + FootnotesExtension.create())
                .build()
        assertEquals(
            listOf("Text\\[^1\\]\n\n\\[^1\\]: The note"),
            MarkdownV2.renderChunked("Text[^1]\n\n[^1]: The note", parser = parser),
        )

        val table = "| a very long cell |\n| --- |\n| b |"
        val capped = MarkdownV2.renderChunked(table, options = RenderOptions(maxCellWidth = 5))
        assertTrue(capped.single().contains("a ve…"), "maxCellWidth was not applied: ${capped.single()}")
    }

    @Test
    fun chunkedHeadingPrefixStaysGluedToText() {
        // The hashes lead the first piece instead of becoming a bare "\#" chunk detached
        // from all text
        val pieces = MarkdownV2.renderChunked("# " + "x".repeat(50), 10)
        assertEquals("\\# xxxxxxx", pieces.first())
        pieces.forEach { piece -> assertTrue(piece.length <= 10, "over-long piece: $piece") }
    }

    @Test
    fun whitespaceRunNeverYieldsABlankChunk() {
        // A whitespace-only flattened piece can never be sent — the server trims message
        // text and rejects blank text with a 400 — so it drops; pre-fix a 700-space run
        // with a 300 limit shipped blank chunks. The joined text loses only whitespace
        // Telegram would never display
        val pieces = MarkdownV2.renderChunked("a" + " ".repeat(700) + "b", 300)
        assertTrue(pieces.size >= 2)
        pieces.forEach { piece ->
            assertTrue(piece.isNotBlank(), "blank piece")
            assertTrue(piece.length <= 300, "piece of ${piece.length}")
            assertTelegramParseable(piece, "whitespaceRun")
        }
        assertTrue(pieces.first().startsWith("a"))
        assertTrue(pieces.last().endsWith("b"))
    }

    @Test
    fun chunkedHeadingPrefixSurvivesWhenFirstNodeFitsWithoutIt() {
        // The heading's first inline node fits the limit only with its "\# " lead
        // flattened to text: the marker rides the flattened text (the README pins marker
        // drops to the tiny limits no seam can reserve the width at — dropping it to keep
        // one node's rendered structure silently un-headed the heading's chunks), and the
        // node's own emphasis yields to the flatten, the same trade every flatten makes
        val pieces = MarkdownV2.renderChunked("# *abcdefghij* " + "z".repeat(30), 12)
        assertEquals("\\# abcdefghi", pieces.first())
        // The flatten cuts at escape-unit boundaries, so the node's last character splits
        // into the tail piece the following text packs behind
        assertEquals("j " + "z".repeat(30), pieces.drop(1).joinToString(""))
        pieces.forEach { piece -> assertTrue(piece.length <= 12, "over-long piece: $piece") }
    }

    @Test
    fun chunkedEmptyHeadingFlattensOverLimitMarkerLead() {
        // An empty ATX heading renders to its escaped hashes alone; with a limit below
        // the lead's length the bare marker used to flush as one over-limit chunk (the
        // drop-the-lead trade needs a node to keep — an empty heading has none)
        val pieces = MarkdownV2.renderChunked("###", 4)
        assertTrue(pieces.isNotEmpty(), "visible render produced no chunks")
        pieces.forEach { piece ->
            assertTrue(piece.length <= 4, "over-long piece: $piece")
            assertTrue(piece.isNotEmpty(), "empty piece: $pieces")
        }
        assertEquals(MarkdownV2.render("###"), pieces.joinToString(""))

        val deep = MarkdownV2.renderChunked("######", 5)
        deep.forEach { piece -> assertTrue(piece.length <= 5, "over-long piece: $piece") }
        assertEquals(MarkdownV2.render("######"), deep.joinToString(""))
    }

    @Test
    fun chunkedCommentOnlyHeadingKeepsTheVisibleRender() {
        // Every line group renders to nothing (a lone comment), so the lead is the whole
        // visible output: it used to be dropped outright — an empty chunk list for a
        // non-empty render
        val pieces = MarkdownV2.renderChunked("###### <!-- c -->", 10)
        assertTrue(pieces.isNotEmpty(), "visible render produced no chunks")
        pieces.forEach { piece -> assertTrue(piece.length <= 10, "over-long piece: $piece") }
        assertEquals(MarkdownV2.render("###### <!-- c -->"), pieces.joinToString(""))
    }

    @Test
    fun chunkedEmptyImageHeadingKeepsTheVisibleRender() {
        // The platform-independent twin of the comment shape: an image with neither alt
        // text nor URL renders to nothing inside the heading
        val pieces = MarkdownV2.renderChunked("###### ![]()", 10)
        assertTrue(pieces.isNotEmpty(), "visible render produced no chunks")
        pieces.forEach { piece -> assertTrue(piece.length <= 10, "over-long piece: $piece") }
        assertEquals(MarkdownV2.render("###### ![]()"), pieces.joinToString(""))
    }

    @Test
    fun singleChunkPackingMatchesRenderForBlankBlocks() {
        // A document that fits one chunk must chunk to exactly its full render: the
        // blank-render shapes (a nothing-rendering paragraph, an all-blank-body list,
        // consecutive blank children inside a quote) used to be the exception — render
        // doubled their block separator where this side's blank skip dropped it
        for (content in listOf("A\n\n![]()\n\nC", "A\n\n- \n\nC", "> a\n>\n> ![]()\n>\n> ![]()\n>\n> c")) {
            assertEquals(listOf(MarkdownV2.render(content)), MarkdownV2.renderChunked(content, 4096))
        }
    }

    @Test
    fun renderChunkedWhitespaceOnlySingleBlockYieldsNoChunksViaAst() {
        // The nothing-content skip covers the single-block entry too: a block whose
        // whole render is whitespace yields no chunk, exactly as the document path's
        // isNotBlank guard drops it from block packing
        val paragraph = Paragraph().apply { appendChild(Text("   ")) }
        assertEquals(emptyList(), MarkdownV2.renderChunked(paragraph, 30))
    }

    @Test
    fun allBlankQuoteSingleNodeKeepsItsBareMarkerLine() {
        // An all-blank-child quote renders to the single bare ">" — visit(blockQuote)'s
        // empty-pieces fallback. The single-block entry used to walk the children alone
        // and return no chunks at all, where the document entry packs that marker line
        // The default parser never returns null for non-null input; the shape needs its
        // empty-image paragraph, so assert through to the quote child
        val quote = MarkdownV2.defaultParser.parse("> ![]()")!!.firstChild!!
        assertEquals(listOf(">"), MarkdownV2.renderChunked(quote))
        assertEquals(MarkdownV2.renderChunked("> ![]()"), MarkdownV2.renderChunked(quote))
    }

    @Test
    fun allBlankQuoteAfterFlushKeepsItsMarkerLine() {
        // The quote's ">" did not fit alongside "x" and opened its own chunk — the walk
        // used to emit nothing for it there, dropping the quote's whole render from the
        // chunk list (the marker is 1 char and fits every chunking maxLength)
        assertEquals(listOf("x", ">"), MarkdownV2.renderChunked("x\n\n> ![]()", 2))
    }

    @Test
    fun quoteChildEdgeWhitespacePacksLikeTheFullRender() {
        // Hand-built AST only — the parser strips a paragraph's edge whitespace:
        // chunkQuote used to trim each child's render before packing (a trailing space
        // dropped mid-chunk), where the full render keeps it (renderQuoteChild trims
        // newlines only); a whitespace-only child still skips on both sides
        val quote =
            BlockQuote().apply {
                appendChild(Paragraph().apply { appendChild(Text("a ")) })
                appendChild(Paragraph().apply { appendChild(Text("b")) })
            }
        assertEquals("> a \n>\n> b", MarkdownV2.render(quote))
        assertEquals(listOf(MarkdownV2.render(quote)), MarkdownV2.renderChunked(quote, 4096))
    }

    @Test
    fun chunkedOverLimitListSkipsBlankItemsLikeTheFullRender() {
        // A blank-bodied item mid-list used to render a bare "• " line in the full
        // render while the chunking walk skipped it — render, truncation and chunking
        // now agree it is no-content
        val content =
            buildString {
                repeat(20) { append("- item ").append(it).append(" pad pad pad pad\n") }
                append("-\n")
            }
        val full = MarkdownV2.render(content)
        assertFalse(full.lines().any { it == "• " || it == "•" }, "full render kept a blank item marker: $full")

        val chunks = MarkdownV2.renderChunked(content, 100)
        assertTrue(chunks.size > 1, "expected multiple chunks: $chunks")
        chunks.forEach { chunk ->
            assertTrue(chunk.length <= 100, "over-long chunk: ${chunk.take(50)}")
            assertFalse(chunk.lines().any { it == "• " || it == "•" }, "blank item marker leaked into chunk: $chunk")
        }
    }

    @Test
    fun chunkedCodeSpansAcrossNodeSeamDoNotGlue() {
        // Two code spans separated only by a tag pair that renders to nothing would
        // pack directly against each other at the per-node seam; the seam state passes
        // into each node's fresh visitor, so the second span degrades to escaped text
        // instead of gluing `` (pre-fix the chunk carried `c``d`)
        val content = "`c`<kbd>`d`</kbd>" + " tail".repeat(10)
        val pieces = MarkdownV2.renderChunked(content, 16)
        pieces.forEach { piece ->
            assertTrue(piece.length <= 16, "over-long piece: $piece")
            assertFalse(piece.contains("``"), "glued backticks in piece: $piece")
        }
        assertTrue(pieces.joinToString("").run { 'c' in this && 'd' in this }, "content lost: $pieces")
    }

    @Test
    fun chunkedListItemMarkerDroppedWhenLimitTooSmall() {
        // No room for the marker plus one escape unit: text wins, the marker is dropped
        // instead of a bare "1\." piece or an escapeChunks limit below its promised ≥2
        val pieces = MarkdownV2.renderChunked("1. " + "x".repeat(20), 5)
        assertTrue(pieces.isNotEmpty())
        pieces.forEach { piece ->
            assertTrue(piece.length <= 5, "over-long piece: $piece")
            assertFalse(piece.trim() == "1\\.", "bare marker piece: $piece")
        }
    }

    @Test
    fun singleFlattenedPieceStaysOpenForPacking() {
        // The first item renders past the limit (13 bold pairs — Markdown emphasis, so
        // plain-text extraction drops the markers) but its escaped plain text fits in
        // one piece with room to spare — the lone flattened piece used to be completed
        // outright, forcing the second item onto its own chunk instead of packing after
        // the flattened text (appendVerbatimChunks already kept its tail open;
        // flattenWithLead now matches that shape)
        val pieces = MarkdownV2.renderChunked("- " + "a**b**".repeat(13) + "\n- tail", 50)
        assertEquals(1, pieces.size)
        assertTrue(pieces.single().endsWith("\n• tail"), "tail not packed: ${pieces.single()}")
    }

    @Test
    fun escapeChunksOfEmptyTextIsOneEmptyPiece() {
        // appendVerbatimChunks and flattenWithLead take escaped.first()/last()
        // unconditionally — zero pieces would throw. Unreachable through the public API
        // (the isBlank guards upstream); the test pins the internal contract
        assertEquals(listOf(""), escapeChunks("", 2))
    }

    @Test
    fun renderChunkedShortContentSingleChunk() {
        assertEquals(listOf("*hello* world"), MarkdownV2.renderChunked("**hello** world"))
    }

    @Test
    fun renderChunkedSplitsAtBlockBoundaries() {
        assertEquals(listOf("aaa", "bbb"), MarkdownV2.renderChunked("aaa\n\nbbb", 3))
    }

    @Test
    fun renderChunkedSplitsParagraphLines() {
        assertEquals(listOf("aaaa\nbbbb", "cccc"), MarkdownV2.renderChunked("aaaa\nbbbb\ncccc", 9))
    }

    @Test
    fun renderChunkedSplitsInlineNodes() {
        // Boundary spaces are content — the Text nodes are "aa " and " cc " — so the
        // pieces carry their edge whitespace instead of trimming it away
        assertEquals(listOf("aa ", "_b_", " cc ", "_d_"), MarkdownV2.renderChunked("aa *b* cc *d*", 4))
    }

    @Test
    fun renderChunkedFlatteningLosesNoWhitespace() {
        // The last-resort escaped-text flattening must keep every character, spaces
        // included (pre-fix each piece was trimmed, dropping spaces at piece edges)
        val content = "x ".repeat(3000)
        val chunks = MarkdownV2.renderChunked(content, maxLength = 4096)
        assertTrue(chunks.size > 1)
        chunks.forEach { assertTrue(it.length <= 4096, "over-long chunk: $it") }
        assertEquals(3000, chunks.sumOf { chunk -> chunk.count { it == 'x' } })
        assertEquals(2999, chunks.sumOf { chunk -> chunk.count { it == ' ' } })
    }

    @Test
    fun renderChunkedOversizedItemFlatteningKeepsSpaces() {
        // Same guarantee down the list-item flattening path: every content space survives
        // ("a b " x200 = 400 spaces, the paragraph-final one is parser-stripped, and the
        // kept "• " marker adds its own — 399 + 1)
        val chunks = MarkdownV2.renderChunked("- " + "a b ".repeat(200), 50)
        assertTrue(chunks.size > 1)
        chunks.forEach { assertTrue(it.length <= 50, "over-long chunk: $it") }
        assertEquals(400, chunks.sumOf { chunk -> chunk.count { it == 'a' || it == 'b' } })
        assertEquals(400, chunks.sumOf { chunk -> chunk.count { it == ' ' } })
    }

    @Test
    fun renderChunkedOversizedItemKeepsFlattenedTrailingWhitespace() {
        // Code content keeps its trailing spaces where prose cannot (the parser strips
        // EOL spaces in paragraphs, fenced blocks do not), so the flattened item's text
        // ends in " " — the tail piece flushes raw, never trimmed (pre-fix the final
        // trimEnd dropped the spaces too). The source is the item body's de-formatted
        // render (markers live only in rendered output), where the code literal's final
        // newline is the fence's line separator — message-tail whitespace that never
        // displays, the documented exception — so the space survives it
        val chunks = MarkdownV2.renderChunked("- ```\n  aaaa \n  bbbb \n  ```", 10)
        assertEquals(listOf("• aaaa \nbb", "bb "), chunks)
        chunks.forEach { chunk -> assertTrue(chunk.length <= 10, "over-long chunk: $chunk") }
    }

    @Test
    fun renderChunkedOversizedItemKeepsNestedListMarkers() {
        // The flatten seam's text source is the item body's de-formatted render: a
        // nested list's markers exist only in rendered output (the AST plain
        // extraction carries none), and pre-fix they dropped at ANY limit the item
        // alone exceeded — while the public contract scopes marker loss to limits too
        // small to hold the marker beside a first content unit, and 40 holds
        // "• 1\. " plus 34 a's. The ordered marker and the nested bullet both pin it
        val ordered = MarkdownV2.renderChunked("- 1. " + "a".repeat(60), 40)
        assertEquals(listOf("• 1\\. " + "a".repeat(34), "a".repeat(26)), ordered)
        val nested = MarkdownV2.renderChunked("- - " + "c".repeat(60), 30)
        assertEquals(listOf("• • " + "c".repeat(26), "c".repeat(28), "c".repeat(6)), nested)
        (ordered + nested).forEach { assertTelegramParseable(it, "nestedMarkerFlatten") }
    }

    @Test
    fun renderChunkedOversizedQuoteChildKeepsFlattenedTrailingWhitespace() {
        // Same guarantee down the quote-child paths: "> aaaa " keeps its trailing space
        // wherever it lands. The structured seam routes a fence child through the
        // prefixed-fence packer, whose quote-level budget here cannot hold even one
        // content character between the marker lines — so the packer's tiny-limit tier
        // flattens the content as quoted text, line per line, trailing spaces included
        val chunks = MarkdownV2.renderChunked("> ```\n> aaaa \n> bbbb \n> ```", 12)
        assertEquals(listOf("> aaaa ", "> bbbb "), chunks)
        chunks.forEach { chunk -> assertTrue(chunk.length <= 12, "over-long chunk: $chunk") }
    }

    @Test
    fun renderChunkedOversizedInlineNodeKeepsFlattenedTrailingWhitespace() {
        // A code span's literal may end in spaces (CommonMark strips a leading/trailing
        // pair only when both ends are spaced); the flattened tail piece keeps them
        // (pre-fix the paragraph's final trimEnd dropped the two trailing spaces)
        val chunks = MarkdownV2.renderChunked("`" + "a".repeat(20) + "  `", 8)
        assertEquals(listOf("aaaaaaaa", "aaaaaaaa", "aaaa  "), chunks)
        chunks.forEach { chunk -> assertTrue(chunk.length <= 8, "over-long chunk: $chunk") }
    }

    @Test
    fun renderChunkedDropsWhitespaceOnlyTailPiece() {
        // The flattening may leave a tail piece that is nothing but whitespace (a code
        // span's trailing spaces again). An earlier round kept it as text, but a
        // whitespace-only chunk can never be sent — the server trims message text and
        // rejects blank text with a 400, and "every piece independently sendable" is
        // the chunking contract — so the final flush drops it; the loss is whitespace
        // Telegram would never display (the twin flattening guards drop blank middle
        // pieces for the same reason)
        val chunks = MarkdownV2.renderChunked("`" + "a".repeat(9) + " ".repeat(9) + "`", 9)
        assertEquals(listOf("aaaaaaaaa"), chunks)
        chunks.forEach { chunk -> assertTrue(chunk.length <= 9, "over-long chunk: $chunk") }
    }

    @Test
    fun renderChunkedSplitsCodeBlockLines() {
        assertEquals(
            listOf("```\naaaa\n```", "```\nbbbb\n```", "```\ncccc\n```"),
            MarkdownV2.renderChunked("```\naaaa\nbbbb\ncccc\n```", 12),
        )
    }

    @Test
    fun renderChunkedSplitsOversizedCodeLineIntoFencedSegments() {
        assertEquals(
            List(5) { "```\naaaa\n```" },
            MarkdownV2.renderChunked("```\n" + "a".repeat(20) + "\n```", 12),
        )
    }

    @Test
    fun renderChunkedListItemsKeepNumberingAcrossChunks() {
        assertEquals(
            listOf("1\\. aaaa", "2\\. bbbb", "3\\. cccc"),
            MarkdownV2.renderChunked("1. aaaa\n2. bbbb\n3. cccc", 10),
        )
    }

    @Test
    fun renderChunkedOversizedItemFlattensWithMarkerOnFirstPiece() {
        assertEquals(listOf("• aaaa", "bbbb"), MarkdownV2.renderChunked("- aaaabbbb", 6))
    }

    @Test
    fun renderChunkedSplitsQuoteChildren() {
        assertEquals(listOf("> aaaa", "> bbbb"), MarkdownV2.renderChunked("> aaaa\n>\n> bbbb", 8))
    }

    @Test
    fun renderChunkedOversizedQuoteChildSplitsLines() {
        assertEquals(listOf("> aaaaaa", "> aaaaaa"), MarkdownV2.renderChunked("> " + "a".repeat(12), 8))
    }

    @Test
    fun renderChunkedOversizedLineDegradesToEscapedUnits() {
        assertEquals(listOf("aaaa", "\\*bbb", "b"), MarkdownV2.renderChunked("aaaa*bbbb", 5))
    }

    @Test
    fun renderChunkedNeverSplitsEscapeUnitsAndLosesNoText() {
        // '.' is a special character that never forms an entity, so the whole paragraph
        // stays plain text and the chunks' concatenation must equal the full escape
        val content = "a.b".repeat(60)
        val chunks = MarkdownV2.renderChunked(content, 7)
        assertTrue(chunks.size > 1)
        chunks.forEach { chunk ->
            assertTrue(chunk.length <= 7)
            assertFalse(chunk.endsWith("\\"), "escape sequence split across chunks: $chunk")
        }
        assertEquals(MarkdownV2.escape(content), chunks.joinToString(""))
    }

    @Test
    fun renderChunkedNonPositiveMaxLengthSingleChunk() {
        val content = "word ".repeat(2000)
        assertEquals(listOf(MarkdownV2.render(content)), MarkdownV2.renderChunked(content, 0))
        assertEquals(listOf(MarkdownV2.render(content)), MarkdownV2.renderChunked(content, -5))
    }

    @Test
    fun renderChunkedMaxLengthOneSingleChunk() {
        // A positive size below 2 cannot hold even one escaped special character, so it
        // joins 0 and the negatives on the no-chunking path
        val content = "word ".repeat(2000)
        assertEquals(listOf(MarkdownV2.render(content)), MarkdownV2.renderChunked(content, 1))
    }

    @Test
    fun renderChunkedDefaultLimitSplitsHugeParagraph() {
        val content = "word ".repeat(2000)
        val chunks = MarkdownV2.renderChunked(content)
        assertTrue(chunks.size > 1)
        chunks.forEach { assertTrue(it.length <= maxMessageLength) }
        assertEquals(content.count { it.isLetter() }, chunks.sumOf { chunk -> chunk.count { it.isLetter() } })
    }

    @Test
    fun renderChunkedEmptyContentYieldsNoChunks() {
        assertEquals(emptyList(), MarkdownV2.renderChunked(""))
    }

    @Test
    fun renderChunkedViaAst() {
        val document = MarkdownV2.defaultParser.parse("aaa\n\nbbb")!!
        assertEquals(listOf("aaa", "bbb"), MarkdownV2.renderChunked(document, 3))
        val paragraph = document.firstChild as Paragraph
        assertEquals(listOf("aaa"), MarkdownV2.renderChunked(paragraph, 3))
    }

    @Test
    fun renderChunkedEmptyRenderingBlocksYieldNoChunksViaAst() {
        val htmlComment = HtmlBlock()
        htmlComment.literal = "<!-- hidden -->"
        assertEquals(emptyList(), MarkdownV2.renderChunked(htmlComment, 30))
        assertEquals(emptyList(), MarkdownV2.renderChunked(TableBlock(), 30))
    }

    @Test
    fun renderChunkedTableDegradesToFencedChunks() {
        val chunks =
            MarkdownV2.renderChunked(
                "| a | b |\n| --- | --- |\n| 1 | 2 |\n| 3 | 4 |",
                30,
            )
        assertEquals(4, chunks.size)
        chunks.forEach { chunk ->
            assertTrue(chunk.length <= 30)
            assertTrue(chunk.startsWith("```"))
            assertTrue(chunk.endsWith("```"))
        }
    }

    @Test
    fun renderChunkedMixedDocumentAllChunksBounded() {
        val content =
            """
            # Title here

            > quoted line one
            > quoted line two

            - first item
            - second item

            ```
            code one
            code two
            ```
            """.trimIndent()
        val chunks = MarkdownV2.renderChunked(content, 30)
        assertTrue(chunks.size > 1)
        chunks.forEach { chunk ->
            assertTrue(chunk.isNotBlank())
            assertTrue(chunk.length <= 30, "over-long chunk: $chunk")
        }
    }

    @Test
    fun renderChunkedBareUrlDegradationLosesNoText() {
        // An empty-label link/image renders to the bare escaped URL; when that alone
        // exceeds the limit, the flattening path must carry every character (pre-fix the
        // blank plain-text extraction dropped the whole content and the call returned no
        // chunks at all)
        val url = "https://example.com/" + "a".repeat(5000)
        for (content in listOf("![]($url)", "[]($url)")) {
            val chunks = MarkdownV2.renderChunked(content, 4096)
            assertTrue(chunks.isNotEmpty(), "content was lost entirely")
            chunks.forEach { chunk -> assertTrue(chunk.length <= 4096, "over-long chunk: ${chunk.take(60)}") }
            assertEquals(MarkdownV2.escape(url), chunks.joinToString(""), "text lost for: ${content.take(20)}")
        }
    }

    @Test
    fun renderChunkedFlattenedLinkKeepsItsUrl() {
        // The flattening seam used to keep only the label — the URL vanished, where
        // toPlainText deliberately keeps the `label (url)` shape; the two fallback paths
        // must agree
        val chunks = MarkdownV2.renderChunked("[x](y)", maxLength = 3)
        assertEquals(listOf("x ", "\\(y", "\\)"), chunks)
        assertEquals("x (y)", MarkdownV2.toPlainText(chunks.joinToString("")))
    }

    @Test
    fun renderChunkedFlattenedItemDropsInvisibleInlineMarkup() {
        // The flattening fallback's plain text must agree with the renderer: "<!"/"<?"
        // inline markup drops (pre-fix only "<!--" was filtered, so declarations leaked
        // into the flattened chunks)
        val item =
            ListItem().apply {
                appendChild(
                    Paragraph().apply {
                        appendChild(Text("a".repeat(3000)))
                        appendChild(HtmlInline("<!D decl>"))
                        appendChild(Text("b".repeat(3000)))
                    },
                )
            }
        val list = BulletList().apply { appendChild(item) }
        val chunks = MarkdownV2.renderChunked(list, 20)
        chunks.forEach { chunk -> assertTrue(chunk.length <= 20, "over-long chunk: $chunk") }
        assertEquals("• " + "a".repeat(3000) + "b".repeat(3000), chunks.joinToString(""))
    }

    @Test
    fun renderChunkedFlattenedItemDropsInvisibleBlock() {
        // Same agreement for comment/declaration HTML blocks: the renderer drops them
        // (visit(htmlBlock)), so the flattened text cannot carry them either (pre-fix the
        // block literal leaked in verbatim)
        val item =
            ListItem().apply {
                appendChild(
                    HtmlBlock().apply {
                        literal = "<!-- hidden -->\n<!DOCTYPE doc>\n"
                    },
                )
                appendChild(Paragraph().apply { appendChild(Text("a".repeat(3000))) })
            }
        val list = BulletList().apply { appendChild(item) }
        val chunks = MarkdownV2.renderChunked(list, 20)
        chunks.forEach { chunk -> assertTrue(chunk.length <= 20, "over-long chunk: $chunk") }
        assertEquals("• " + "a".repeat(3000), chunks.joinToString(""))
    }

    @Test
    fun chunkedThematicBreakFlattensInsteadOfVanishing() {
        // A break renders to "———" but extracted to no plain text, so the flatten seam
        // skipped it as no-content: an over-limit bare "---" chunked to zero pieces
        // while the full render emits visible output (pre-fix renderChunked("---", 2)
        // returned an empty list)
        assertEquals(listOf("——", "—"), MarkdownV2.renderChunked("---", 2))
    }

    @Test
    fun chunkedQuotedThematicBreakFlattensInsteadOfVanishing() {
        // The same gap through the quote seam: "> ———" over the limit flattened to
        // nothing and the whole quote chunked away (pre-fix renderChunked("> ---", 4)
        // returned an empty list)
        assertEquals(listOf("> ——", "> —"), MarkdownV2.renderChunked("> ---", 4))
    }

    @Test
    fun chunkLengthBoundHoldsAcrossLimitSweep() {
        // The per-chunk length bound checked across a sweep of limits, not just the
        // hand-picked ones (the sibling sweep in TruncationTest covers the render side;
        // the sweep starts at 2 because 1 and below return the full render as a single
        // chunk by contract)
        for (content in sweepContents()) {
            for (length in 2..96) {
                for (chunk in MarkdownV2.renderChunked(content, length)) {
                    assertTrue(
                        chunk.length <= length,
                        "len=$length gave ${chunk.length}: ${chunk.take(50).replace("\n", "\\n")}",
                    )
                    assertTelegramParseable(chunk, "chunk sweep len=$length of ${content.replace("\n", "\\n")}")
                }
            }
        }
    }

    @Test
    fun flushedNodeRendersFreshAtChunkStart() {
        // Hand-built adjacent code spans (the parser merges source-level ones): the
        // second span's seam degradation — its opening backtick would glue onto the
        // previous chunk's closing one — must not survive the flush that starts a new
        // chunk, where nothing precedes it to glue onto. Pre-fix the suppressed render
        // (escaped text, no delimiters) was baked in before the fit decision
        val paragraph = Paragraph()
        paragraph.appendChild(Text("a "))
        paragraph.appendChild(Code("b"))
        paragraph.appendChild(Code("!!!!"))
        paragraph.appendChild(Text(" d"))
        val chunks = MarkdownV2.renderChunked(paragraph, 12)
        assertEquals(listOf("a `b`", "`!!!!` d"), chunks)
        chunks.forEach { assertTelegramParseable(it, "flushedNodeFresh") }
    }

    @Test
    fun trailingWhitespaceShapesChunkToTheFullRender() {
        // The full render trims trailing whitespace at output time and the chunk
        // pipeline's flushes trim the same way, so a single chunk at a huge limit is
        // byte-for-byte the full render — trailing spaces inside a code entity (where a
        // whole-string trim cannot reach) and code-fence tail spaces included
        for (content in listOf(
            "hello\n\n` x  `",
            "text\n\n    indented code  ",
            "```\ncode line with trailing spaces   \n```",
            "para one  \npara two after hard break",
            "> quoted with trailing   \n\nfinal para",
        )) {
            assertEquals(listOf(MarkdownV2.render(content)), MarkdownV2.renderChunked(content, 100000))
        }
    }

    // ---------- blank chunks never ship / heading bodies never drop (fourth audit) ----------

    @Test
    fun footnoteWhitespaceRunNeverYieldsABlankChunk() {
        // The verbatim flattening seam (appendVerbatimChunks) used to ship whitespace-only
        // middle pieces — the server trims message text and rejects blank text with a 400.
        // Pre-fix a 30-space run inside a footnote code span at limit 6 shipped four
        val pieces = MarkdownV2.renderChunked("[^1]: a`" + " ".repeat(30) + "`b", 6)
        assertTrue(pieces.size >= 2, "expected a split: $pieces")
        pieces.forEach { piece ->
            assertTrue(piece.isNotBlank(), "blank chunk shipped: $pieces")
            assertTrue(piece.length <= 6, "over-long chunk: $piece")
            assertTelegramParseable(piece, "footnoteWhitespaceChunk")
        }
    }

    @Test
    fun inlineSeamWhitespaceNeverYieldsABlankChunk() {
        // flushRaw at the inline seam used to ship the whitespace tail of a flattened
        // node as its own chunk
        val pieces = MarkdownV2.renderChunked("hello *world* and `code` here", 5)
        pieces.forEach { piece ->
            assertTrue(piece.isNotBlank(), "blank chunk shipped: $pieces")
            assertTrue(piece.length <= 5, "over-long chunk: $piece")
        }
    }

    @Test
    fun quoteWhitespaceRunNeverYieldsABlankChunk() {
        // The quote path's verbatim flush used to ship bare space segments when the
        // limit was too small for the "> " prefix
        val pieces = MarkdownV2.renderChunked("> a`" + " ".repeat(10) + "`b", 3)
        pieces.forEach { piece ->
            assertTrue(piece.isNotBlank(), "blank chunk shipped: $pieces")
            assertTrue(piece.length <= 3, "over-long chunk: $piece")
            assertTelegramParseable(piece, "quoteWhitespaceChunk")
        }
    }

    @Test
    fun headingBodyNeverLostAtSmallLimits() {
        // Pre-fix the lead logic measured "content beyond the lead" by length: content
        // exactly as long as the dropped lead read as the lead itself, and flattenWithLead
        // deleted it (keepLead false at tiny limits). The lead is tracked by flag now —
        // only the marker may drop, never the body text
        assertEquals(listOf("abc", "zzz"), MarkdownV2.renderChunked("# abc`zzz`", 3))
        assertEquals(listOf("abcd", "efg", "zzzz", "z"), MarkdownV2.renderChunked("# abcdefg`zzzzz`", 4))
        assertEquals(listOf("abcdefgh", "`z`"), MarkdownV2.renderChunked("###### abcdefgh`z`", 8))
        assertEquals(listOf("ab", "zz"), MarkdownV2.renderChunked("# ab`zz`", 2))
    }

    @Test
    fun headingBodySurvivesAcrossTheSmallLimitWindow() {
        // The whole window where the lead machinery operates (limits 2-9 × levels 1-6):
        // every non-whitespace character of the body must survive in the joined chunks
        for (content in listOf(
            "# abcdefgh`z`",
            "## abcdefg`zz`",
            "### abcdef`zzz`",
            "#### abcde`zzzz`",
            "##### abcd`zzzzz`",
            "###### abc`zzzzzz`",
        )) {
            val letters = content.substringAfter(' ').substringBefore('`')
            val zs = content.substringAfter('`').dropLast(1)
            for (limit in 2..9) {
                val pieces = MarkdownV2.renderChunked(content, limit)
                assertTrue(pieces.isNotEmpty(), "no chunks at $limit for $content")
                val joined = pieces.joinToString("")
                assertTrue(joined.contains(letters), "letters lost at $limit: $pieces")
                assertTrue(joined.contains(zs), "tail lost at $limit: $pieces")
                pieces.forEach { piece ->
                    assertTrue(piece.isNotBlank(), "blank chunk at $limit: $pieces")
                    assertTrue(piece.length <= limit, "over-long chunk at $limit: $piece")
                }
            }
        }
    }

    @Test
    fun oversizedQuoteChildChunksStructured() {
        // The MarkdownV2 twin of the HTML/entities quote seams: an oversized child
        // chunks on its own and its pieces re-prefix line by line, so inline
        // formatting, list markers and ordered numbering all survive (the old
        // whole-child flatten lost every one of them). The HTML twin keeps its bold
        // in the same position — the first piece
        val words = "word ".repeat(50)
        val pieces = MarkdownV2.renderChunked("> **bold** " + words, 60)
        assertTrue(pieces.size > 1)
        assertEquals("> *bold*", pieces.first())
        pieces.forEach { piece ->
            assertTrue(piece.length <= 60, "over-long piece: $piece")
            assertTelegramParseable(piece, "structuredQuoteBold")
        }
        assertEquals(
            "<blockquote><b>bold</b></blockquote>",
            TelegramHtml.renderChunked("> **bold** " + words, 60).first(),
        )

        // Oversized list items flatten on both string sides (the marker and numbering
        // survive, the inline formatting yields) — the pin is the numbering, and the
        // continuation item joining the tail piece across the seam
        val numbered = MarkdownV2.renderChunked("> 1. **bold** " + words + "\n> 2. two", 60)
        assertTrue(numbered.first().startsWith("> 1\\. bold"), "numbering lost: ${numbered.first()}")
        assertTrue(numbered.last().contains("2\\. two"), "tail item lost: ${numbered.last()}")
        numbered.forEach { piece ->
            assertTrue(piece.length <= 60, "over-long piece: $piece")
            assertTelegramParseable(piece, "structuredQuoteList")
        }
    }

    @Test
    fun fenceSeamDropsThePendingBlankLine() {
        // A blank content line pending at the seam drops: the HTML and entities twins'
        // pieces show no blank line there (the server trims it), so the formats agree
        // on the display (pre-fix this piece kept a visible blank line: "```\na\n\n```")
        val pieces = MarkdownV2.renderChunked("```\na\n\n" + "b".repeat(40) + "\n```", 30)
        assertEquals("```\na\n```", pieces.first())
        pieces.forEach { piece ->
            assertTrue(piece.length <= 30, "over-long piece: $piece")
            assertTelegramParseable(piece, "fenceSeamBlankLine")
        }
    }

    // ---------- quoted list items holding fence-wrapped blocks (fifth audit) ----------

    @Test
    fun chunkedQuoteListCodeFenceRegroupsMarkersPerChunk() {
        // The quote seam's per-line decomposition paired fence lines only on a bare
        // "```" line start, but a fence inside a list item opens behind the item marker
        // ("• ```") and closes behind the continuation indent ("  ```"): the pair went
        // unrecognized and the chunk boundary stranded an unterminated fence on both
        // sides (pre-fix: ["> • ```\n>   c", ">   ```"], each unsendable — "Can't find
        // end of the entity"). The fence now regroups with both markers re-emitted on
        // every chunk, the bullet keeping its association on the opener line
        val pieces = MarkdownV2.renderChunked("> - ```\n>   c\n>   ```", 20)
        assertEquals(listOf("> • ```\n  c\n> ```"), pieces)
        assertTelegramParseable(pieces.single(), "quoteListFence")
    }

    @Test
    fun chunkedQuoteOrderedListCodeFenceRegroupsMarkersPerChunk() {
        // The ordered twin: the marker's escaped dot ("1\. ") sat between the line
        // start and the fence — the same blind spot as the bullet and the indent
        val pieces = MarkdownV2.renderChunked("> 1. ```\n>    c1\n>    c2\n>    ```", 28)
        assertEquals(listOf("> 1\\. ```\n   c1\n   c2\n> ```"), pieces)
        assertTelegramParseable(pieces.single(), "quoteOrderedListFence")
    }

    @Test
    fun chunkedQuoteFootnoteFenceKeepsEveryChunkParseable() {
        // The marker classification saw through the list structures a fence hides
        // behind but not the footnote definition's escaped label ("\[^1\]: ```" —
        // the label renders ahead of the definition's first block): the opener went
        // unpaired and rode into its chunk raw, stranding an unterminated fence on
        // both sides (pre-fix chunk 1 was "> \[^1\]: ```\n>" — "Can't find the end
        // of the PRE entity"). The label line now classifies as the opener; at this
        // tiny limit the pair's budget tier flattens and the label re-seats as
        // quoted text while the empty fence drops — the flatten's own blank line
        // (the dropped fence's block separator) quoting as the bare ">" line the
        // full render shows between the label and what follows
        val pieces = MarkdownV2.renderChunked("> [^1]: ```\n>   code one\n>   ```", 18)
        assertEquals(listOf("> \\[^1\\]: \n>\n>", "> code one", "> ```\n>\n> ```"), pieces)
        pieces.forEach { assertTelegramParseable(it, "quoteFootnoteFence") }
    }

    @Test
    fun chunkedQuoteFootnoteFenceRegroupsMarkersPerChunk() {
        // At a limit the prefixed pair fits whole, the label keeps its fence — the
        // same whole-piece shape the list-marker twins above pin
        val pieces = MarkdownV2.renderChunked("> [^1]: ```\n>   code one\n>   ```", 24)
        assertEquals(listOf("> \\[^1\\]: ```\n>\n> ```", "> code one", "> ```\n>\n> ```"), pieces)
        pieces.forEach { assertTelegramParseable(it, "quoteFootnoteFenceRegroup") }
    }

    @Test
    fun chunkedQuoteListTableDegradesToFenceGroupsNotStrandedMarkers() {
        // The table (fence-wrapped render) twin of the code-fence shape
        val pieces = MarkdownV2.renderChunked("> - | a | b |\n>   | --- | --- |\n>   | 1 | 2 |", 61)
        pieces.forEach { piece ->
            assertTrue(piece.length <= 61, "over-long piece: $piece")
            assertTelegramParseable(piece, "quoteListTable")
            assertEquals(0, Regex("```").findAll(piece).count() % 2, "stranded fence: $piece")
        }
        assertTrue(pieces.joinToString("").contains("| a"), "table content lost: $pieces")
    }

    @Test
    fun chunkedQuoteListHtmlBlockNeverStrandsTheFence() {
        // The HTML block twin (also fence-wrapped inside the item)
        val pieces = MarkdownV2.renderChunked("> - <div>\n>   x\n>   </div>", 34)
        pieces.forEach { piece ->
            assertTrue(piece.length <= 34, "over-long piece: $piece")
            assertTelegramParseable(piece, "quoteListHtmlBlock")
            assertEquals(0, Regex("```").findAll(piece).count() % 2, "stranded fence: $piece")
        }
        assertTrue(pieces.joinToString("").contains("<div>"), "html content lost: $pieces")
    }

    @Test
    fun chunkedQuoteListLongFenceStaysSendableAtTheDefaultLimit() {
        // The default-4096 window: the item fits the inner limit but its "> "-prefixed
        // lines overflow it, so the decomposition fires at scale — every chunk must
        // stay sendable (pre-fix two of the three chunks carried a stranded fence
        // marker and drew a 400 "can't parse entities")
        val content = "intro text\n\n> - ```\n" + (1..800).joinToString("") { ">   x\n" } + ">   ```\n"
        val chunks = MarkdownV2.renderChunked(content)
        assertTrue(chunks.size > 1, "expected a split: ${chunks.size}")
        chunks.forEach { chunk ->
            assertTrue(chunk.length <= 4096, "over-long chunk: ${chunk.length}")
            assertTelegramParseable(chunk, "quoteListFenceDefaultLimit")
        }
        assertEquals(content.count { it == 'x' }, chunks.sumOf { it.count { c -> c == 'x' } }, "code content lost")
    }

    @Test
    fun chunkedQuoteListFenceShapesHoldAcrossLimitSweep() {
        // All four fence-wrapped kinds as quoted list items, swept across the limits:
        // every piece in limit, parseable, and no fence split — each regrouped fence
        // carries both markers, so a stranded one shows up as an odd marker count
        for (content in listOf(
            "> - ```\n>   c\n>   ```",
            "> 1. ```\n>    c1\n>    c2\n>    ```",
            "> - | a | b |\n>   | --- | --- |\n>   | 1 | 2 |",
            "> - <div>\n>   x\n>   </div>",
        )) {
            for (length in 2..120) {
                for (chunk in MarkdownV2.renderChunked(content, length)) {
                    assertTrue(
                        chunk.length <= length,
                        "len=$length gave ${chunk.length}: ${chunk.take(50).replace("\n", "\\n")}",
                    )
                    assertTelegramParseable(chunk, "quoteListFenceSweep len=$length")
                    assertEquals(
                        0,
                        Regex("```").findAll(chunk).count() % 2,
                        "stranded fence marker at len=$length: $chunk",
                    )
                }
            }
        }
    }

    // ---------- the tenth audit round: flatten separators and cross-format seams ----------

    @Test
    fun oversizedListItemFlattensWithoutGluingWords() {
        // The flatten fallback used to join the item's blocks with no separator at
        // all: the default 4096 limit shipped "alphabeta" mid-message — words welded
        // across a paragraph boundary, visible corruption the losslessness guarantee
        // forbids. The plain-text source separates blocks now, in every format
        val content = "- " + "alpha ".repeat(600) + "\n  " + "beta ".repeat(600)
        for (pieces in listOf(
            MarkdownV2.renderChunked(content),
            TelegramHtml.renderChunked(content),
            TelegramEntities.renderChunked(content).map { it.text },
        )) {
            assertTrue(pieces.size > 1, "the oversized item must split")
            val joined = pieces.joinToString("")
            assertFalse(joined.contains("alphabeta"), "words glued across a block boundary: ${joined.take(80)}")
            assertTrue(joined.contains("alpha"))
            assertTrue(joined.contains("beta"))
        }
    }

    @Test
    fun fenceSeamPendingBlankLineDropsInEveryFormat() {
        // The MarkdownV2 fence seam always dropped blank lines pending at a
        // mid-content seam; the HTML twin kept a trailing "\n" inside its <pre> and
        // the entities twin's PRE range covered it — the comment claiming the twins'
        // pieces "show none either" was wrong. The twins trim now: no piece's display
        // text may end on a blank line a seam crossed (the formats seam at different
        // limits — their wrapper overheads differ — so the check runs per format
        // across the whole crossing range; 16 is the HTML fence floor, below which
        // that format flattens to plain text)
        val content = "```\nabcdefgh\n\nijklmnop\n\nqrstuvwx\n```"
        for (limit in 16..25) {
            for (chunk in MarkdownV2.renderChunked(content, limit)) {
                val plain = MarkdownV2.toPlainText(chunk)
                assertFalse(plain.endsWith("\n"), "md piece ships a trailing blank line at limit=$limit: $plain")
            }
            for (chunk in TelegramHtml.renderChunked(content, limit)) {
                val plain = deformatHtml(chunk)
                assertFalse(plain.endsWith("\n"), "html piece ships a trailing blank line at limit=$limit: $plain")
            }
            for (piece in TelegramEntities.renderChunked(content, limit)) {
                assertFalse(
                    piece.text.endsWith("\n"),
                    "entities piece ships a trailing blank line at limit=$limit: ${piece.text}",
                )
                assertEntitiesValid(piece, "fenceSeamEntities limit=$limit")
            }
        }
    }

    @Test
    fun smallQuoteTailPacksWithTheOversizedChildInEveryFormat() {
        // The MarkdownV2 seam keeps an oversized quote child's last piece open for the
        // following children to pack alongside; the HTML and entities twins completed
        // every wrapped piece outright, so a small tail after a big child became its
        // own message where the twin packed one. The twins keep the tail open now:
        // the wrapper content here (17 chars) overflows a fresh HTML wrapper at 40 by
        // exactly one character, so its last seam piece stays open and the tail joins
        // it inside the same message
        val content = "> " + "y ".repeat(8) + "x\n>\n> tail"
        val md = MarkdownV2.renderChunked(content, 40)
        val html = TelegramHtml.renderChunked(content, 40)
        val entities = TelegramEntities.renderChunked(content, 40)
        assertTrue(md.last().contains("tail"))
        assertFalse(md.last() == "> tail", "md tail shipped alone: ${md.last()}")
        assertTrue(html.last().contains("tail"))
        assertFalse(html.last() == "<blockquote>tail</blockquote>", "html tail shipped alone: ${html.last()}")
        assertTrue(entities.last().text.contains("tail"))
        assertFalse(entities.last().text == "tail", "entities tail shipped alone: ${entities.last().text}")
        md.forEach { assertTelegramParseable(it, "quoteTailPack md") }
        html.forEach { assertTelegramHtmlParseable(it, "quoteTailPack html") }
        entities.forEach { assertEntitiesValid(it, "quoteTailPack entities") }
    }

    // ---------- the twelfth audit round: cross-line entities at the quote seam, recursion bound ----------

    @Test
    fun quotedCrossLineEntitiesNeverSplitIntoUnbalancedChunks() {
        // An oversized quoted piece whose inline formatting crosses a soft break — an
        // emphasis or a link spanning its two lines — used to decompose per line, shipping
        // both halves as unterminated entities Telegram rejects ("Can't find end of the
        // entity"). The seam now flattens such a piece to quoted escaped text: every
        // character stays, the formatting drops, and every piece parses
        for (content in listOf("> *aaa\n> bbb*", "> [aaa\n> bbb](https://e.com)")) {
            val full = MarkdownV2.toPlainText(MarkdownV2.render(content))
            for (limit in 2..40) {
                val pieces = MarkdownV2.renderChunked(content, limit)
                pieces.forEachIndexed { index, piece ->
                    assertTrue(piece.length <= limit, "over-limit piece #$index at $limit: $piece")
                    assertTelegramParseable(piece, "crossLineQuote #$index at $limit")
                }
                // the newline the seam splits at becomes a piece boundary — pieces are
                // separate messages, so the join compares whitespace-stripped (the
                // documented pure-whitespace exception family)
                assertEquals(
                    full.filterNot { it.isWhitespace() },
                    pieces.joinToString("") { MarkdownV2.toPlainText(it) }.filterNot { it.isWhitespace() },
                    "text drift at $limit",
                )
            }
        }
        // Clean pieces still split per line (formatting kept): a plain quoted paragraph
        // crosses no entity and keeps its per-line shape
        val plain = MarkdownV2.renderChunked("> aaa bbbb\n> cccc dddd", 16)
        plain.forEach { assertTelegramParseable(it, "cleanQuoteSplit") }
        assertTrue(plain.size > 1, "the clean quote should still split")
    }

    @Test
    fun deepNestedQuoteChunkingDoesNotOverflow() {
        // The quote seam recursed chunkQuote → appendStructuredQuoteChild → chunkBlockInto
        // once per nesting level with no bound: a 1500-level quote chain (a few kilobytes
        // of input) overflowed the stack on the JVM and crashed the Kotlin/Wasm process.
        // The depth cap flattens the chain past MAX_RENDER_DEPTH, the same bound the
        // renderer's renderQuoteChild applies
        val content = ">".repeat(1500) + " " + "x".repeat(5000)
        val pieces = MarkdownV2.renderChunked(content)
        assertTrue(pieces.isNotEmpty())
        pieces.forEachIndexed { index, piece ->
            assertTrue(piece.length <= MarkdownV2.MAX_MESSAGE_LENGTH, "over-limit piece #$index")
            assertTelegramParseable(piece, "deepQuoteChunk #$index")
        }
        // The entities twin, render and truncate alike
        val entityPieces = TelegramEntities.renderChunked(content)
        entityPieces.forEach { assertEntitiesValid(it, "deepQuoteChunk entities") }
        val truncated = TelegramEntities.render(content, MarkdownV2.MAX_MESSAGE_LENGTH)
        assertTrue(truncated.text.length <= MarkdownV2.MAX_MESSAGE_LENGTH)
        assertEntitiesValid(truncated, "deepQuoteChunk truncation")
    }
}
