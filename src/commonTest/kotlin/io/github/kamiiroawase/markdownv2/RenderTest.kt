package io.github.kamiiroawase.markdownv2

import org.commonmark.ext.footnotes.FootnotesExtension
import org.commonmark.ext.gfm.strikethrough.Strikethrough
import org.commonmark.ext.gfm.tables.TableBlock
import org.commonmark.ext.gfm.tables.TableBody
import org.commonmark.ext.gfm.tables.TableCell
import org.commonmark.ext.gfm.tables.TableHead
import org.commonmark.ext.gfm.tables.TableRow
import org.commonmark.node.BulletList
import org.commonmark.node.Document
import org.commonmark.node.Emphasis
import org.commonmark.node.FencedCodeBlock
import org.commonmark.node.HardLineBreak
import org.commonmark.node.HtmlBlock
import org.commonmark.node.HtmlInline
import org.commonmark.node.Image
import org.commonmark.node.Link
import org.commonmark.node.ListItem
import org.commonmark.node.Node
import org.commonmark.node.OrderedList
import org.commonmark.node.Paragraph
import org.commonmark.node.SoftLineBreak
import org.commonmark.node.StrongEmphasis
import org.commonmark.node.Text
import org.commonmark.parser.Parser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Rendering behavior — `MarkdownV2.render` without truncation: escaping rules, every
 * block kind, inline-HTML mapping, links/images, table degradation (display widths,
 * caps) and the linear-scan regressions. Behavior-level tests: feed input, assert the
 * exact rendered output. Tests suffixed `ViaAst` build the AST by hand to reach shapes
 * the CommonMark parser cannot produce from text (null literals, foreign children, deep
 * chains, lone surrogates). Test data is ASCII wherever possible;
 * non-ASCII appears only where the behavior under test is itself Unicode-specific
 * (display width, surrogate pairs).
 */
class RenderTest {
    @Test
    fun shortContentRenderedWithoutTruncation() {
        assertEquals("*hello* world", MarkdownV2.render("**hello** world"))
    }

    @Test
    fun specialCharactersAreEscapedAsLiterals() {
        for (char in "_*[]()~`>#+-=|{}.!\\") {
            assertEquals("a\\${char}b", MarkdownV2.render("a${char}b"), "char: $char")
        }
    }

    @Test
    fun emphasisRendersAsUnderscores() {
        assertEquals("_italic_", MarkdownV2.render("*italic*"))
    }

    @Test
    fun strikethroughRendersAsTilde() {
        assertEquals("~gone~", MarkdownV2.render("~~gone~~"))
    }

    @Test
    fun inlineCodeEscapesBackslash() {
        assertEquals("`a\\\\b`", MarkdownV2.render("`a\\b`"))
    }

    @Test
    fun linksKeepSquareBracketSyntax() {
        assertEquals("[label](https://example.com/x)", MarkdownV2.render("[label](https://example.com/x)"))
    }

    @Test
    fun linkUrlClosingParenIsEscaped() {
        assertEquals(
            "[a](https://en.wikipedia.org/wiki/Foo_(bar\\))",
            MarkdownV2.render("[a](https://en.wikipedia.org/wiki/Foo_(bar))"),
        )
    }

    @Test
    fun imagesRenderLikeLinks() {
        assertEquals("[alt](https://example.com/i.png)", MarkdownV2.render("![alt](https://example.com/i.png)"))
    }

    @Test
    fun imageInsideLinkDegradesToAltText() {
        // Telegram links cannot nest: the README badge shape keeps the outer link, the
        // nested image degrades to its alt text
        assertEquals(
            "[badge](https://example.com)",
            MarkdownV2.render("[![badge](https://img.example/b.svg)](https://example.com)"),
        )
    }

    @Test
    fun imageInsideImageDegradesToAltText() {
        assertEquals("[alt](outer)", MarkdownV2.render("[![alt](inner)](outer)"))
    }

    @Test
    fun headingsEscapeHashesAndRenderInline() {
        assertEquals("\\#\\# Title _x_", MarkdownV2.render("## Title *x*"))
    }

    @Test
    fun thematicBreakRendersAsEmDashLine() {
        assertEquals("a\n\n———\n\nb", MarkdownV2.render("a\n\n---\n\nb"))
    }

    @Test
    fun nestedBulletListIsIndented() {
        assertEquals("• a\n\n  • b", MarkdownV2.render("- a\n  - b"))
    }

    @Test
    fun orderedListStartsFromMarkerNumber() {
        assertEquals("3\\. c\n4\\. d", MarkdownV2.render("3. c\n4. d"))
    }

    @Test
    fun fencedCodeLanguageIsSanitized() {
        // CommonMark §4.5: the info string's FIRST word is the language, the rest is
        // metadata — " v1.2<script>" drops whole, and the charset filter keeps the
        // fence from being forged or injected (pre-fix the words glued into the
        // bogus "c++v12script")
        assertEquals(
            "```c++\ncode\n```",
            MarkdownV2.render("```c++ v1.2<script>\ncode\n```"),
        )
    }

    @Test
    fun indentedCodeRendersAsFencedBlock() {
        assertEquals("```\nindented\n```", MarkdownV2.render("    indented"))
    }

    @Test
    fun tableRendersAsAlignedCodeBlock() {
        val content = "| 左 | 中 | 右 |\n| :-- | :-: | --: |\n| a | b | c |"
        assertEquals(
            "```\n| 左  | 中  |  右 |\n| --- | --- | --- |\n| a   |  b  |   c |\n```",
            MarkdownV2.render(content),
        )
    }

    @Test
    fun htmlBlockRendersAsCodeBlock() {
        assertEquals("```\n<div>\nhello\n</div>\n```", MarkdownV2.render("<div>\nhello\n</div>"))
    }

    @Test
    fun htmlCommentBlockIsDropped() {
        assertEquals("", MarkdownV2.render("<!-- note -->"))
        assertEquals("text", MarkdownV2.render("<!-- note -->\n\ntext"))
    }

    @Test
    fun nothingRenderingParagraphKeepsSingleBlockSpacing() {
        // A paragraph whose every child drops out is no-content: its own block separator
        // must not double the blank line between its neighbors (pre-fix render gave
        // "A\n\n\n\nC" where renderChunked's blank skip gave "A\n\nC")
        assertEquals("A\n\nC", MarkdownV2.render("A\n\n![]()\n\nC"))
        assertEquals("A\n\nC", MarkdownV2.render("A\n\n<!-- c -->\n\nC"))
    }

    @Test
    fun whitespaceOnlyParagraphSeparatesNothing() {
        // Hand-built AST only — the parser never forms a paragraph from blank lines: a
        // whitespace-only paragraph is no-content for the full render too, the same blank
        // judgment the truncation and chunking paths make on the rendered shape (a
        // length-based check here would emit the separator and give "A\n\n \n\nC")
        val document = Document()
        document.appendChild(Paragraph().apply { appendChild(Text("A")) })
        document.appendChild(Paragraph().apply { appendChild(Text(" ")) })
        document.appendChild(Paragraph().apply { appendChild(Text("C")) })
        assertEquals("A\n\nC", MarkdownV2.render(document))
        assertEquals(listOf("A\n\nC"), MarkdownV2.renderChunked(document))
        // Under truncation the invisible paragraph costs neither separator nor budget
        // (pre-fix it consumed "\n\n " of the budget and the C-run cut three shorter)
        val long =
            Document().apply {
                appendChild(Paragraph().apply { appendChild(Text("A")) })
                appendChild(Paragraph().apply { appendChild(Text(" ")) })
                appendChild(Paragraph().apply { appendChild(Text("C".repeat(50))) })
            }
        assertEquals("A\n\nCCCCCC…", MarkdownV2.render(long, 10))
    }

    @Test
    fun allBlankItemListSeparatesNothing() {
        // A list whose every item is blank-bodied renders to nothing: the trailing block
        // separator must drop with it (pre-fix it leaked as a lone newline, giving
        // "A\n\n\nC" where renderChunked's blank skip gave "A\n\nC")
        assertEquals("A\n\nC", MarkdownV2.render("A\n\n- \n\nC"))
        assertEquals("A\n\nC", MarkdownV2.render("A\n\n1. \n\nC"))
    }

    @Test
    fun blankSingleBlockNodeMatchesTheDocumentPath() {
        // The single-node entries skip nothing-content the same way the document walk
        // does: render()'s early-fit return sends a blank convert back untouched (no
        // ellipsis from the plain-text fallback), and the chunk side's finish() drops a
        // blank in-progress chunk — whichever way the node arrives, the shapes agree
        val paragraph = Paragraph().apply { appendChild(Text(" ")) }
        assertEquals("", MarkdownV2.render(paragraph, 10))
        assertEquals(emptyList<String>(), MarkdownV2.renderChunked(paragraph))
        val list =
            BulletList().apply {
                appendChild(ListItem().apply { appendChild(Paragraph().apply { appendChild(Text(" ")) }) })
            }
        assertEquals("", MarkdownV2.render(list, 10))
        assertEquals(emptyList<String>(), MarkdownV2.renderChunked(list))
    }

    @Test
    fun htmlInlineTagsMapToMarkdownEntities() {
        val content = "a<i>it</i>b<s>del</s>c<u>u</u>d<code>k</code>e<br>f<span>x</span>"
        assertEquals("a_it_b~del~c__u__d`k`e\nf<span\\>x</span\\>", MarkdownV2.render(content))
    }

    @Test
    fun htmlCodeContentUsesCodeEscaping() {
        // Inside a code entity Telegram interprets only \` and \\: HTML code-family tags must
        // escape their content like Markdown backtick code, not like plain text (pre-fix
        // <code>a_b*c</code> emitted `a\_b\*c`, which renders with stray backslashes)
        assertEquals("a `b_c*d` e", MarkdownV2.render("a <code>b_c*d</code> e"))
        assertEquals("a `b\\`c` e", MarkdownV2.render("a <code>b`c</code> e"))
        assertEquals("a `b\\\\c` e", MarkdownV2.render("a <code>b\\c</code> e"))
        assertEquals("a `b_c` e", MarkdownV2.render("a <kbd>b_c</kbd> e"))
        assertEquals("a `b_c` e", MarkdownV2.render("a <samp>b_c</samp> e"))
        assertEquals("a `b_c` e", MarkdownV2.render("a <tt>b_c</tt> e"))
    }

    @Test
    fun htmlCodeClosingRestoresTextEscaping() {
        assertEquals("a `b_c` d\\*e", MarkdownV2.render("a <code>b_c</code> d*e"))
    }

    @Test
    fun unclosedHtmlCodeCompletesWithCodeEscaping() {
        assertEquals("a `b_c`", MarkdownV2.render("a <code>b_c"))
    }

    @Test
    fun unclosedHtmlCodeInsideEmphasisEndsCodeScope() {
        // The unclosed <code> is completed at the emphasis boundary; Text after it must
        // escape as plain text again (pre-fix the trailing * stayed unescaped)
        assertEquals("_a`b_c`_ d\\*e", MarkdownV2.render("*a<code>b_c* d*e"))
    }

    @Test
    fun nestedHtmlCodeTagsMergeIntoOneEntity() {
        // Nested code-family tags must not emit glued backticks: ``x`` reads as an empty
        // code entity Telegram rejects, and a third level (```x```) re-parses as a pre
        // fence — the nested span renders as part of the outer entity instead (nested
        // code displays exactly as single code)
        assertEquals("a `xy` b", MarkdownV2.render("a <code>x<code>y</code></code> b"))
        assertEquals("a `xy` b", MarkdownV2.render("a <code><code>x</code>y</code> b"))
        assertEquals("a `xy` b", MarkdownV2.render("a <code><kbd>x</kbd>y</code> b"))
        assertEquals("a `xy` b", MarkdownV2.render("a <code><code><code>x</code></code>y</code> b"))
        // Unclosed inner tags complete merged as well
        assertEquals("a `x`", MarkdownV2.render("a <code><code>x"))
    }

    @Test
    fun unclosedNestedCodeTagsCompleteMergedAtEmphasisBoundary() {
        // The emphasis boundary completes the unclosed pair latest-opened first; a merged
        // entry completes with no backtick, so no glued `` appears at the boundary
        // (pre-fix: _a``xy``_)
        assertEquals("_a`xy`_", MarkdownV2.render("*a<code><code>xy*"))
    }

    @Test
    fun adjacentCodeEntitiesDegradeInsteadOfGluing() {
        // A backtick delimiter gluing onto a just-closed entity's backtick is a
        // reserved-character run Telegram cannot parse (`a``b`): the second span — HTML
        // tag or Markdown code span alike — degrades to escaped plain text, content
        // kept, formatting dropped
        assertEquals("a `x`y b", MarkdownV2.render("a <code>x</code><code>y</code> b"))
        assertEquals("a `x`y b", MarkdownV2.render("a `x`<code>y</code> b"))
        assertEquals("a `x`y b", MarkdownV2.render("a <code>x</code>`y` b"))
        // Unclosed glued tag: completion emits no delimiter either
        assertEquals("a `x`y", MarkdownV2.render("a <code>x</code><code>y"))
    }

    @Test
    fun escapedBacktickBeforeCodeTagStillOpensEntity() {
        // The backtick ending the text is escaped (\` — a literal), not a delimiter:
        // the following entity still opens — the glue check must read the escape
        // parity, not the raw last character
        assertEquals("a \\``y`", MarkdownV2.render("a \\`<code>y</code>"))
    }

    @Test
    fun emptyHtmlCodePairVanishes() {
        // A pair with no visible content (empty, or a lone comment) emits no delimiters:
        // its opener and closer would glue into `` — an empty code entity Telegram
        // rejects. Whitespace content is real content and keeps the entity
        assertEquals("a b", MarkdownV2.render("a <code></code>b"))
        assertEquals("a b", MarkdownV2.render("a <kbd></kbd>b"))
        assertEquals("a b", MarkdownV2.render("a <code><!-- c --></code>b"))
        assertEquals("a b", MarkdownV2.render("a <code><code></code></code>b"))
        assertEquals("a ` ` b", MarkdownV2.render("a <code> </code> b"))
    }

    @Test
    fun unclosedEmptyCodeEntityVanishes() {
        // The same trade at the completion points: a dangling tag that emitted nothing
        // rewinds its opener instead of gluing the closer onto it — at output time
        // (trailing newlines are block separators, not content) and at an emphasis
        // boundary alike
        assertEquals("a", MarkdownV2.render("a <kbd>"))
        assertEquals("_f_", MarkdownV2.render("*f*<code>"))
        assertEquals("_a_", MarkdownV2.render("*a<code>*"))
    }

    @Test
    fun unclosedCodeEntityClosesBeforeFencedBlock() {
        // Left open across a block boundary the entity would swallow the fence markers
        // and its closer would glue onto them (a four-backtick run); it completes
        // before the fence instead, ahead of the block separator. An empty one simply
        // vanishes (see unclosedEmptyCodeEntityVanishes)
        assertEquals("a `x`\n\n```c\ny\n```", MarkdownV2.render("a <kbd>x\n\n```c\ny\n```"))
        assertEquals("a\n\n```c\nx\n```", MarkdownV2.render("a<kbd>\n\n```c\nx\n```"))
        assertEquals("a\n\n```\n| h   |\n| --- |\n| c   |\n```", MarkdownV2.render("a<kbd>\n\n| h |\n| - |\n| c |"))
    }

    @Test
    fun unclosedCodeEntityClosesBeforeHtmlBlock() {
        assertEquals("a `x`\n\n```\n<div>\ny\n</div>\n```", MarkdownV2.render("a <kbd>x\n\n<div>\ny\n</div>"))
    }

    @Test
    fun htmlAnchorMapsToLink() {
        assertEquals("[t](https://x.com/a(b\\))", MarkdownV2.render("<a href=\"https://x.com/a(b)\">t</a>"))
    }

    @Test
    fun softLineBreakRendersAsNewline() {
        assertEquals("line1\nline2", MarkdownV2.render("line1\nline2"))
    }

    @Test
    fun blockQuoteIsPrefixed() {
        assertEquals("> quote", MarkdownV2.render("> quote"))
    }

    @Test
    fun nestedBlockQuoteGluesMarkers() {
        // Telegram accepts a nesting run only as glued markers (">>", ">>>"), optionally
        // followed by one space; the spaced stack "> >" reads as unescaped content and
        // the Bot API rejects the whole message (verified against the real API)
        assertEquals(">> deep", MarkdownV2.render("> > deep"))
    }

    @Test
    fun threeLevelBlockQuoteGluesThreeMarkers() {
        assertEquals(">>> triple", MarkdownV2.render(">>> triple"))
    }

    @Test
    fun quoteSeparatorStaysBareBeforeANestedQuote() {
        assertEquals("> a\n>\n>> b", MarkdownV2.render("> a\n>\n> > b"))
    }

    @Test
    fun quoteMarkerNeverGluesOntoCodeContentStartingWithGreaterThan() {
        // A fence line starting with '>' is content inside the pre entity: the marker
        // keeps its space ("> >xml") — gluing would turn the content's '>' into a quote
        // marker and change what Telegram displays
        assertEquals("> ```\n> >xml\n> ```", MarkdownV2.render("> ```\n> >xml\n> ```"))
    }

    @Test
    fun nestedQuoteAroundAFenceGluesOnlyTheMarkers() {
        assertEquals(">> ```\n>> >xml\n>> ```", MarkdownV2.render("> > ```\n> > >xml\n> > ```"))
    }

    @Test
    fun blockQuoteKeepsPrefixOnBlankLines() {
        assertEquals("> line1\n>\n> line2", MarkdownV2.render("> line1\n>\n> line2"))
    }

    @Test
    fun emptyContentRendersEmpty() {
        assertEquals("", MarkdownV2.render(""))
        assertEquals("", MarkdownV2.render("   \n\n"))
    }

    @Test
    fun hardLineBreakRendersAsNewline() {
        assertEquals("a\nb", MarkdownV2.render("a  \nb"))
    }

    @Test
    fun tableCellKeepsCodeText() {
        val content = "| a |\n| --- |\n| `x` |"
        assertEquals("```\n| a   |\n| --- |\n| x   |\n```", MarkdownV2.render(content))
    }

    @Test
    fun unmatchedClosingHtmlTagRendersAsLiteral() {
        // An orphan closing tag escapes literally — never emit unpaired * / _ / ` entity markers
        assertEquals("x</b\\>y", MarkdownV2.render("x</b>y"))
        assertEquals("x</i\\>y", MarkdownV2.render("x</i>y"))
        assertEquals("x</code\\>y", MarkdownV2.render("x</code>y"))
    }

    @Test
    fun unclosedHtmlEmphasisInsideEmphasisClosesAtBoundary() {
        // Unclosed <b> inside Markdown emphasis: completed LIFO at the emphasis boundary,
        // output stays properly nested — stack misalignment must not produce an orphan _
        assertEquals("_a*b*_", MarkdownV2.render("*a<b>b*"))
        assertEquals("_it *bold</b tail*_ extra", MarkdownV2.render("*it <b>bold</b tail* extra"))
    }

    @Test
    fun selfClosingHtmlTagRendersAsLiteral() {
        assertEquals("x<b/\\>y", MarkdownV2.render("x<b/>y"))
    }

    @Test
    fun emptyLinkUrlDegradesToText() {
        // Telegram rejects link entities with an empty URL
        assertEquals("text", MarkdownV2.render("[text]()"))
        assertEquals("a*b*c", MarkdownV2.render("[a**b**c]()"))
    }

    @Test
    fun emptyImageUrlDegradesToAlt() {
        assertEquals("alt", MarkdownV2.render("![alt]()"))
    }

    @Test
    fun nestedAnchorInnerIsRenderedAsLiteral() {
        // Telegram links cannot nest: the anchor nested in emphasis inside the Markdown
        // link's label escapes literally (both its tags), the outer link stays the only
        // link entity — distinct from the emphasis-free shapes covered by the sibling
        // anchor-in-link tests
        assertEquals(
            """[_<a href\="i"\>b</a\>_](u)""",
            MarkdownV2.render("[*<a href=\"i\">b</a>*](u)"),
        )
    }

    @Test
    fun unclosedAnchorInsideLinkTextEscapesLiterally() {
        // The anchor must not become a second link entity inside the Markdown link's label
        assertEquals(
            """[<a href\="u1"\>x](u2)""",
            MarkdownV2.render("[<a href=\"u1\">x](u2)"),
        )
    }

    @Test
    fun closedAnchorInsideLinkTextEscapesLiterally() {
        // '<' and '/' are not MarkdownV2 special characters — only '=' and '>' escape
        assertEquals(
            """[<a href\="u1"\>x</a\>](u2)""",
            MarkdownV2.render("[<a href=\"u1\">x</a>](u2)"),
        )
    }

    @Test
    fun imageInsideAnchorDegradesToAltText() {
        assertEquals("[alt](u)", MarkdownV2.render("<a href=\"u\">![alt](i)</a>"))
    }

    @Test
    fun deepNestedQuoteDoesNotOverflow() {
        val content = ">".repeat(1500) + " " + "x".repeat(5000)
        val result = MarkdownV2.render(content, maxMessageLength)
        assertTrue(result.length <= maxMessageLength)
        assertTrue(result.endsWith("…"))
    }

    @Test
    fun deepNestedListDoesNotOverflow() {
        val content = (0 until 500).joinToString("\n") { "  ".repeat(it) + "- item" }
        val result = MarkdownV2.render(content, maxMessageLength)
        assertTrue(result.length <= maxMessageLength)
        assertTrue(result.endsWith("…"))
    }

    @Test
    fun deepInlineEmphasisDoesNotOverflow() {
        val content = "*".repeat(2000) + "x" + "*".repeat(2000)
        val result = MarkdownV2.render(content, maxMessageLength)
        assertTrue(result.length <= maxMessageLength)
        assertEquals(1, result.count { it == 'x' }, "the single text char was lost or duplicated")
    }

    @Test
    fun tableLongCellTruncatesButKeepsHeader() {
        val longCell = "w".repeat(5000)
        val result = MarkdownV2.render("| a | b |\n| --- | --- |\n| $longCell | x |")
        assertTrue(result.length <= maxMessageLength)
        assertTrue(result.startsWith("```"), "table did not degrade to a code block: ${result.take(20)}")
        assertTrue(result.contains("| a"), "header row was lost: ${result.take(60)}")
        assertEquals(0, Regex("```").findAll(result).count() % 2)
    }

    @Test
    fun htmlAnchorWithoutHrefRendersTextOnly() {
        assertEquals("t", MarkdownV2.render("<a>t</a>"))
    }

    @Test
    fun htmlAnchorUppercaseHrefAttrIsRecognized() {
        assertEquals("[x](u)", MarkdownV2.render("<A HREF=\"u\">x</A>"))
    }

    @Test
    fun htmlAnchorMixedCaseHrefAttrIsRecognized() {
        assertEquals("[x](u)", MarkdownV2.render("<a HrEf='u'>x</a>"))
    }

    @Test
    fun htmlAnchorUnquotedHrefValueIsRecognized() {
        assertEquals("[x](https://e.com/a)", MarkdownV2.render("<a href=https://e.com/a>x</a>"))
    }

    @Test
    fun quotedGreaterThanSignInHrefValueStaysInTheUrl() {
        // Per CommonMark/HTML5 a quoted attribute value may contain '>'; the tag scan must
        // not close on it (pre-fix the whole anchor degraded to literal escaped text)
        assertEquals("[t](a>b)", MarkdownV2.render("<a href=\"a>b\">t</a>"))
        assertEquals("[t](a>b)", MarkdownV2.render("<a href='a>b'>t</a>"))
    }

    @Test
    fun quotedGreaterThanSignInNonHrefAttributeStillParses() {
        // The '>' lives inside a quoted value: the tag still opens, and a '/' inside a
        // quoted value still does not read as self-closing
        assertEquals("*t*", MarkdownV2.render("<b data-x=\"a>b\">t</b>"))
        assertEquals("_t_", MarkdownV2.render("<i title=\"a/\">t</i>"))
    }

    @Test
    fun htmlAnchorDataHrefAttrDoesNotShadowHref() {
        // The href= inside data-href= must not be mistaken for the real attribute
        assertEquals("[x](real)", MarkdownV2.render("<a data-href=\"fake\" href=\"real\">x</a>"))
    }

    @Test
    fun hrefInsideQuotedAttributeValueIsNotMistakenForHrefViaAst() {
        // href= inside another attribute's quoted value must not be mistaken for the real
        // attribute (pre-fix rendered [t](fake)); a tag without a usable href degrades to text
        val paragraph = Paragraph()
        paragraph.appendChild(HtmlInline("<a title=\"href=fake\" data-x=\"1\">"))
        paragraph.appendChild(Text("t"))
        paragraph.appendChild(HtmlInline("</a>"))
        assertEquals("t", MarkdownV2.render(paragraph))
    }

    @Test
    fun hrefAfterAttributeWithValueContainingHrefViaAst() {
        // The quoted value is skipped as a whole, so the real href after it is still found
        val paragraph = Paragraph()
        paragraph.appendChild(HtmlInline("<a title='see href=ignored page' href=\"real\">"))
        paragraph.appendChild(Text("t"))
        paragraph.appendChild(HtmlInline("</a>"))
        assertEquals("[t](real)", MarkdownV2.render(paragraph))
    }

    @Test
    fun htmlAnchorHrefNamedEntitiesAreDecoded() {
        assertEquals("[x](a&b)", MarkdownV2.render("<a href=\"a&amp;b\">x</a>"))
        assertEquals("[x](a<b)", MarkdownV2.render("<a href=\"a&lt;b\">x</a>"))
        assertEquals("[x](a>b)", MarkdownV2.render("<a href=\"a&gt;b\">x</a>"))
        assertEquals("[x](a\"b)", MarkdownV2.render("<a href=\"a&quot;b\">x</a>"))
        assertEquals("[x](a'b)", MarkdownV2.render("<a href=\"a&apos;b\">x</a>"))
    }

    @Test
    fun htmlAnchorHrefCharRefsAreDecoded() {
        assertEquals("[x](a&b)", MarkdownV2.render("<a href=\"a&#38;b\">x</a>"))
        assertEquals("[x](a&b)", MarkdownV2.render("<a href=\"a&#x26;b\">x</a>"))
        assertEquals("[x](a&b)", MarkdownV2.render("<a href=\"a&#X26;b\">x</a>"))
        assertEquals("[x](\uD83D\uDE00)", MarkdownV2.render("<a href=\"&#x1F600;\">x</a>"))
    }

    @Test
    fun htmlAnchorHrefMalformedEntitiesStayLiteral() {
        assertEquals("[x](a&b)", MarkdownV2.render("<a href=\"a&b\">x</a>")) // no semicolon
        assertEquals("[x](a&nope;b)", MarkdownV2.render("<a href=\"a&nope;b\">x</a>")) // unknown name
        assertEquals("[x](&;)", MarkdownV2.render("<a href=\"&;\">x</a>")) // empty body
        assertEquals("[x](a&toolongname;)", MarkdownV2.render("<a href=\"a&toolongname;\">x</a>")) // beyond the entity scan window
        assertEquals("[x](&#;)", MarkdownV2.render("<a href=\"&#;\">x</a>")) // empty reference
        assertEquals("[x](&#xZ;)", MarkdownV2.render("<a href=\"&#xZ;\">x</a>")) // bad hex digits
        assertEquals("[x](&#1114112;)", MarkdownV2.render("<a href=\"&#1114112;\">x</a>")) // beyond Unicode
        assertEquals("[x](&#xD800;)", MarkdownV2.render("<a href=\"&#xD800;\">x</a>")) // surrogate half
        assertEquals("[x](&#0;)", MarkdownV2.render("<a href=\"&#0;\">x</a>")) // NUL — invalid message text
        assertEquals("[x](&#x0;)", MarkdownV2.render("<a href=\"&#x0;\">x</a>")) // hex NUL
    }

    @Test
    fun tableEmojiCellCountsAsWide() {
        assertEquals(
            "```\n| 😀  |\n| --- |\n| a   |\n```",
            MarkdownV2.render("| 😀 |\n| --- |\n| a |"),
        )
    }

    @Test
    fun footnotesRenderAsVisibleText() {
        // The promoted footnotes extension keeps the reference and the definition label
        // visible — exactly the shape the unextended parse shows as literal text, where
        // the old unknown-node traversal dropped the reference entirely
        val parser =
            Parser
                .builder()
                .extensions(MarkdownV2.defaultExtensions + FootnotesExtension.create())
                .build()
        val content = "Text[^1]\n\n[^1]: The note"
        val result = MarkdownV2.render(content, parser = parser)
        assertEquals("Text\\[^1\\]\n\n\\[^1\\]: The note", result)
    }

    @Test
    fun unknownCustomNodesTraverseAsPlainContent() {
        // A third-party extension's nodes still traverse as plain content (footnotes was
        // this test's vehicle before its promotion)
        class UnknownInline : org.commonmark.node.CustomNode()

        class UnknownBlock : org.commonmark.node.CustomBlock()

        val document =
            org.commonmark.node.Document().apply {
                appendChild(
                    org.commonmark.node.Paragraph().apply {
                        appendChild(org.commonmark.node.Text("a"))
                        appendChild(UnknownInline().apply { appendChild(org.commonmark.node.Text("*b*")) })
                        appendChild(org.commonmark.node.Text("c"))
                    },
                )
                appendChild(UnknownBlock().apply { appendChild(org.commonmark.node.Text("tail")) })
            }
        assertEquals("a\\*b\\*c\n\ntail", MarkdownV2.render(document))
    }

    @Test
    fun renderNodeOverloadPassesOptionsThrough() {
        val document = MarkdownV2.defaultParser.parse("| a very long cell |\n| --- |\n| b |")!!
        val capped = MarkdownV2.render(document, options = RenderOptions(maxCellWidth = 5))
        assertTrue(capped.contains("a ve…"), "maxCellWidth was not applied: $capped")
    }

    @Test
    fun rendersPreParsedDocument() {
        val document = MarkdownV2.defaultParser.parse("# Title\n\nBody *text*") ?: error("parser returned null")
        assertEquals(MarkdownV2.render("# Title\n\nBody *text*"), MarkdownV2.render(document))
        assertEquals("\\# Title\n\nBody _text_", MarkdownV2.render(document))
        val heading = document.firstChild ?: error("no heading")
        assertEquals("\\# Title", MarkdownV2.render(heading))
    }

    @Test
    fun htmlBlockCommentsAreDroppedViaAst() {
        val block = HtmlBlock()
        block.literal = "<!-- hidden -->"
        assertEquals("", MarkdownV2.render(block))
    }

    @Test
    fun emptyTableBlockRendersNothingViaAst() {
        assertEquals("", MarkdownV2.render(TableBlock()))
    }

    @Test
    fun tableCellLineBreaksCollapseToSpacesViaAst() {
        val cell = TableCell()
        cell.appendChild(Text("a"))
        cell.appendChild(SoftLineBreak())
        cell.appendChild(HardLineBreak())
        cell.appendChild(Text("b"))
        val row = TableRow()
        row.appendChild(cell)
        val head = TableHead()
        head.appendChild(row)
        val table = TableBlock()
        table.appendChild(head)
        assertEquals("```\n| a  b |\n| ---- |\n```", MarkdownV2.render(table))
    }

    @Test
    fun escapePublicApiEscapesAllNineteenSpecialChars() {
        for (char in "_*[]()~`>#+-=|{}.!\\") {
            assertEquals("a\\${char}b", MarkdownV2.escape("a${char}b"), "char: $char")
        }
        assertEquals("", MarkdownV2.escape(""))
        assertEquals("😀中文", MarkdownV2.escape("😀中文"), "emoji and CJK must not be escaped")
    }

    @Test
    fun headingLevelSixEscapesAllHashes() {
        assertEquals("\\#\\#\\#\\#\\#\\# deep", MarkdownV2.render("###### deep"))
    }

    @Test
    fun headingKeepsInlineEntities() {
        assertEquals("\\# `c` [_e_](u)", MarkdownV2.render("# `c` [*e*](u)"))
    }

    @Test
    fun bulletListInsideBlockQuote() {
        assertEquals("> • a\n> • b", MarkdownV2.render("> - a\n> - b"))
    }

    @Test
    fun blockQuoteInsideListItem() {
        // The Bot API accepts an unescaped '>' only at a line start: behind a list marker
        // ("• >") or a continuation indent ("  >") it rejects the whole message with
        // "Character '>' is reserved". A quote inside a list item therefore degrades to
        // its children's content — the item survives, the quote formatting does not
        assertEquals("• q", MarkdownV2.render("- > q"))
    }

    @Test
    fun orderedListWithNestedBullet() {
        // The continuation indent matches the marker's display width: "1\. " renders
        // three columns wide, so the nested bullet indents three spaces
        assertEquals("1\\. a\n\n   • b", MarkdownV2.render("1. a\n   - b"))
    }

    @Test
    fun orderedListLargeStartNumber() {
        assertEquals("1000000\\. x", MarkdownV2.render("1000000. x"))
    }

    @Test
    fun codeBlockInsideListItem() {
        assertEquals("• a\n\n  ```\n  c\n  ```", MarkdownV2.render("- a\n\n  ```\n  c\n  ```"))
    }

    @Test
    fun linkWithFormattedLabelKeepsEntities() {
        assertEquals("[_b_](u)", MarkdownV2.render("[*b*](u)"))
    }

    @Test
    fun imageWithFormattedAltKeepsEntities() {
        assertEquals("[_b_](u)", MarkdownV2.render("![*b*](u)"))
    }

    @Test
    fun formattedImageInsideLinkKeepsAltEntities() {
        assertEquals("[_b_](t)", MarkdownV2.render("[![*b*](i)](t)"))
    }

    @Test
    fun emptyLinkTextDegradesToBareUrl() {
        // Telegram rejects link entities with empty text — keep the destination visible
        assertEquals("u", MarkdownV2.render("[](u)"))
        assertEquals("https://example\\.com", MarkdownV2.render("[](https://example.com)"))
        assertEquals("u", MarkdownV2.render("![](u)"))
    }

    @Test
    fun whitespaceOnlyLabelDegradesToBareUrl() {
        // A whitespace-only label renders no visible text, so it degrades like an empty
        // one — on every path (pre-fix the closed paths emitted "[ ](u)"-shaped entities
        // while the output-time completion of unclosed anchors already treated them as
        // empty)
        assertEquals("u", MarkdownV2.render("[ ](u)"))
        assertEquals("u", MarkdownV2.render("![ ](u)"))

        // Leading text keeps the anchor inline — a bare tag line parses as an HTML block
        assertEquals("xu", MarkdownV2.render("x<a href=\"u\"> </a>"))
    }

    @Test
    fun unclosedHtmlEmphasisInsideLinkLabelClosesBeforeLink() {
        // Left open past ](url) the emphasis would cross the link entity into invalid
        // output, and htmlCodeDepth would leak code-escaping onto the text after the link
        assertEquals("[*x*](u)", MarkdownV2.render("[<b>x](u)"))
        assertEquals("[`x`](u) tail\\_more", MarkdownV2.render("[<code>x](u) tail_more"))
    }

    @Test
    fun unclosedAnchorInsideLinkLabelDoesNotSuppressLaterLinks() {
        // The nested-literal mark left by the unclosed inner anchor used to degrade
        // every following link in the document to plain text
        assertEquals("[x <a\\>y](u) and [z](t)", MarkdownV2.render("[x <a>y](u) and [z](t)"))
    }

    @Test
    fun emptyAnchorLabelDegradesToBareUrl() {
        // The HTML-anchor counterpart of emptyLinkTextDegradesToBareUrl, closed and
        // unclosed alike: the label rewinds, the destination survives as escaped text.
        // Leading text keeps the tags inline — a bare tag line parses as an HTML block
        assertEquals("u", MarkdownV2.render("<a href=\"u\"></a>"))
        assertEquals("xu", MarkdownV2.render("x<a href=\"u\">"))
    }

    @Test
    fun markdownCodeInsideHtmlCodeEntityEscapesBackticks() {
        // Raw backticks here would pair with the entity's own delimiters and garble the
        // code span boundaries
        assertEquals("`a \\`b\\` c`", MarkdownV2.render("<kbd>a `b` c</kbd>"))
    }

    @Test
    fun unclosedHtmlCodeEntityKeepsTrailingWhitespace() {
        // The comment tag renders to nothing, so the code entity's content runs to the
        // paragraph tail — "x " with its trailing space. Output-time completion used to
        // trimEnd before the closer and eat that space as block-separator junk. Spaces
        // and tabs are the entity's literal content; only trailing newlines (the
        // paragraph's block separator) are cleared — unclosedHtmlCodeCompletesWithCodeEscaping
        // pins the newline half of that rule
        assertEquals("`x `", MarkdownV2.render("<code>x <!-- c -->"))
    }

    @Test
    fun nullDestinationLinkRendersChildrenViaAst() {
        val link = Link(destination = null, title = null)
        link.appendChild(Text("t"))
        val paragraph = Paragraph()
        paragraph.appendChild(link)
        assertEquals("t", MarkdownV2.render(paragraph))
    }

    @Test
    fun linkUrlBackslashIsEscapedViaAst() {
        val link = Link(destination = "https://x.com/a\\b", title = null)
        link.appendChild(Text("a"))
        val paragraph = Paragraph()
        paragraph.appendChild(link)
        assertEquals("[a](https://x.com/a\\\\b)", MarkdownV2.render(paragraph))
    }

    @Test
    fun unclosedHtmlBoldIsCompletedAtParagraphEnd() {
        assertEquals("a*b*", MarkdownV2.render("a<b>b"))
    }

    @Test
    fun unclosedNestedHtmlEmphasisCompletesInOrder() {
        assertEquals("*_x_*", MarkdownV2.render("<b><i>x"))
    }

    @Test
    fun unclosedHtmlInsideEmphasisClosesNestedFirst() {
        // Same-kind markers can overlap (_ inside _); completion locates by stack depth, not by marker value.
        // The markdown bold's own `<b>` tag is same-type now and degrades to a silent
        // entry — one bold over the region, the display the HTML/entities twins ship
        // (`<b><i>x</i></b>`); pre-fix the two open markers re-paired and un-formatted
        // the middle
        assertEquals("_*x*_", MarkdownV2.render("*<b><i>x*"))
    }

    @Test
    fun interleavedClosedHtmlAfterEmphasisIsLiteral() {
        assertEquals("_a*b*_ c</b\\>y", MarkdownV2.render("*a<b>b* c</b>y"))
    }

    @Test
    fun closingTagNotMatchingStackTopIsLiteral() {
        assertEquals("_x</b\\>y_", MarkdownV2.render("<i>x</b>y</i>"))
    }

    @Test
    fun htmlCloserMatchingMarkdownEmphasisMarkerStaysLiteral() {
        // Pre-fix the HTML closer matched the marker the Markdown emphasis visit itself
        // had pushed, stole it off the stack, and the visit's own removeLast() threw
        // NoSuchElementException ("ArrayDeque is empty") on `_x</i>_`-shaped input
        assertEquals("_x</i\\>_", MarkdownV2.render("_x</i>_"))
        assertEquals("*x</b\\>*", MarkdownV2.render("**x</b>**"))
        assertEquals("~x</s\\>~", MarkdownV2.render("~~x</s>~~"))
    }

    @Test
    fun anchorOpenedInsideEmphasisClosesAtEmphasisBoundary() {
        // Pre-fix the anchor completed at output time and its ](url) crossed the
        // emphasis closer into the label (`_[x_](u)`-shaped) — an entity nesting Telegram
        // rejects; now it closes inside the emphasis, properly nested

        assertEquals("_[x](u)_", MarkdownV2.render("*<a href=\"u\">x*"))
        assertEquals("_u_", MarkdownV2.render("*<a href=\"u\">*"))
    }

    @Test
    fun unclosedAnchorAndEmphasisCompleteInnermostFirst() {
        // Interleaved unclosed entities complete by opening order at output time: the
        // anchor opened after the bold closes first, and vice versa — pre-fix output()
        // always emitted emphasis closers before link closers, crossing `<b><a href>`-shaped
        // stacks into `*[x*](u)`

        assertEquals("*[x](u)*", MarkdownV2.render("<b><a href=\"u\">x"))
        assertEquals("[*x*](u)", MarkdownV2.render("<a href=\"u\"><b>x"))
    }

    @Test
    fun closingTagCrossingStillOpenAnchorGoesLiteral() {
        // </b> and </a> match only the innermost open entity: a closer crossing a
        // still-open anchor (or an anchor closer crossing a still-open tag) used to pop
        // across stacks and emit crossed entities like `[*x](u)*`; now the tag renders
        // literally and the crossed entity completes later, innermost first

        assertEquals("[*x</a\\>*](u)", MarkdownV2.render("<a href=\"u\"><b>x</a>"))
        assertEquals("*[x</b\\>](u)*", MarkdownV2.render("<b><a href=\"u\">x</b>"))
    }

    @Test
    fun uppercaseHtmlTagsMapToEntities() {
        assertEquals("a*b*c", MarkdownV2.render("a<B>b</B>c"))
    }

    @Test
    fun htmlTagWithAttributesMapsToEntity() {
        assertEquals("*t*", MarkdownV2.render("<b class=\"x\">t</b>"))
    }

    @Test
    fun unclosedHtmlAnchorIsCompleted() {
        assertEquals("a [b](u)", MarkdownV2.render("a <a href=\"u\">b"))
    }

    @Test
    fun singleQuotedHrefMapsToLink() {
        assertEquals("[t](u)", MarkdownV2.render("<a href='u'>t</a>"))
    }

    @Test
    fun emptyHrefRendersTextOnly() {
        assertEquals("t", MarkdownV2.render("<a href=\"\">t</a>"))
    }

    @Test
    fun extraClosingAnchorIsLiteral() {
        assertEquals("[x](o)</a\\>", MarkdownV2.render("<a href=\"o\">x</a></a>"))
    }

    @Test
    fun anchorWithoutHrefInsideAnchorStaysLiteral() {
        assertEquals("[x<a\\>y</a\\>z](o)", MarkdownV2.render("<a href=\"o\">x<a>y</a>z</a>"))
    }

    @Test
    fun htmlBlockDeclarationsAreDroppedViaAst() {
        for (literal in listOf("<!DOCTYPE html>", "<?xml version=\"1.0\"?>")) {
            val block = HtmlBlock()
            block.literal = literal
            assertEquals("", MarkdownV2.render(block), "literal: $literal")
        }
        val empty = HtmlBlock()
        empty.literal = ""
        assertEquals("", MarkdownV2.render(empty))
    }

    @Test
    fun htmlInlineDeclarationsAreDroppedViaAst() {
        for (literal in listOf("<?php echo 1; ?>", "<!x>")) {
            val paragraph = Paragraph()
            paragraph.appendChild(HtmlInline(literal))
            assertEquals("", MarkdownV2.render(paragraph), "literal: $literal")
        }
    }

    @Test
    fun malformedHtmlInlineIsEscapedViaAst() {
        // The unclosed quote makes no well-formed tag: the literal escapes
        val paragraph = Paragraph()
        paragraph.appendChild(HtmlInline("<a href=\"x>"))
        assertEquals("<a href\\=\"x\\>", MarkdownV2.render(paragraph))
    }

    @Test
    fun quotedGreaterThanTagWellFormedEmptyLabelDegradesToUrlViaAst() {
        // Per CommonMark the quoted '>' keeps the tag well-formed, so the anchor path
        // runs; an anchor whose label renders to nothing degrades to the bare escaped
        // URL (pre-fix the tag regex rejected the quoted '>' and escaped the whole tag)
        val paragraph = Paragraph()
        paragraph.appendChild(HtmlInline("<a href=\"x>y\">"))
        assertEquals("x\\>y", MarkdownV2.render(paragraph))
    }

    @Test
    fun fencedLanguageIsCappedAt32Chars() {
        val lang = "a".repeat(40)
        assertEquals("```${lang.take(32)}\ncode\n```", MarkdownV2.render("```$lang\ncode\n```"))
    }

    @Test
    fun fencedCodeEscapesBackticks() {
        assertEquals("```\na\\`b\n```", MarkdownV2.render("```\na`b\n```"))
    }

    @Test
    fun emptyFencedCodeBlockRendersClosed() {
        // Pins current behavior, knowingly: the empty pre entity is syntactically valid
        // MarkdownV2, but like every empty entity it is a Telegram-rejection candidate —
        // a known limitation left unchanged here
        assertEquals("```\n\n```", MarkdownV2.render("```\n```"))
    }

    @Test
    fun fencedCodeBlockWithNullLiteralsViaAst() {
        // Same empty-entity trade-off as emptyFencedCodeBlockRendersClosed
        assertEquals("```\n\n```", MarkdownV2.render(FencedCodeBlock()))
    }

    @Test
    fun tableRaggedRowsArePadded() {
        assertEquals(
            "```\n| a   | b   |\n| --- | --- |\n| x   |     |\n```",
            MarkdownV2.render("| a | b |\n| --- | --- |\n| x |"),
        )
        // Cells beyond the header's column count are dropped at GFM parse time; the table stays one column
        assertEquals(
            "```\n| a   |\n| --- |\n| x   |\n```",
            MarkdownV2.render("| a |\n| --- |\n| x | y |"),
        )
    }

    @Test
    fun tableKoreanCellCountsAsWide() {
        assertEquals(
            "```\n| 한  |\n| --- |\n| a   |\n```",
            MarkdownV2.render("| 한 |\n| --- |\n| a |"),
        )
    }

    @Test
    fun tableCellAtExactWidthLimitIsNotTruncated() {
        val sixteen = "字".repeat(16) // 32 display width — exactly at the limit, not truncated
        val result = MarkdownV2.render("| $sixteen |\n| --- |\n| a |")
        assertTrue(result.contains(sixteen), "cell at the limit must stay intact: $result")
    }

    @Test
    fun tableCellBeyondWidthLimitIsTruncatedWithEllipsis() {
        val seventeen = "字".repeat(17)
        val result = MarkdownV2.render("| $seventeen |\n| --- |\n| a |")
        assertTrue(result.contains("字".repeat(15) + "…"), "cell not truncated: $result")
        assertFalse(result.contains(seventeen))
    }

    @Test
    fun tableBodyOnlyRendersFirstRowAsHeaderViaAst() {
        val cell1 = TableCell()
        cell1.appendChild(Text("a"))
        val cell2 = TableCell()
        cell2.appendChild(Text("b"))
        val row = TableRow()
        row.appendChild(cell1)
        row.appendChild(cell2)
        val body = TableBody()
        body.appendChild(row)
        val table = TableBlock()
        table.appendChild(body)
        assertEquals("```\n| a   | b   |\n| --- | --- |\n```", MarkdownV2.render(table))
    }

    @Test
    fun emptyDocumentRendersEmptyViaAst() {
        assertEquals("", MarkdownV2.render(Document()))
    }

    @Test
    fun tagScanLinearOnHugeUnclosedTag() {
        // The manual tag scan walks the string once with no engine recursion; a lazy regex
        // loop would overflow the stack at this scale, a backtracking one would hang
        val inline = HtmlInline("<b " + "x".repeat(100_000))
        val paragraph = Paragraph()
        paragraph.appendChild(inline)
        val result = MarkdownV2.render(paragraph, 200_000)
        assertTrue(result.length > 100_000, "literal text should pass through: ${result.length}")
        assertTrue(
            removeEscapes(result).startsWith("<b " + "x".repeat(100_000)),
            "the unmatched tag must pass through as literal text",
        )
    }

    @Test
    fun tagScanLinearOnAlternatingSlashesInAttributes() {
        // Slashes interleave with attribute characters up to the closing '>'; the scan
        // stays a single pass and the trailing 'x' keeps the tag open (not self-closing)
        val paragraph = Paragraph()
        paragraph.appendChild(HtmlInline("<b " + "/x".repeat(50_000) + ">"))
        paragraph.appendChild(Text("y"))
        // Content after the tag keeps the bold entity non-empty — no pinning of the empty
        // `**` entity, which Telegram would reject
        assertEquals("*y*", MarkdownV2.render(paragraph))
    }

    @Test
    fun tagScanLinearOnHugeHrefValue() {
        // The href attribute scan walks the value once with a single stopping point: 100k-scale values extract linearly
        val paragraph = Paragraph()
        paragraph.appendChild(HtmlInline("<a href=\"" + "x".repeat(100_000) + "\">"))
        paragraph.appendChild(Text("t"))
        paragraph.appendChild(HtmlInline("</a>"))
        val result = MarkdownV2.render(paragraph, 200_000)
        assertEquals("[t](", result.take(4))
        assertTrue(result.endsWith(")"))
        assertEquals(100_005, result.length)
    }

    @Test
    fun tagScanLinearOnHugeWhitespaceAroundEquals() {
        // Whitespace between name, = and value is skipped in one linear pass: 50k-scale gaps match linearly
        val paragraph = Paragraph()
        paragraph.appendChild(HtmlInline("<a href" + " ".repeat(50_000) + "=\"u\">"))
        paragraph.appendChild(Text("t"))
        paragraph.appendChild(HtmlInline("</a>"))
        assertEquals("[t](u)", MarkdownV2.render(paragraph, 200_000))
    }

    @Test
    fun htmlEmphasisTagAliasesMapToEntities() {
        val content =
            "a<strong>s</strong>b<em>e</em>c<del>d</del>e<strike>k</strike>f<ins>u</ins>" +
                "g<kbd>k</kbd>h<samp>s</samp>i<tt>t</tt>j"
        assertEquals("a*s*b_e_c~d~e~k~f__u__g`k`h`s`i`t`j", MarkdownV2.render(content))
    }

    @Test
    fun anchorSelfClosingIsLiteral() {
        assertEquals("<a href\\=\"u\"/\\>x", MarkdownV2.render("<a href=\"u\"/>x"))
    }

    @Test
    fun anchorUnquotedHrefTrailingSlashIsNotSelfClosing() {
        // HTML5: an unquoted attribute value ends only at whitespace or >, so the slash
        // belongs to the URL — the anchor links, and the URL keeps its trailing slash
        assertEquals("[x](http://e.com/)", MarkdownV2.render("<a href=http://e.com/>x</a>"))
    }

    @Test
    fun fencedLanguageKeepsHyphen() {
        assertEquals("```my-lang\nc\n```", MarkdownV2.render("```my-lang\nc\n```"))
    }

    @Test
    fun fencedLanguageKeepsHash() {
        // c#/f# are high-frequency fence tags; '#' is literal inside the pre entity
        assertEquals("```c#\nc\n```", MarkdownV2.render("```c#\nc\n```"))
        assertEquals("```f#\nc\n```", MarkdownV2.render("```f#\nc\n```"))
    }

    @Test
    fun deepAstEmphasisFlattens() {
        // The parser pairs consecutive underscores into StrongEmphasis; deep Emphasis chains can only be built via the AST
        var node: Node = Text("x")
        repeat(150) { node = Emphasis("_").apply { appendChild(node) } }
        val paragraph = Paragraph()
        paragraph.appendChild(node)
        val result = MarkdownV2.render(paragraph)
        assertTrue(result.length <= maxMessageLength)
        assertTrue(result.contains("x"))
    }

    @Test
    fun deepAstStrikethroughFlattens() {
        var node: Node = Text("x")
        repeat(150) { node = Strikethrough("~~").apply { appendChild(node) } }
        val paragraph = Paragraph()
        paragraph.appendChild(node)
        val result = MarkdownV2.render(paragraph)
        assertTrue(result.length <= maxMessageLength)
        assertTrue(result.contains("x"))
    }

    // ---------- glue/depth-cap flattening escapes ----------

    // Both degradation paths flatten to plain text; pre-fix the literals landed raw in
    // the MarkdownV2 output, so any special character shipped unescaped and Telegram
    // rejected the whole message

    @Test
    fun glueDegradedEmphasisEscapesSpecialCharacters() {
        assertEquals("_a_b\\.c", MarkdownV2.render("<i>a</i>*b.c*"))
        assertEquals("_a_b\\>c", MarkdownV2.render("<i>a</i>*b>c*"))
        assertEquals("text _a_b \\(c\\) \\- d\\! more", MarkdownV2.render("text <i>a</i>*b (c) - d!* more"))
        assertTelegramParseable(MarkdownV2.render("<i>a</i>*b <x> c*"), "glueEscape")
    }

    @Test
    fun depthCappedEmphasisFlattenEscapesSpecialCharacters() {
        var node: Node = Text("a.b")
        repeat(150) { node = Emphasis("_").apply { appendChild(node) } }
        val paragraph = Paragraph()
        paragraph.appendChild(node)
        val result = MarkdownV2.render(paragraph)
        assertTrue(result.contains("a\\.b"), "raw dot leaked: $result")
        assertTelegramParseable(result, "depthCapEmphasisEscape")
    }

    @Test
    fun depthCappedStrikethroughFlattenEscapesSpecialCharacters() {
        var node: Node = Text("a.b")
        repeat(150) { node = Strikethrough("~~").apply { appendChild(node) } }
        val paragraph = Paragraph()
        paragraph.appendChild(node)
        val result = MarkdownV2.render(paragraph)
        assertTrue(result.contains("a\\.b"), "raw dot leaked: $result")
        assertTelegramParseable(result, "depthCapStrikeEscape")
    }

    @Test
    fun depthCappedListFlattenEscapesSpecialCharacters() {
        // The innermost items flatten through renderChild — the escaped twin of the
        // HTML side's depthCapListFlattenEscapesHtml sweep
        val content =
            (0 until 106).joinToString("\n") { "  ".repeat(it) + "- L$it" } +
                "\n" + "  ".repeat(106) + "- text.d\n"
        val result = MarkdownV2.render(content)
        assertTrue(result.contains("text\\.d"), "raw dot leaked: ${result.takeLast(80)}")
        assertTelegramParseable(result, "depthCapListEscape")
    }

    // ---------- HTML emphasis tags inside an open code entity ----------

    // A code-family tag inside <code> merges (its tags drop); pre-fix the emphasis
    // family still emitted its marker, so <code>a<b>b</b>c</code> rendered `a*b*c` —
    // the markers surfaced as visible characters (inside code only ` and \ carry
    // meaning). The emphasis family goes silent inside code now: no opener, no closer,
    // content code-escaped in place — the same visible text the entities twin produces
    @Test
    fun htmlEmphasisInsideHtmlCodeDropsMarkers() {
        assertEquals("`abc`", MarkdownV2.render("<code>a<b>b</b>c</code>"))
        assertEquals("`abc`", MarkdownV2.render("<samp>a<strong>b</strong>c</samp>"))
        assertEquals("`abc`", MarkdownV2.render("<tt>a<del>b</del>c</tt>"))
        assertEquals("`abc`", MarkdownV2.render("<kbd>a<em>b</em>c</kbd>"))
        assertEquals("`abc`", MarkdownV2.render("<code>a<u>b</u>c</code>"))
        assertEquals("`abc`", MarkdownV2.render("<code>a<s>b</s>c</code>"))
    }

    @Test
    fun nestedHtmlEmphasisInsideHtmlCodeDropsAllMarkers() {
        assertEquals("`abic`", MarkdownV2.render("<code>a<b><i>bi</i></b>c</code>"))
    }

    @Test
    fun unclosedHtmlEmphasisInsideHtmlCodeCompletesSilently() {
        // The silent <b> entry emitted nothing, so the legitimate </code> reaches the
        // code entity beneath it (the zero-output probe) and closes it here — the
        // HTML/entities twins' own shape (`<code>ac</code>d`); pre-fix the closer went
        // literal and stranded itself inside the entity. The orphan's literal escapes
        // by the code context it lands in when there is nothing to match (see
        // orphanTagLiteralsEscapeForTheCodeContextTheyLandIn)
        assertEquals("`ac`d", MarkdownV2.render("<code>a<b>c</code>d"))
    }

    @Test
    fun astOrderedListWithoutStartNumberDefaultsToOne() {
        val paragraph = Paragraph()
        paragraph.appendChild(Text("x"))
        val item = ListItem()
        item.appendChild(paragraph)
        val list = OrderedList()
        list.appendChild(item)
        assertEquals("1\\. x", MarkdownV2.render(list))
    }

    @Test
    fun astListSkipsNonListItemChildren() {
        val paragraph = Paragraph()
        paragraph.appendChild(Text("x"))
        val good = ListItem()
        good.appendChild(Paragraph().apply { appendChild(Text("y")) })
        val list = BulletList()
        list.appendChild(paragraph)
        list.appendChild(good)
        assertEquals("• y", MarkdownV2.render(list))
    }

    @Test
    fun astEmptyListItemSkipsLikeThePipelines() {
        // A blank-bodied item is no-content: the full render skips it exactly as the
        // truncation and chunking walks do (forEachListItem), the marker consumed so
        // ordered numbering keeps the source numbers
        val list = BulletList()
        list.appendChild(ListItem())
        assertEquals("", MarkdownV2.render(list))
        assertEquals("• a\n• b", MarkdownV2.render("- a\n-\n- b"))
        assertEquals("1\\. a\n3\\. b", MarkdownV2.render("1. a\n2.\n3. b"))
    }

    @Test
    fun astHtmlBlockWithNullLiteralDrops() {
        assertEquals("", MarkdownV2.render(HtmlBlock()))
    }

    @Test
    fun astImageWithNullDestinationRendersAlt() {
        val image = Image(destination = null, title = null)
        image.appendChild(Text("alt"))
        val paragraph = Paragraph()
        paragraph.appendChild(image)
        assertEquals("alt", MarkdownV2.render(paragraph))
    }

    @Test
    fun astNestedLinkDegradesToInnerText() {
        // CommonMark parsing never nests links; a hand-built AST still must not emit
        // nested link entities
        val inner = Link(destination = "inner", title = null)
        inner.appendChild(Text("x"))
        val outer = Link(destination = "outer", title = null)
        outer.appendChild(inner)
        val paragraph = Paragraph()
        paragraph.appendChild(outer)
        assertEquals("[x](outer)", MarkdownV2.render(paragraph))
    }

    @Test
    fun unclosedHreflessAnchorIsFilteredInCompletion() {
        assertEquals("prefix t", MarkdownV2.render("prefix <a>t"))
    }

    @Test
    fun unclosedNestedAnchorIsFilteredInCompletion() {
        assertEquals("q [x<a\\>y](o)", MarkdownV2.render("q <a href=\"o\">x<a>y"))
    }

    @Test
    fun astTableSkipsForeignChildren() {
        val cell = TableCell()
        cell.appendChild(Text("a"))
        val row = TableRow()
        row.appendChild(cell)
        row.appendChild(Paragraph())
        val head = TableHead()
        head.appendChild(row)
        head.appendChild(Paragraph())
        val table = TableBlock()
        table.appendChild(head)
        table.appendChild(Paragraph())
        assertEquals("```\n| a   |\n| --- |\n```", MarkdownV2.render(table))
    }

    @Test
    fun astTableHeadOnlyRendersHeaderRow() {
        assertEquals("```\n| a   |\n| --- |\n```", MarkdownV2.render("| a |\n| --- |"))
    }

    @Test
    fun astTableCellTrailingLoneSurrogateCountsAsSingle() {
        val cell = TableCell()
        cell.appendChild(Text("a\uD800"))
        val row = TableRow()
        row.appendChild(cell)
        val head = TableHead()
        head.appendChild(row)
        val table = TableBlock()
        table.appendChild(head)
        assertEquals("```\n| a\uD800  |\n| --- |\n```", MarkdownV2.render(table))
    }

    @Test
    fun astTableCellLoneSurrogateBeforeWideCharCountsSeparately() {
        // A lone high surrogate before a wide char: widths count separately as 1+2 (pre-fix it was swallowed as an imaginary pair counting 2)
        val cell = TableCell()
        cell.appendChild(Text("\uD800中"))
        val row = TableRow()
        row.appendChild(cell)
        val head = TableHead()
        head.appendChild(row)
        val table = TableBlock()
        table.appendChild(head)
        assertEquals("```\n| \uD800中 |\n| --- |\n```", MarkdownV2.render(table))
    }

    @Test
    fun tableWideCharRangesAllCountAsDouble() {
        // Covers every wide range: Jamo, Kangxi radicals, kana, Ext-A, CJK, Yi, Hangul,
        // compatibility ideographs, vertical forms, fullwidth letters, fullwidth currency
        val wide = "\u1100\u2F00\u3041\u3400\u4E00\uA000\uAC00\uF900\uFE30\uFF21\uFFE0"
        assertEquals(
            "```\n| $wide |\n| ${"-".repeat(22)} |\n| a${" ".repeat(21)} |\n```",
            MarkdownV2.render("| $wide |\n| --- |\n| a |"),
        )
    }

    @Test
    fun tableWideEmojiCellTruncatesByDisplayWidth() {
        val cell = "😀".repeat(20) // display width 40, beyond the 32 cap
        val result = MarkdownV2.render("| $cell |\n| --- |\n| a |")
        assertTrue(result.contains("😀".repeat(15) + "…"), "wide emoji cell not truncated: $result")
        assertFalse(result.contains("😀".repeat(16)))
    }

    @Test
    fun tableWideBmpEmojiRangesCountAsDoubleFirstHalf() {
        // One char per wide emoji range: watches, angle brackets, fast-forward, alarm clock,
        // hourglass, squares, umbrella, zodiac, wheelchair, anchor, zap, circles, sports,
        // snowman, Ophiuchus, no-entry
        val wide = "\u231A\u2329\u23E9\u23F0\u23F3\u25FD\u2614\u2648\u267F\u2693\u26A1\u26AA\u26BD\u26C4\u26CE\u26D4"
        assertEquals(
            "```\n| $wide |\n| ${"-".repeat(wide.length * 2)} |\n| a${" ".repeat(wide.length * 2 - 1)} |\n```",
            MarkdownV2.render("| $wide |\n| --- |\n| a |"),
        )
    }

    @Test
    fun tableWideBmpEmojiRangesCountAsDoubleSecondHalf() {
        // church, fountain, boat, tent, fuel pump, check mark, fists, sparkle, cross marks,
        // question/exclamation marks, plus signs, curly loop, heavy squares
        val wide = "\u26EA\u26F2\u26F5\u26FA\u26FD\u2705\u270A\u2728\u274C\u274E\u2753\u2757\u2795\u27B0\u27BF\u2B1B"
        assertEquals(
            "```\n| $wide |\n| ${"-".repeat(wide.length * 2)} |\n| a${" ".repeat(wide.length * 2 - 1)} |\n```",
            MarkdownV2.render("| $wide |\n| --- |\n| a |"),
        )
    }

    @Test
    fun tableWideBmpEmojiRangesCountAsDoubleRemainder() {
        // star, circled heavy circle
        val wide = "\u2B50\u2B55"
        assertEquals(
            "```\n| $wide |\n| ${"-".repeat(wide.length * 2)} |\n| a${" ".repeat(wide.length * 2 - 1)} |\n```",
            MarkdownV2.render("| $wide |\n| --- |\n| a |"),
        )
    }

    @Test
    fun tableZeroWidthCharsCostNoColumnsByDefault() {
        // Combining accent, VS16, ZWJ and the astral variation-selector supplement all cost
        // zero columns — every row keeps the same width as the first
        val rows = "| 中a |\n| --- |\n| 中\u0301a |\n| 中\uFE0Fa |\n| 中\u200Da |\n| 中\uDB40\uDD00a |"
        assertEquals(
            "```\n| 中a |\n| --- |\n| 中\u0301a |\n| 中\uFE0Fa |\n| 中\u200Da |\n| 中\uDB40\uDD00a |\n```",
            MarkdownV2.render(rows),
        )
    }

    @Test
    fun defaultDisplayWidthMeasuresZeroWidthChars() {
        listOf(
            0x0300, // combining acute
            0x200B, // zero-width space
            0x200D, // zero-width joiner
            0x2060, // word joiner
            0x20D0, // combining marks for symbols
            0xFE00, // variation selector 1
            0xFE0F, // variation selector 16
            0xFEFF, // zero-width no-break space
            0x1AB0, // combining diacritical marks extended (astral)
            0x1DC0, // combining diacritical marks supplement (astral)
            0xE0100, // variation selectors supplement (astral)
        ).forEach { codePoint ->
            assertEquals(0, defaultDisplayWidth(codePoint), "code point ${codePoint.toString(16)}")
        }
    }

    @Test
    fun defaultDisplayWidthMeasuresNarrowWideAndAstralChars() {
        assertEquals(1, defaultDisplayWidth('a'.code))
        assertEquals(1, defaultDisplayWidth(0x00D7)) // Ambiguous (×) — narrow by default
        assertEquals(2, defaultDisplayWidth(0x4E2D)) // CJK 中
        assertEquals(2, defaultDisplayWidth(0x1F600)) // astral emoji
        assertEquals(2, defaultDisplayWidth(0x20000)) // CJK extension B
        assertEquals(1, defaultDisplayWidth(0xD800)) // lone surrogate measures as its char value
    }

    @Test
    fun customDisplayWidthRealignsTable() {
        // × (U+00D7) is East Asian Width Ambiguous: narrow by default, wide in CJK fonts —
        // a custom measure can widen it while delegating the rest
        val options =
            RenderOptions(displayWidthOf = { codePoint ->
                if (codePoint == 0x00D7) 2 else defaultDisplayWidth(codePoint)
            })
        assertEquals(
            "```\n| ×× |\n| ---- |\n| a    |\n```",
            MarkdownV2.render("| ×× |\n| --- |\n| a |", options = options),
        )
    }

    @Test
    fun defaultWidthKeepsAmbiguousCharsNarrow() {
        assertEquals(
            "```\n| ××  |\n| --- |\n| a   |\n```",
            MarkdownV2.render("| ×× |\n| --- |\n| a |"),
        )
    }

    @Test
    fun customMaxCellWidthTruncatesCellsSooner() {
        val options = RenderOptions(maxCellWidth = 5)
        val result = MarkdownV2.render("| abcdefgh |\n| --- |", options = options)
        assertTrue(result.contains("abcd…"), "cell not cut to the custom cap: $result")
        assertFalse(result.contains("abcde"))
    }

    @Test
    fun nonPositiveMaxCellWidthIsRejected() {
        assertFailsWith<IllegalArgumentException> { RenderOptions(maxCellWidth = 0) }
    }

    @Test
    fun ellipsisWiderThanMaxCellWidthIsRejected() {
        // A measure that renders the ellipsis wider than the cap would push every
        // truncated cell past maxCellWidth — rejected at construction, the same trade
        // as the render-time negative-width check
        assertFailsWith<IllegalArgumentException> {
            RenderOptions(maxCellWidth = 1, displayWidthOf = { _ -> 2 })
        }
    }

    @Test
    fun tinyMaxCellWidthTruncatesToBareEllipsis() {
        // With the default measure the ellipsis is width 1, so cap 1 is constructible and
        // truncates straight to the bare marker
        val result = MarkdownV2.render("| ああああ |\n| --- |", options = RenderOptions(maxCellWidth = 1))
        assertTrue(result.contains("…"), "cell not truncated: $result")
        assertFalse(result.contains("あ"), "wide cell leaked past the cap: $result")
    }

    @Test
    fun negativeDisplayWidthIsRejected() {
        // A negative width would silently break cell truncation (the cut budget grows
        // instead of shrinking) — fail fast. The ellipsis is measured at construction,
        // so an everywhere-negative measure fails before any rendering; a measure that
        // only goes negative on cell content still fails at the first measured code point
        assertFailsWith<IllegalArgumentException> {
            RenderOptions(displayWidthOf = { _ -> -1 })
        }
        val options = RenderOptions(displayWidthOf = { codePoint -> if (codePoint == 0x2026) 1 else -1 })
        assertFailsWith<IllegalArgumentException> {
            MarkdownV2.render("| a | b |\n| --- | --- |\n| c | d |", options = options)
        }
    }

    @Test
    fun sentinelShapedHrefRendersAsRealLink() {
        // The nested-anchor literalization is a type-level mark, not a URL string: a
        // href that literally spells the old sentinel is an ordinary link. Pre-fix the
        // closing </a> mistook it for the mark and stranded an unclosed "[" — output
        // the Bot API rejects outright ("Can't find the end of the link entity")
        val output = MarkdownV2.render("<a href=\"nested-literal\">text</a>")
        assertEquals("[text](nested-literal)", output)
        assertTelegramParseable(output, "sentinelShapedHref")
    }

    // ---------- custom emoji (the tg-emoji tag and the tg://emoji image syntax) ----------

    @Test
    fun customEmojiImageSyntaxRendersAsCustomEmoji() {
        // The Bot API's own MarkdownV2 spelling — ![fallback](tg://emoji?id=…) — survives
        // as custom emoji rather than degrading to a text link. Pre-fix visit(image)
        // degraded it unconditionally
        val output = MarkdownV2.render("![👍](tg://emoji?id=5368324170671202286)")
        assertEquals("![👍](tg://emoji?id=5368324170671202286)", output)
        assertTelegramParseable(output, "customEmojiImageSyntax")
    }

    @Test
    fun customEmojiTagRendersAsImageSyntax() {
        // The tag spelling maps to the same custom emoji syntax the image spelling
        // already uses — the HTML and entities formats render their own native forms
        val output = MarkdownV2.render("x <tg-emoji emoji-id=\"5368324170671202286\">👍</tg-emoji> y")
        assertEquals("x ![👍](tg://emoji?id=5368324170671202286) y", output)
        assertTelegramParseable(output, "customEmojiTag")
    }

    @Test
    fun customEmojiImageSyntaxInsideLinkDegradesToFallback() {
        // The inner ](url) would re-pair as the outer label's closer, and Telegram links
        // cannot nest anyway — the fallback text renders alone
        assertEquals(
            "[x 👍 y](https://e.com)",
            MarkdownV2.render("[x ![👍](tg://emoji?id=5368324170671202286) y](https://e.com)"),
        )
    }

    @Test
    fun customEmojiEmptyFallbackDegradesToBareUrl() {
        // Telegram requires the fallback text; an alt with no visible text degrades to
        // the bare escaped URL, the same trade visit(link) makes
        assertEquals(
            "tg://emoji?id\\=5368324170671202286",
            MarkdownV2.render("![](tg://emoji?id=5368324170671202286)"),
        )
    }

    @Test
    fun customEmojiInvalidIdTakesOrdinaryPaths() {
        // A non-numeric id in the destination is an ordinary image; a non-numeric
        // attribute id is an unknown tag — both degrade the way they always did
        assertEquals("[x](tg://emoji?id=abc)", MarkdownV2.render("![x](tg://emoji?id=abc)"))
        assertEquals(
            "<tg\\-emoji emoji\\-id\\=\"abc\"\\>x</tg\\-emoji\\>",
            MarkdownV2.render("<tg-emoji emoji-id=\"abc\">x</tg-emoji>"),
        )
    }

    @Test
    fun customEmojiInsideCodeEntityDropsItsTags() {
        // Custom emoji cannot nest in code ("Pre and Code can't contain nested
        // entities"): the tags vanish, the fallback renders as plain code text
        assertEquals(
            "a `x 👍 y` b",
            MarkdownV2.render("a <code>x <tg-emoji emoji-id=\"5368324170671202286\">👍</tg-emoji> y</code> b"),
        )
    }

    // ---------- spoiler ----------

    @Test
    fun spoilerTagRendersAsPipes() {
        // Pre-fix the whole spoiler class was unreachable in MarkdownV2: the tag fell
        // through to escaped literal text
        val output = MarkdownV2.render("**sp** <tg-spoiler>sec</tg-spoiler>")
        assertEquals("*sp* ||sec||", output)
        assertTelegramParseable(output, "spoilerTag")
    }

    @Test
    fun spoilerContentEscapesLikeEntityText() {
        // Inside a spoiler entity the full escape set applies (only pre and code narrow)
        assertEquals("||a\\.b||", MarkdownV2.render("<tg-spoiler>a.b</tg-spoiler>"))
    }

    @Test
    fun emptySpoilerPairDrops() {
        // || straight onto || would be an empty entity Telegram rejects; the pair
        // carries no visible text, so it rewinds like the empty code pair
        assertEquals("x  y", MarkdownV2.render("x <tg-spoiler></tg-spoiler> y"))
    }

    @Test
    fun spoilerOpenerGluedOntoSpoilerCloserDegrades() {
        // <tg-spoiler>a</tg-spoiler><tg-spoiler>b</tg-spoiler> would emit ||a||||b|| —
        // the second opener takes the same glue degradation the underscore family takes
        assertEquals("||a||b", MarkdownV2.render("<tg-spoiler>a</tg-spoiler><tg-spoiler>b</tg-spoiler>"))
    }

    @Test
    fun spoilerTagInsideCodeEntityDrops() {
        assertEquals("a `x s y` b", MarkdownV2.render("a <code>x <tg-spoiler>s</tg-spoiler> y</code> b"))
    }

    // ---------- unclosed code entities complete at block boundaries ----------

    @Test
    fun unclosedCodeCompletesBeforeHeading() {
        // Pre-fix the heading's "\#" prefix landed inside the code entity, where only \`
        // and \\ are escapes — the backslash rendered. The entity completes at the block
        // boundary instead, the prefix escaping for text outside it
        assertEquals("x `y`\n\n\\# H", MarkdownV2.render("x <code>y\n\n# H"))
    }

    @Test
    fun unclosedCodeCompletesBeforeOrderedList() {
        assertEquals("x `y`\n\n1\\. item", MarkdownV2.render("x <code>y\n\n1. item"))
    }

    @Test
    fun unclosedCodeCompletesBeforeParagraph() {
        assertEquals("x `y`\n\nplain", MarkdownV2.render("x <code>y\n\nplain"))
    }

    @Test
    fun unclosedCodeCompletesBeforeFootnoteDefinition() {
        assertEquals("x `y`\n\n\\[^1\\]: note", MarkdownV2.render("x <code>y\n\n[^1]: note"))
    }

    @Test
    fun unclosedCodeCompletesBeforeQuote() {
        // The quote's ">" markers are structure, never code content
        assertEquals("a `b`\n\n> q", MarkdownV2.render("a <code>b\n> q"))
    }

    // ---------- unclosed anchors complete before pre blocks ----------

    @Test
    fun unclosedAnchorCompletesBeforeFence() {
        // Pre-fix the anchor stayed open across the fence and its closer landed at output
        // time — a pre entity inside a link entity, which the entities documentation
        // forbids ("Cannot be nested inside other entities"). A Markdown link never spans
        // blocks; the HTML anchor must not either
        val output = MarkdownV2.render("x <a href=\"https://e.com/u\">y\n\n```\ncode\n```")
        assertEquals("x [y](https://e.com/u)\n\n```\ncode\n```", output)
        assertTelegramParseable(output, "unclosedAnchorBeforeFence")
    }

// ---------- the sixth audit round: output-time closers and code-context URLs ----------

    @Test
    fun unclosedEntityBeforeQuoteEndClosesOnItsOwnLine() {
        // A closer glued straight onto a quote line parses as an entity the quote
        // itself opens, never as the outer entity's closer ("Can't find end of the
        // entity" from the server): the newline lead lifts every closer past the
        // quote's end, where the blockquote has already closed
        val bold = MarkdownV2.render("<b>x\n\n> quote text")
        assertEquals("*x\n\n> quote text\n*", bold)
        assertTelegramParseable(bold, "unclosedBoldBeforeQuote")

        val anchor = MarkdownV2.render("<a href=\"u\">x\n\n> quote end")
        assertEquals("[x\n\n> quote end\n](u)", anchor)
        assertTelegramParseable(anchor, "unclosedAnchorBeforeQuote")

        val italic = MarkdownV2.render("<i>x\n\n> quote\n> second line")
        assertEquals("_x\n\n> quote\n> second line\n_", italic)
        assertTelegramParseable(italic, "unclosedItalicBeforeQuote")

        val inQuotedFence = MarkdownV2.render("<b>x\n\n> ```\n> c\n> ```")
        assertEquals("*x\n\n> ```\n> c\n> ```\n*", inQuotedFence)
        assertTelegramParseable(inQuotedFence, "unclosedBoldBeforeQuotedFence")

        // An empty quote's bare marker is a quote line too
        val emptyQuote = MarkdownV2.render("<b>x\n\n>")
        assertEquals("*x\n\n>\n*", emptyQuote)
        assertTelegramParseable(emptyQuote, "unclosedBoldBeforeEmptyQuote")
    }

    @Test
    fun unclosedEntityBeforeFenceEndClosesOnItsOwnLine() {
        // The closing-fence line takes the same newline lead: "```*" is legal
        // MarkdownV2, but the de-format's fence scan drops the rest of the closing
        // line, stranding the marker there — on its own line the marker survives every
        // consumer (the round-trip below is the plain text Telegram displays)
        val output = MarkdownV2.render("<b>x\n\n```\ncode\n```")
        assertEquals("*x\n\n```\ncode\n```\n*", output)
        assertTelegramParseable(output, "unclosedBoldBeforeFence")
        // The lead newline itself survives the de-format as one trailing newline —
        // invisible once the server trims the message text
        assertEquals("x\n\ncode\n", MarkdownV2.toPlainText(output))
    }

    @Test
    fun strayClosingAnchorNeverClosesEmojiAnchor() {
        // The two anchor kinds pair only with their own closers: a mistyped </a> on an
        // open <tg-emoji> stays visible (escaped) instead of silently completing the
        // custom emoji with the wrong tag. The fallback "x" is not one emoji, so the
        // custom emoji syntax itself degrades to the plain fallback text (see
        // customEmojiFallbackMustBeExactlyOneEmoji) and the stray tag renders as text
        val output = MarkdownV2.render("<tg-emoji emoji-id=\"5368324170671202286\">x</a>")
        assertEquals("x</a\\>", output)
        assertTelegramParseable(output, "strayAnchorCloserOnEmoji")
    }

    @Test
    fun urlTextEscapesForTheCodeContextItLandsIn() {
        // Inside an open HTML code entity only \` and \ are escapes: a URL degraded
        // with the text-context set (\_) would show its backslashes — the URL escapes
        // by code rules there, the same context switch text itself makes. That
        // applies to the anchors that still OPEN before a code entity and complete
        // around it; a link of any spelling OPENING inside code takes the twins'
        // degradation instead — label text stays, the link drops
        assertEquals("`x`", MarkdownV2.render("<code>[x](http://a_b.com)</code>"))
        assertEquals("", MarkdownV2.render("<code>[](http://a_b.com)</code>"))
        assertEquals("`ty`", MarkdownV2.render("<code><a href=\"http://a_b.com\">t</a>y</code>"))
        assertEquals("`y`", MarkdownV2.render("<code><a href=\"http://a_b.com\"></a>y</code>"))
    }

// ---------- the seventh audit round: empty bold/strike rewinds, label-final blankness, code-silent emphasis, emoji fallback validation ----------

    @Test
    fun emptyBoldAndStrikePairsDrop() {
        // The closer glued straight onto the opener is the empty entity every other
        // marker family already rewound; the tags carry no visible text, so the drop
        // loses nothing (pre-fix: "a**c", "a~~c")
        assertEquals("ac", MarkdownV2.render("a<b></b>c"))
        assertEquals("ac", MarkdownV2.render("a<strong></strong>c"))
        assertEquals("ac", MarkdownV2.render("a<s></s>c"))
        assertEquals("ac", MarkdownV2.render("a<del></del>c"))
        assertEquals("ac", MarkdownV2.render("a<strike></strike>c"))
        assertEquals("x  y", MarkdownV2.render("x <b></b> y"))
        assertEquals("a  b", MarkdownV2.render("a <b><!-- c --></b> b"))
    }

    @Test
    fun unclosedEmptyBoldAndStrikeRewindAtOutputTime() {
        // At output time the trailing separator whitespace the body trim strips counts
        // as blank: the closer would ship as a fresh empty entity (pre-fix "a<b> " and
        // "a<tg-spoiler> " completed into "a**" and "a||||")
        assertEquals("a", MarkdownV2.render("a<b> "))
        assertEquals("a", MarkdownV2.render("a <b> <!-- c -->"))
        assertEquals("a", MarkdownV2.render("a<s> "))
        assertEquals("a", MarkdownV2.render("a<tg-spoiler> "))
        // A bold emptied by an inner empty pair rewinds too (LIFO rewinds compose)
        assertEquals("a", MarkdownV2.render("a<b><s></s>"))
    }

    @Test
    fun emptyBoldPairAdjacentEntitiesKeepTheirOwnMarkers() {
        assertEquals("*x*", MarkdownV2.render("<b></b><b>x</b>"))
        assertEquals("*x*", MarkdownV2.render("<b>x</b><b></b>"))
        assertEquals("~x~", MarkdownV2.render("<s></s><s>x</s>"))
        // An italic opening straight behind the rewound pair still takes the glue
        // degradation on the earlier italic's closer
        assertEquals("_a_b", MarkdownV2.render("<i>a</i><b></b><i>b</i>"))
        // A code span after the rewind opens normally — no marker is left to glue onto
        assertEquals("a `x`", MarkdownV2.render("a<b></b> <code>x</code>"))
        assertTelegramParseable(MarkdownV2.render("<b></b><b>x</b> y"), "emptyBoldAdjacent")
    }

    @Test
    fun emptyEmphasisNodesRewindViaAst() {
        // The parser never forms empty emphasis from "*"; hand-built ASTs reach the
        // rewind paths of the Markdown-side visits
        val paragraph = Paragraph()
        paragraph.appendChild(Text("a"))
        paragraph.appendChild(StrongEmphasis("**"))
        paragraph.appendChild(Strikethrough("~~"))
        paragraph.appendChild(Text("b"))
        assertEquals("ab", MarkdownV2.render(paragraph))
    }

    @Test
    fun unclosedTagAsSoleLabelContentDegradesToBareUrlForEveryFamily() {
        // The blank test runs after the label's inner entities complete now: an
        // unclosed tag as the label's only content rewinds as the empty entity it
        // rendered to, so the link degrades to the bare escaped URL instead of
        // shipping an empty [](url)-shaped entity whose URL Telegram drops with it
        // (pre-fix "[<b>](u)" gave "[](u)")
        assertEquals("u", MarkdownV2.render("[<b>](u)"))
        assertEquals("u", MarkdownV2.render("[<strong>](u)"))
        assertEquals("u", MarkdownV2.render("[<i>](u)"))
        assertEquals("u", MarkdownV2.render("[<em>](u)"))
        assertEquals("u", MarkdownV2.render("[<u>](u)"))
        assertEquals("u", MarkdownV2.render("[<ins>](u)"))
        assertEquals("u", MarkdownV2.render("[<s>](u)"))
        assertEquals("u", MarkdownV2.render("[<del>](u)"))
        assertEquals("u", MarkdownV2.render("[<strike>](u)"))
        assertEquals("u", MarkdownV2.render("[<code>](u)"))
        assertEquals("u", MarkdownV2.render("[<kbd>](u)"))
        assertEquals("u", MarkdownV2.render("[<samp>](u)"))
        assertEquals("u", MarkdownV2.render("[<tt>](u)"))
        assertEquals("u", MarkdownV2.render("[<tg-spoiler>](u)"))
        assertEquals("u", MarkdownV2.render("[<tg-emoji emoji-id=\"5\">](u)"))
        assertEquals("https://e\\.com", MarkdownV2.render("[<b>](https://e.com)"))
        // A matched empty pair as the label's only content reaches the same degrade
        assertEquals("u", MarkdownV2.render("[<b></b>](u)"))
        assertEquals("u", MarkdownV2.render("[<s></s>](u)"))
        assertEquals("u", MarkdownV2.render("[<code></code>](u)"))
        // Image shapes alike — the plain link degradation and the custom emoji syntax
        assertEquals("u", MarkdownV2.render("![<b>](u)"))
        assertEquals("tg://emoji?id\\=5", MarkdownV2.render("![<b>](tg://emoji?id=5)"))
        // An anchor tag as sole content literalizes visibly (links cannot nest), so its
        // label is not blank and the outer link survives
        assertEquals("[<a href\\=\"x\"\\>](u)", MarkdownV2.render("[<a href=\"x\">](u)"))
        assertTelegramParseable(MarkdownV2.render("[<b>](https://e.com) and [<code>](t)"), "unclosedTagSoleLabel")
    }

    @Test
    fun markdownEmphasisInsideHtmlCodeDropsMarkers() {
        // Inside a code entity only \` and \\ count: a raw '_'/'*'/'~' marker surfaces
        // as a literal character and changes what Telegram displays (pre-fix
        // <code>a *b* c</code> showed "a _b_ c"). The markers drop, the content stays
        // — the same degradation the HTML and entities formats make
        assertEquals("`a b c`", MarkdownV2.render("<code>a *b* c</code>"))
        assertEquals("`a b c`", MarkdownV2.render("<code>a **b** c</code>"))
        assertEquals("`a b c`", MarkdownV2.render("<kbd>a _b_ c</kbd>"))
        assertEquals("`a b c`", MarkdownV2.render("<samp>a __b__ c</samp>"))
        assertEquals("`a b c`", MarkdownV2.render("<tt>a ~~b~~ c</tt>"))
        // All-format agreement on the displayed text
        assertEquals("a b c", TelegramEntities.render("<code>a *b* c</code>").text)
        assertEquals("a b c", MarkdownV2.toPlainText(MarkdownV2.render("<code>a *b* c</code>")))
    }

    @Test
    fun customEmojiCompoundFallbacksStayCustomEmoji() {
        // One emoji cluster in every compound shape: skin tone, ZWJ family, flag pair,
        // subdivision-flag tag sequence, keycap (the '#' and '*' bases arrive escaped in
        // the rendered label; the digits never escape). The entities and HTML twins pin
        // the same list on their bare-base regions
        val fallbacks = listOf("😀", "👋🏽", "👨‍👩‍👧", "🇺🇸", "🏴󠁧󠁢󠁥󠁮󠁧󠁿", "1️⃣", "#️⃣", "*️⃣")
        for (fallback in fallbacks) {
            // escape(): the '#' and '*' keycap bases render escaped in the label
            // ("\#️⃣"); every other fallback char is not MarkdownV2-special
            val expected = "![" + MarkdownV2.escape(fallback) + "](tg://emoji?id=5368324170671202286)"
            assertEquals(expected, MarkdownV2.render("![$fallback](tg://emoji?id=5368324170671202286)"), "fallback: $fallback")
            assertEquals(
                expected,
                MarkdownV2.render("<tg-emoji emoji-id=\"5368324170671202286\">$fallback</tg-emoji>"),
                "fallback: $fallback",
            )
            assertTelegramParseable(expected, "compound fallback $fallback")
        }
    }

    @Test
    fun customEmojiFallbackMustBeExactlyOneEmoji() {
        // A custom_emoji entity must wrap exactly one emoji; the server silently
        // ignores anything else, so an invalid fallback degrades to the plain fallback
        // text — the same degrade the in-link path makes of the whole tag (pre-fix the
        // ignored entity shipped anyway)
        assertEquals("hello", MarkdownV2.render("<tg-emoji emoji-id=\"5368324170671202286\">hello</tg-emoji>"))
        assertEquals("hello", MarkdownV2.render("![hello](tg://emoji?id=5368324170671202286)"))
        assertEquals("😀👍", MarkdownV2.render("![😀👍](tg://emoji?id=5368324170671202286)"))
        assertEquals("😀👍", MarkdownV2.render("<tg-emoji emoji-id=\"5368324170671202286\">😀👍</tg-emoji>"))
        assertEquals("a😀", MarkdownV2.render("![a😀](tg://emoji?id=5368324170671202286)"))
        assertEquals("😀a", MarkdownV2.render("<tg-emoji emoji-id=\"5368324170671202286\">😀a</tg-emoji>"))
        // Two flags are two emoji, not one cluster
        assertEquals("🇺🇸🇬🇧", MarkdownV2.render("![🇺🇸🇬🇧](tg://emoji?id=5368324170671202286)"))
        // The fallback's own formatting survives the degrade
        assertEquals("*hi*", MarkdownV2.render("<tg-emoji emoji-id=\"5368324170671202286\"><b>hi</b></tg-emoji>"))
        assertEquals("`c`", MarkdownV2.render("![`c`](tg://emoji?id=5368324170671202286)"))
        // An unclosed tag with a valid fallback still completes as custom emoji
        assertEquals("x ![👍](tg://emoji?id=5368324170671202286)", MarkdownV2.render("x <tg-emoji emoji-id=\"5368324170671202286\">👍"))
        assertTelegramParseable(
            MarkdownV2.render("<tg-emoji emoji-id=\"5368324170671202286\">hello</tg-emoji> ![😀👍](tg://emoji?id=5368324170671202286)"),
            "invalidEmojiFallbacks",
        )
    }

    // ---------- the eighth audit round: the degraded table's pipe cells ----------

    @Test
    fun tableDegradeSubstitutesCellPipes() {
        // A literal pipe in cell text — a GFM "\|" escape, or a code span's pipe —
        // reads as a column edge in the degraded pipe layout, and the code block
        // admits no escaping ("\|" would display its backslash); the fullwidth
        // lookalike stands in, re-measured so the alignment stays exact
        assertEquals(
            "```\n| a｜b |\n| ---- |\n| c    |\n```",
            MarkdownV2.render("| a\\|b |\n| --- |\n| c |"),
        )
    }

    // ---------- the ninth audit round: output-time URL escaping behind completed code ----------

    @Test
    fun completedCodeEntityDoesNotLeakItsEscapeContextIntoTheAnchorUrl() {
        // The output()-time completion arms hand no htmlCodeDepth unit back, so the
        // co-completing anchor's URL escaped by code rules (only \` and \\) and the
        // URL's ')' went bare — the reserved-character 400. The URL lands AFTER the
        // code closer in the closers builder, outside the entity, so it escapes by URL
        // rules: the context reads the stack (a code entity still open below the
        // anchor), not the stale global counter (pre-fix:
        // "[text`more`](http://e.com/(1))")
        val output = MarkdownV2.render("<a href=\"http://e.com/(1)\">text<code>more")
        assertEquals("[text`more`](http://e.com/(1\\))", output)
        assertTelegramParseable(output, "anchorUrlBehindCompletedCode")
    }

    @Test
    fun anchorInsideStillOpenCodeKeepsOnlyItsLabel() {
        // The mirror of completedCodeEntityDoesNotLeakItsEscapeContextIntoTheAnchorUrl:
        // an anchor OPENING inside an open code entity takes the twins' degradation
        // now ("Pre and Code can't contain nested entities" — the label stays, the
        // link drops; pre-fix it opened for real and the completed URL landed inside
        // the entity, code-escaped by the stack read that test guards)
        val output = MarkdownV2.render("<code>x<a href=\"http://e.com/(1)\">y")
        assertEquals("`xy`", output)
        assertTelegramParseable(output, "anchorInsideOpenCode")
    }

    // ---------- the tenth audit round: the expandable quote line as a quote line ----------

    @Test
    fun closersTakeTheNewlineLeadBeforeAnExpandableQuoteLine() {
        // endsOnQuoteLine recognized only '>' line starts; an expandable quote's first
        // line opens with "**>", so output()-time closers glued straight onto it — the
        // exact shapes tdlib rejects ("Can't find end of the BOLD entity",
        // "Character ']' is reserved"). The lead now lifts every closer family past
        // the quote like any other quote line
        val bold = MarkdownV2.render("<b>x\n\n<blockquote expandable>\nq\n</blockquote>")
        assertEquals("*x\n\n**> q||\n*", bold)
        assertTelegramParseable(bold, "expandableQuoteLeadBold")
        val italic = MarkdownV2.render("<i>x\n\n<blockquote expandable>\nq\n</blockquote>")
        assertEquals("_x\n\n**> q||\n_", italic)
        assertTelegramParseable(italic, "expandableQuoteLeadItalic")
        val anchor = MarkdownV2.render("<a href=\"https://e.com\">label\n\n<blockquote expandable>\nq\n</blockquote>")
        assertEquals("[label\n\n**> q||\n](https://e.com)", anchor)
        assertTelegramParseable(anchor, "expandableQuoteLeadAnchor")
        // The empty expandable quote is the bare "**>" line — the same lead applies
        val empty = MarkdownV2.render("<b>x\n\n<blockquote expandable>\n</blockquote>")
        assertEquals("*x\n\n**>\n*", empty)
        assertTelegramParseable(empty, "expandableQuoteLeadEmpty")
        // Contrast: a regular quote line already took the lead
        assertEquals("*x\n\n> q\n*", MarkdownV2.render("<b>x\n\n<blockquote>\nq\n</blockquote>"))
    }

    @Test
    fun emojiAnchorCompletesBeforeQuoteAndListBoundaries() {
        // A custom emoji may not contain a quote or a list ("all other entities can't
        // contain each other"): the unclosed <tg-emoji> completes at those boundaries
        // as it does before a fence. Pre-fix it lingered to output time, where the
        // region had grown past the single-emoji check and the whole custom emoji
        // dropped — a display divergence against the HTML/entities twins, which
        // complete their emoji entries at the same boundaries
        val quote = MarkdownV2.render("<tg-emoji emoji-id=\"5\">😀\n\n> q")
        assertEquals("![😀](tg://emoji?id=5)\n\n> q", quote)
        assertTelegramParseable(quote, "emojiCompletesBeforeQuote")
        val list = MarkdownV2.render("<tg-emoji emoji-id=\"5\">😀\n\n- item")
        assertEquals("![😀](tg://emoji?id=5)\n\n• item", list)
        assertTelegramParseable(list, "emojiCompletesBeforeList")
        // A non-emoji fallback still degrades at the boundary (the completion runs the
        // same single-emoji check the closer does)
        val plain = MarkdownV2.render("<tg-emoji emoji-id=\"5\">x\n\n> q")
        assertEquals("x\n\n> q", plain)
        assertTelegramParseable(plain, "plainFallbackEmojiCompletesBeforeQuote")
        // Regular anchors keep the documented span-over-quote behavior (markers
        // re-pair across blocks; the HTML twin's wrapper tags leave no choice)
        assertEquals("[x\n\n> q\n](https://e.com)", MarkdownV2.render("<a href=\"https://e.com\">x\n\n> q"))
    }

    @Test
    fun emojiCloserCompletesNestedEntriesTightly() {
        // </tg-emoji> matches the innermost emoji entry wherever it sits: an unclosed
        // real entry inside the fallback (<b> here) completes first so its marker
        // lands inside the emoji's region — the tight close the HTML and entities
        // twins make (pre-fix the closer went literal whenever the emoji was not the
        // innermost entry, surfacing </tg-emoji> as visible text)
        val output = MarkdownV2.render("<tg-emoji emoji-id=\"5\"><b>x</tg-emoji> tail")
        assertEquals("*x* tail", output)
        assertTelegramParseable(output, "emojiCloserNestedBold")
        // The single-emoji fallback keeps its entity; an inner EMPTY bold completes
        // and rewinds inside the region, the cluster alone wrapped
        val emoji = MarkdownV2.render("<tg-emoji emoji-id=\"7\">😀<b></tg-emoji> tail")
        assertEquals("![😀](tg://emoji?id=7) tail", emoji)
        assertTelegramParseable(emoji, "emojiCloserClusterWithInner")
    }

    @Test
    fun sameTypeNestingFormatsOneEntityInEveryFormat() {
        // `<b>a<b>b</b>c</b>` used to render `*a*b*c*` here — the flat markers
        // re-pair into siblings and the middle segment loses its formatting — while
        // the HTML/entities twins formatted the whole region. All three degrade the
        // inner tag now: one entity over the region, the display identical
        assertEquals("*abc*", MarkdownV2.render("<b>a<b>b</b>c</b>"))
        assertEquals("<b>abc</b>", TelegramHtml.render("<b>a<b>b</b>c</b>"))
        // The parser can nest same-type MARKDOWN emphasis (`**a **b** c**`): every
        // format's degradation covers that spelling too
        assertEquals("*a b c*", MarkdownV2.render("**a **b** c**"))
        assertEquals("<b>a b c</b>", TelegramHtml.render("**a **b** c**"))
        assertEquals(
            EntityText("a b c", listOf(MessageEntity(MessageEntityType.BOLD, 0, 5))),
            TelegramEntities.render("**a **b** c**"),
        )
    }

    @Test
    fun orphanTagLiteralsEscapeForTheCodeContextTheyLandIn() {
        // The literal branches (orphan closers, unrecognized names) used escapeText
        // unconditionally: inside an open code entity only ` and \ escape, so the
        // text-context backslashes rendered visibly. Every literal routes through
        // escapeTextInContext now, and the HTML/entities twins' plain in-code text
        // is the display all three ship
        assertEquals("`a</b>b`", MarkdownV2.render("<code>a</b>b"))
        assertEquals("`<x>y`", MarkdownV2.render("<code><x>y"))
        assertTelegramParseable(MarkdownV2.render("<code>a</b>b"), "orphanLiteralInCode")
        // Outside code the text-context escapes stay: the '>' is MarkdownV2-special
        assertEquals("a</b\\>b", MarkdownV2.render("a</b>b"))
    }

    @Test
    fun legitimateClosersPopZeroOutputSentinelsInEveryFormat() {
        // Zero-output entries (silent degradations, sentinels) never block a closer
        // on their own: a legitimate </code> or </a> behind an unclosed in-code <b>
        // reaches the emitting entry beneath — the HTML twin always probed; the
        // MarkdownV2 and entities twins leaked the closer literally instead
        assertEquals("`ac`d", MarkdownV2.render("<code>a<b>c</code>d"))
        assertEquals("<code>ac</code>d", TelegramHtml.render("<code>a<b>c</code>d"))
        assertEquals(
            EntityText("acd", listOf(MessageEntity(MessageEntityType.CODE, 0, 2))),
            TelegramEntities.render("<code>a<b>c</code>d"),
        )
        // The </a> twin of the same probe: the closer first matches the sentinel it
        // pairs with (silently), the </code> then probes past the silent <b> — every
        // format closes the code cleanly at its own closer
        assertEquals("`ty`", MarkdownV2.render("<code><b><a href=\"u\">t</a>y</code>"))
        assertEquals("<code>ty</code>", TelegramHtml.render("<code><b><a href=\"u\">t</a>y</code>"))
        assertEquals(
            EntityText("ty", listOf(MessageEntity(MessageEntityType.CODE, 0, 2))),
            TelegramEntities.render("<code><b><a href=\"u\">t</a>y</code>"),
        )
    }

    // ---------- the final hardening round: code-context anchors, markup-aware blank labels, id-check order ----------

    @Test
    fun anchorUrlNeverEscapesByAPhantomCodeEntity() {
        // Two glued <code> openers take the SUPPRESSED degradation (no depth unit, no
        // entry the output-time URL-context stack read counts), so the anchor behind
        // them opens for real and its URL escapes by URL rules — pre-fix the same-type
        // degradation caught the second <code> as a silent-LOUD entry the stack read
        // counted, and the bare ')' drew the reserved-character 400
        val output = MarkdownV2.render("<code>a</code><code><code><a href=\"http://e.com/(1)\">t")
        assertEquals("`a`[t](http://e.com/(1\\))", output)
        assertTelegramParseable(output, "phantomCodeBelow")
    }

    @Test
    fun markupOnlyLinkLabelsAreBlankInEveryFormat() {
        // A label whose visible text is nothing but formatting markup — a code span
        // around whitespace — is still the empty link entity Telegram rejects: the
        // blank test resolves the markup (markers in MarkdownV2, this format's own
        // tags in HTML) and every format degrades to the bare URL
        assertEquals("u", MarkdownV2.render("""<a href="u"><code> </code></a>"""))
        assertEquals("u", TelegramHtml.render("""<a href="u"><code> </code></a>"""))
        assertEquals(EntityText("u", emptyList()), TelegramEntities.render("""<a href="u"><code> </code></a>"""))
        // The Markdown spelling of the same shape, both emphasis families
        assertEquals("u", MarkdownV2.render("[` `](u)"))
        assertEquals("u", TelegramHtml.render("[` `](u)"))
        assertEquals("u", MarkdownV2.render("[<b> </b>](u)"))
        assertEquals("u", TelegramHtml.render("[<b> </b>](u)"))
        // Contrast: a code span whose CONTENT is marker characters is real text —
        // code content escapes only ` and \, so the label is not blank and its text
        // ships (the resolver toggles its code state at the delimiters)
        assertEquals("[`*`](u)", MarkdownV2.render("[`*`](u)"))
        assertEquals("<a href=\"u\"><code>*</code></a>", TelegramHtml.render("[`*`](u)"))
        // The <code> tag spelling renders as a backtick span in this format — the
        // same kept-label shape
        assertEquals("[`_`](u)", MarkdownV2.render("[<code>_</code>](u)"))
        assertEquals("<a href=\"u\"><code>_</code></a>", TelegramHtml.render("[<code>_</code>](u)"))
    }

    @Test
    fun idlessEmojiTagInsideCodeLiteralizesLikeTheTwins() {
        // The id check runs before every context branch now (the twins' own order):
        // an id-less <tg-emoji> inside a code entity is visible literal text, not a
        // silently swallowed sentinel
        val output = MarkdownV2.render("<code><tg-emoji>x")
        assertEquals("`<tg-emoji>x`", output)
        assertTelegramParseable(output, "idlessEmojiInCode")
    }

    @Test
    fun anchorCloserProbesPastTheInLinkEmojiSentinel() {
        // The in-link tg-emoji sentinel emitted nothing (its opener and closer are
        // both silent), so a legitimate </a> reaches the anchor beneath it — the tight
        // close the HTML/entities twins make; pre-fix the sentinel blocked the probe
        // and the closer leaked literally into the label
        val output = MarkdownV2.render("""<a href="u"><tg-emoji emoji-id="1">x</a>""")
        assertEquals("[x](u)", output)
        assertTelegramParseable(output, "anchorPastEmojiSentinel")
    }

    @Test
    fun htmlDeformatSkipsTheUrlTailWhenTheLabelIsTheUrl() {
        // The MarkdownV2 twin's autolink rule: a label equal to its URL already shows
        // the URL, and the " (url)" tail would duplicate it — the HTML deformat now
        // draws the same line
        assertEquals(
            "see https://e.com/x end",
            deformatHtml(TelegramHtml.render("see https://e.com/x end")),
        )
        // A genuine link keeps its tail
        assertEquals("label (https://e.com/x)", deformatHtml(TelegramHtml.render("[label](https://e.com/x)")))
    }

    // ---------- the output-time blank-anchor round: stranded closers ----------

    @Test
    fun blankAnchorRewindDropsInnerClosersInEveryFormat() {
        // An anchor left unclosed over an unclosed emphasis tag whose only content is
        // a whitespace code span: the emphasis completes into the output-time closers
        // builder first (its own blank test sees the backticks as content), then the
        // anchor's marker-resolving blank test rewinds the label — deleting the
        // emphasis OPENER from the body while its closer sat in the builder. Pre-fix
        // the closer shipped alone ("u*" / "u</b>", the unmatched marker/tag Telegram
        // rejects outright); the rewind drops the builder's completions with the
        // openers they lost. Every emphasis family, the tg-emoji twin, and a list
        // item's child visitor (the same output() runs per item) all pin the shape
        for (tag in listOf("<b>", "<i>", "<u>", "<s>", "<tg-spoiler>")) {
            assertEquals("u", MarkdownV2.render("""<a href="u">$tag` `"""), "mdv2 $tag")
            assertEquals("u", TelegramHtml.render("""<a href="u">$tag` `"""), "html $tag")
        }
        assertEquals("""tg://emoji?id\=5""", MarkdownV2.render("""<tg-emoji emoji-id="5"><b>` `"""))
        assertEquals("tg://emoji?id=5", TelegramHtml.render("""<tg-emoji emoji-id="5"><b>` `"""))
        assertEquals("• u", MarkdownV2.render("- <a href=\"u\"><b>` `"))
        assertEquals("• u", TelegramHtml.render("- <a href=\"u\"><b>` `"))
        // Every piece asserts through the tdlib-ports too, not just string equality
        assertTelegramParseable(MarkdownV2.render("""<a href="u"><b>` `"""), "blankAnchorClosers")
        assertTelegramHtmlParseable(TelegramHtml.render("""<a href="u"><b>` `"""), "blankAnchorClosers")
        // Entities never had the defect (its blank-label degradation drops inner
        // ranges) — the pin keeps the three formats agreeing on the visible text
        assertEquals(EntityText("u", emptyList()), TelegramEntities.render("""<a href="u"><b>` `"""))
    }

    // ---------- the twelfth audit round: code-context depth bookkeeping, sentinel degradation ----------

    @Test
    fun emptyCodeEntityCompletionRestoresTextEscaping() {
        // A whitespace-only unclosed <code> completing at output time rewinds as the empty
        // entity it is — pre-fix it completed as a closer while keeping the code-escaping
        // context alive, so the anchor's bare-URL degradation escaped the URL by CODE rules
        // and shipped '.' and '=' unescaped ("https://e.com"), the reserved-character 400.
        // The depth unit returns with the rewind and the URL escapes by text rules
        val output = MarkdownV2.render("""<a href="https://e.com"><code> <b>""")
        assertEquals("https://e\\.com", output)
        assertTelegramParseable(output, "emptyCodeCompletion")

        // The tg-emoji spelling of the same shape, and the chunking seam that renders
        // block by block (the full render can mask the leak the seam exposes)
        assertEquals("x tg://emoji?id\\=5", MarkdownV2.render("x <tg-emoji emoji-id=\"5\"> <code>  "))
        assertEquals(
            MarkdownV2.render("""<a href="https://e.com"><code> <b>"""),
            MarkdownV2.renderChunked("""<a href="https://e.com"><code> <b>""", 200).joinToString(""),
        )
    }

    @Test
    fun mergedCodeEntityCompletionRestoresTextEscaping() {
        // The MERGED twin of emptyCodeEntityCompletionRestoresTextEscaping: a code-family tag
        // nested inside an open code entity (kbd inside code) owns a depth unit its open took
        // — its output-time completion arm skipped the release, the leaked counter kept a code
        // context alive over the anchor's bare-URL degradation, and the URL escaped by CODE
        // rules, shipping '.' and '_' unescaped (the reserved-character 400)
        val output = MarkdownV2.render("""<a href="https://a.b/c_x"><code><kbd>""")
        assertEquals("https://a\\.b/c\\_x", output)
        assertTelegramParseable(output, "mergedCodeCompletion")
    }

    @Test
    fun degradedLinkBehindHreflessSentinelKeepsItsDestination() {
        // A link degraded behind an unclosed href-less <a> is NOT actually nested inside any
        // link entity — the sentinel emits nothing and never forms a link. An empty label
        // behind one used to lose its URL entirely ("x  y "); the destination ships as
        // escaped text, the trade the blank-label degradation makes. Behind a real link or
        // inside code the label-only drop stands (pinned by urlTextEscapesForTheCodeContext)
        assertEquals("x  y /x", MarkdownV2.render("x <a> y [](/x)"))
        assertEquals("x  y /x", MarkdownV2.render("x <a> y ![](/x)"))
        assertTelegramParseable(MarkdownV2.render("x <a> y [](/x)"), "sentinelLinkDestination")

        // The degrade rewinds the link's own blank label only — content around it (the
        // input's own bold space here) is faithful output the degrade does not touch: the
        // destination ships in the label's place, the bold space stays, the exact region
        // discipline the entities twin's rewindTo draws
        assertEquals("* *u", MarkdownV2.render("""<a><b> </b>[ ](u)</a>"""))
        assertEquals("* *u", MarkdownV2.render("""<a><b> </b>![ ](u)</a>"""))

        // An in-link tg-emoji in the sentinel's label counts as an open emoji for the
        // sentinel test, so the destination drops with the label; its closer emits
        // nothing and the href-less sentinel beneath is zero-output too, so the </a>
        // literalizes (escaped, the top-level trim taking the blank label's space — the
        // entities twin keeps that space, its text ships verbatim): the same degrade
        // decision all three twins make, each in its format's own whitespace discipline
        assertEquals("</a\\>", MarkdownV2.render("""<a><tg-emoji emoji-id="5">[ ](u)</a>"""))

        // A tag opened INSIDE the degraded label completes before the rewind: its
        // balanced markers resolve away with the blank label, and the sentinel's own
        // closer then matches silently. Rewinding a still-open opener instead would
        // strand its closer outside the rewound range ("u</a\>*" — a bold entity around
        // a literalized tag the input never asked for)
        assertEquals("u", MarkdownV2.render("""<a>[<b> ](u)</a>"""))
        assertEquals("u", MarkdownV2.render("""<a>![<b> ](u)</a>"""))
        assertTelegramParseable(MarkdownV2.render("""<a>[<b> ](u)</a>"""), "sentinelInnerTagCompletion")
    }

    @Test
    fun toPlainTextKeepsTheTruncationEllipsisAfterAFence() {
        // Truncation appends the ellipsis right after the closing fence; the deformat's
        // fence-close scan used to swallow the rest of that line, dropping the ellipsis
        // from the plain text ("abc" where Telegram displays "abc…")
        val truncated = MarkdownV2.render("```\nabc\ndef\n```", 12)
        assertEquals("```\nabc\n```…", truncated)
        assertEquals("abc…", MarkdownV2.toPlainText(truncated))
        val table = MarkdownV2.render("| a | b |\n| --- | --- |\n| 1 | 2 |", 22)
        assertEquals("| a   | b   |…", MarkdownV2.toPlainText(table))
    }
}
