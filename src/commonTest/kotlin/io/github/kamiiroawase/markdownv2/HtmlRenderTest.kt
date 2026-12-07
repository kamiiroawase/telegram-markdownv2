package io.github.kamiiroawase.markdownv2

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * TelegramHtml.render — CommonMark to Telegram HTML: exact-output assertions over the
 * inline and block mapping, the escaping rules (uniform `&`/`<`/`>` plus `"` in
 * attributes), and the tag-balancing discipline (unclosed input tags complete, empty
 * entities drop, crossed closers go literal). Every case also passes the tdlib HTML
 * parser port.
 */
class HtmlRenderTest {
    @Test
    fun plainTextPassesThrough() {
        assertEquals("hello world", TelegramHtml.render("hello world"))
    }

    @Test
    fun specialCharactersEscape() {
        assertEquals("a &amp; b &lt; c &gt; d", TelegramHtml.render("a & b < c > d"))
    }

    @Test
    fun quotesAndApostrophesNeedNoEscapingInText() {
        assertEquals("it's \"fine\"", TelegramHtml.render("it's \"fine\""))
    }

    @Test
    fun emphasisMapsToItalicTag() {
        assertEquals("<i>word</i>", TelegramHtml.render("*word*"))
    }

    @Test
    fun strongEmphasisMapsToBoldTag() {
        assertEquals("<b>word</b>", TelegramHtml.render("**word**"))
    }

    @Test
    fun underscoreStrongMapsToBoldTag() {
        // Unlike MarkdownV2 (where __ renders an underline), CommonMark reads __ as
        // strong emphasis — the input vocabulary decides, not the output format
        assertEquals("<b>word</b>", TelegramHtml.render("__word__"))
    }

    @Test
    fun strikethroughMapsToStrikeTag() {
        assertEquals("<s>word</s>", TelegramHtml.render("~~word~~"))
    }

    @Test
    fun nestedEmphasisNestsTags() {
        assertEquals("<b>a <i>b</i> c</b>", TelegramHtml.render("**a *b* c**"))
    }

    @Test
    fun codeSpanMapsToCodeTag() {
        assertEquals("<code>a &lt; b</code>", TelegramHtml.render("`a < b`"))
    }

    @Test
    fun fencedCodeWithLanguageCarriesClass() {
        assertEquals(
            "<pre><code class=\"language-kotlin\">fun x() {}</code></pre>",
            TelegramHtml.render("```kotlin\nfun x() {}\n```"),
        )
    }

    @Test
    fun fencedCodeWithoutLanguageUsesBarePre() {
        assertEquals(
            "<pre>plain &amp; simple</pre>",
            TelegramHtml.render("```\nplain & simple\n```"),
        )
    }

    @Test
    fun fencedCodeLanguageIsSanitized() {
        // The info string is untrusted: only letters/digits/-/+/#/# survive into the
        // class attribute, so it can neither leave the quoted value nor inject markup
        assertEquals(
            "<pre><code class=\"language-kotlinscript\">x</code></pre>",
            TelegramHtml.render("```kotlin\"><script>\nx\n```"),
        )
    }

    @Test
    fun indentedCodeUsesBarePre() {
        assertEquals(
            "<pre>indented code</pre>",
            TelegramHtml.render("    indented code"),
        )
    }

    @Test
    fun linkMapsToAnchor() {
        assertEquals(
            "<a href=\"https://example.com\">text</a>",
            TelegramHtml.render("[text](https://example.com)"),
        )
    }

    @Test
    fun linkUrlEscapesAttributeCharacters() {
        assertEquals(
            "<a href=\"https://e.com/?a=1&amp;b=2&quot;x\">text</a>",
            TelegramHtml.render("[text](https://e.com/?a=1&b=2\"x)"),
        )
    }

    @Test
    fun emptyLabelLinkDegradesToBareUrl() {
        assertEquals("https://example.com", TelegramHtml.render("[](https://example.com)"))
    }

    @Test
    fun emptyUrlLinkDegradesToLabel() {
        assertEquals("text", TelegramHtml.render("[text]()"))
    }

    @Test
    fun imageDegradesToLinkOnAltText() {
        assertEquals(
            "<a href=\"https://e.com/i.png\">alt</a>",
            TelegramHtml.render("![alt](https://e.com/i.png)"),
        )
    }

    @Test
    fun emptyAltImageDegradesToBareUrl() {
        assertEquals("https://e.com/i.png", TelegramHtml.render("![](https://e.com/i.png)"))
    }

    @Test
    fun imageInsideLinkKeepsOuterLinkSingleLevel() {
        assertEquals(
            "<a href=\"https://e.com/target\">alt</a>",
            TelegramHtml.render("[![alt](https://e.com/img.png)](https://e.com/target)"),
        )
    }

    @Test
    fun nestedHtmlAnchorInsideLinkLabelGoesLiteral() {
        assertEquals(
            "<a href=\"https://e.com\">outer &lt;a href=\"i\"&gt;inner&lt;/a&gt;</a>",
            TelegramHtml.render("[outer <a href=\"i\">inner</a>](https://e.com)"),
        )
    }

    @Test
    fun linkLabelKeepsFormatting() {
        assertEquals(
            "<a href=\"https://e.com\"><b>bold</b> text</a>",
            TelegramHtml.render("[**bold** text](https://e.com)"),
        )
    }

    @Test
    fun headingSpellsOutLiteralHashes() {
        assertEquals("## Title", TelegramHtml.render("## Title"))
        assertEquals("###### Deep", TelegramHtml.render("###### Deep"))
    }

    @Test
    fun headingKeepsInlineFormatting() {
        assertEquals("## a <b>b</b>", TelegramHtml.render("## a **b**"))
    }

    @Test
    fun thematicBreakRendersEmDashes() {
        assertEquals("———", TelegramHtml.render("---"))
    }

    @Test
    fun bulletListUsesBulletMarkers() {
        assertEquals("• a\n• b", TelegramHtml.render("- a\n- b"))
    }

    @Test
    fun orderedListUsesUnescapedDotMarkers() {
        assertEquals("1. a\n2. b", TelegramHtml.render("1. a\n2. b"))
    }

    @Test
    fun orderedListStartsAtItsOwnNumber() {
        assertEquals("3. a\n4. b", TelegramHtml.render("3. a\n4. b"))
    }

    @Test
    fun listContinuationLinesIndentToMarkerWidth() {
        assertEquals("• a\n  continued", TelegramHtml.render("- a\n  continued"))
    }

    @Test
    fun nestedListIndentsToParentMarker() {
        // The nested list follows the item's paragraph, so the blank block separator
        // lands between them (the same shape the MarkdownV2 render emits)
        assertEquals("• a\n\n  • b", TelegramHtml.render("- a\n  - b"))
    }

    @Test
    fun blockQuoteWrapsInTag() {
        assertEquals("<blockquote>quoted</blockquote>", TelegramHtml.render("> quoted"))
    }

    @Test
    fun quoteParagraphsJoinInsideOneWrapper() {
        assertEquals(
            "<blockquote>a\n\nb</blockquote>",
            TelegramHtml.render("> a\n>\n> b"),
        )
    }

    @Test
    fun nestedQuoteFlattensIntoOneWrapper() {
        // Bot API formatting rules say blockquote entities can't nest: the inner level
        // flattens into the outer wrapper (the entities twin's identical ranges degrade
        // to the same single quote at send time)
        assertEquals(
            "<blockquote>deep</blockquote>",
            TelegramHtml.render("> > deep"),
        )
    }

    @Test
    fun deepNestedQuoteWithSiblingsFlattensInOrder() {
        // A quote inside a quote with a sibling paragraph: the inner quote's children
        // join the outer level in document order, one wrapper for them all
        assertEquals(
            "<blockquote>in\n\nsib</blockquote>",
            TelegramHtml.render("> > in\n>\n> sib"),
        )
    }

    @Test
    fun quoteInsideListItemKeepsItsFormatting() {
        // The capability the MarkdownV2 render cannot offer: an HTML blockquote is a
        // wrapper tag, not a line-prefix grammar, so it stays a quote behind list
        // structure (MarkdownV2 must degrade it to plain content there)
        assertEquals(
            "• <blockquote>quoted</blockquote>",
            TelegramHtml.render("- > quoted"),
        )
    }

    @Test
    fun emptyQuoteRendersNothing() {
        // The MarkdownV2 render keeps a bare ">" marker for an all-blank quote; an empty
        // tag pair is no quote at all, so the HTML render emits nothing
        assertEquals("", TelegramHtml.render("> ![]()"))
    }

    @Test
    fun tableDegradesToAlignedPre() {
        assertEquals(
            "<pre>| h1  | h2  |\n| --- | --- |\n| a   | b   |</pre>",
            TelegramHtml.render("| h1 | h2 |\n| --- | --- |\n| a | b |"),
        )
    }

    @Test
    fun tableContentEscapesInsidePre() {
        // Cell widths measure the raw text ("a & b" is 5 columns); the escaping happens
        // on the aligned lines, so "&amp;" renders wider than it measured ("<x>" pads to
        // 5 columns as "<x>  ", and the row join adds its own space before the pipe)
        assertEquals(
            "<pre>| a &amp; b |\n| ----- |\n| &lt;x&gt;   |</pre>",
            TelegramHtml.render("| a & b |\n| --- |\n| <x> |"),
        )
    }

    @Test
    fun htmlInlineBoldPassesThrough() {
        assertEquals("a <b>bold</b> c", TelegramHtml.render("a <b>bold</b> c"))
    }

    @Test
    fun htmlInlineSynonymsMapToCanonicalTags() {
        assertEquals(
            "<b>1</b><i>2</i><u>3</u><s>4</s><code>5</code>",
            TelegramHtml.render(
                "<strong>1</strong><em>2</em><ins>3</ins><del>4</del><kbd>5</kbd>",
            ),
        )
    }

    @Test
    fun htmlInlineBrRendersNewline() {
        assertEquals("a\nb", TelegramHtml.render("a<br>b"))
    }

    @Test
    fun htmlInlineUnknownTagStaysLiteral() {
        assertEquals(
            "a &lt;span&gt;x&lt;/span&gt; b",
            TelegramHtml.render("a <span>x</span> b"),
        )
    }

    @Test
    fun htmlInlineSelfClosingStaysLiteral() {
        assertEquals("a &lt;b/&gt; c", TelegramHtml.render("a <b/> c"))
    }

    @Test
    fun tgSpoilerPassesThrough() {
        // One of the constructs only the HTML parse mode can express
        assertEquals(
            "a <tg-spoiler>secret</tg-spoiler> b",
            TelegramHtml.render("a <tg-spoiler>secret</tg-spoiler> b"),
        )
    }

    @Test
    fun tgEmojiPassesThroughWithNumericId() {
        assertEquals(
            "<tg-emoji emoji-id=\"5368324170671202286\">😀</tg-emoji>",
            TelegramHtml.render("<tg-emoji emoji-id=\"5368324170671202286\">😀</tg-emoji>"),
        )
    }

    @Test
    fun tgEmojiWithoutIdStaysLiteral() {
        assertEquals(
            "&lt;tg-emoji&gt;x&lt;/tg-emoji&gt;",
            TelegramHtml.render("<tg-emoji>x</tg-emoji>"),
        )
    }

    @Test
    fun tgEmojiWithNonNumericIdStaysLiteral() {
        assertEquals(
            "&lt;tg-emoji emoji-id=\"abc\"&gt;x&lt;/tg-emoji&gt;",
            TelegramHtml.render("<tg-emoji emoji-id=\"abc\">x</tg-emoji>"),
        )
    }

    @Test
    fun tgEmojiWithZeroIdStaysLiteral() {
        // Custom emoji ids are positive int64 values — "0" fails the server-side parse
        assertEquals(
            "&lt;tg-emoji emoji-id=\"0\"&gt;x&lt;/tg-emoji&gt;",
            TelegramHtml.render("<tg-emoji emoji-id=\"0\">x</tg-emoji>"),
        )
    }

    @Test
    fun tgEmojiWithOverflowingIdStaysLiteral() {
        assertEquals(
            "&lt;tg-emoji emoji-id=\"99999999999999999999\"&gt;x&lt;/tg-emoji&gt;",
            TelegramHtml.render("<tg-emoji emoji-id=\"99999999999999999999\">x</tg-emoji>"),
        )
    }

    @Test
    fun tgEmojiWithUnicodeDigitIdStaysLiteral() {
        // toLongOrNull parses ASCII digits only, matching the server's int64 parse
        assertEquals(
            "&lt;tg-emoji emoji-id=\"٥٣٦\"&gt;x&lt;/tg-emoji&gt;",
            TelegramHtml.render("<tg-emoji emoji-id=\"٥٣٦\">x</tg-emoji>"),
        )
    }

    @Test
    fun unclosedInlineTagCompletesAtOutput() {
        assertEquals("a <b>bold</b>", TelegramHtml.render("a <b>bold"))
    }

    @Test
    fun unclosedAnchorCompletesAtOutput() {
        assertEquals(
            "go <a href=\"https://e.com\">now</a>",
            TelegramHtml.render("go <a href=\"https://e.com\">now"),
        )
    }

    @Test
    fun unclosedTagInsideEmphasisCompletesBeforeIt() {
        assertEquals("<i>a <u>b</u></i>", TelegramHtml.render("*a <u>b*"))
    }

    @Test
    fun orphanCloseStaysLiteral() {
        assertEquals("a &lt;/b&gt; c", TelegramHtml.render("a </b> c"))
    }

    @Test
    fun crossedCloseStaysLiteralUntilItsMatch() {
        assertEquals("<b>bold &lt;/i&gt;x</b>", TelegramHtml.render("<b>bold </i>x</b>"))
    }

    @Test
    fun markdownEmphasisEntryIsSafeFromHtmlClose() {
        // `</b>` must not pop the Markdown emphasis' own stack entry
        assertEquals("<i>a&lt;/b&gt;</i>", TelegramHtml.render("*a</b>*"))
    }

    @Test
    fun htmlTagNestsInsideMarkdownEmphasis() {
        assertEquals("<i>a <u>b</u></i>", TelegramHtml.render("*a <u>b</u>*"))
    }

    @Test
    fun hrefEntityReferencesDecodeBeforeReEscaping() {
        assertEquals(
            "<a href=\"https://e.com/?a=1&amp;b=2\">x</a>",
            TelegramHtml.render("<a href=\"https://e.com/?a=1&#38;b=2\">x</a>"),
        )
    }

    @Test
    fun hreflessAnchorKeepsContentUnlinked() {
        assertEquals("plain", TelegramHtml.render("<a>plain</a>"))
    }

    @Test
    fun emptyHtmlPairDrops() {
        assertEquals("ac", TelegramHtml.render("a<b></b>c"))
    }

    @Test
    fun emptyHtmlPairChainDrops() {
        assertEquals("ac", TelegramHtml.render("a<b><i></i></b>c"))
    }

    @Test
    fun htmlBlockDegradesToPre() {
        assertEquals(
            "<pre>&lt;div&gt;\ncontent\n&lt;/div&gt;</pre>",
            TelegramHtml.render("<div>\ncontent\n</div>"),
        )
    }

    @Test
    fun commentBlockDrops() {
        assertEquals("", TelegramHtml.render("<!-- c -->"))
    }

    @Test
    fun inlineCommentDrops() {
        assertEquals("a  b", TelegramHtml.render("a <!-- c --> b"))
    }

    @Test
    fun markdownCodeInsideHtmlCodeShowsBackticks() {
        // The code span's own <code> tags would nest a second code level; its backticks
        // stay as literal text instead — exactly how MarkdownV2 renders the shape
        assertEquals(
            "<code>a `x` b</code>",
            TelegramHtml.render("<code>a `x` b</code>"),
        )
    }

    @Test
    fun htmlCodeInsideHtmlCodeMerges() {
        assertEquals("<code>abc</code>", TelegramHtml.render("<code>a<kbd>b</kbd>c</code>"))
    }

    // "Pre and Code can't contain nested entities" — every formatting construct inside
    // an open code entity drops its tags and keeps its content as plain code text,
    // the same silent degradation the MarkdownV2 twin makes

    @Test
    fun markdownEmphasisInsideHtmlCodeDropsItsTags() {
        assertEquals("<code>a b c</code>", TelegramHtml.render("<code>a *b* c</code>"))
        assertEquals("<code>a b c</code>", TelegramHtml.render("<code>a **b** c</code>"))
    }

    @Test
    fun htmlFormattingTagsInsideHtmlCodeDropSilently() {
        assertEquals("<code>a b c</code>", TelegramHtml.render("<code>a <b>b</b> c</code>"))
        assertEquals("<code>a b c</code>", TelegramHtml.render("<code>a <i>b</i> c</code>"))
        assertEquals("<code>a b c</code>", TelegramHtml.render("<code>a <u>b</u> c</code>"))
        assertEquals("<code>a b c</code>", TelegramHtml.render("<code>a <s>b</s> c</code>"))
        assertEquals("<code>a b c</code>", TelegramHtml.render("<code>a <tg-spoiler>b</tg-spoiler> c</code>"))
    }

    @Test
    fun linksInsideHtmlCodeDegradeToLabelText() {
        assertEquals("<code>a b c</code>", TelegramHtml.render("<code>a [b](u) c</code>"))
        assertEquals("<code>x</code>", TelegramHtml.render("<code><a href=\"u\">x</a></code>"))
    }

    @Test
    fun tgEmojiInsideHtmlCodeDropsItsTags() {
        assertEquals("<code>x</code>", TelegramHtml.render("<code><tg-emoji emoji-id=\"1\">x</tg-emoji></code>"))
    }

    @Test
    fun codeClosesBeforeAFollowingPre() {
        // An inline <code> left open would swallow the block into its entity: the code
        // family force-closes before the <pre>, while an ordinary emphasis stays open
        // across the block boundary and completes at output (the same containment the
        // MarkdownV2 render ships for its emphasis entities)
        assertEquals(
            "<i>a<code>c</code>\n\n<pre>x</pre></i>",
            TelegramHtml.render("<i>a<code>c\n\n    x"),
        )
    }

    @Test
    fun entityReferenceInTextRoundTrips() {
        // The parser resolves entity references in text; the renderer re-escapes the
        // decoded character, so the visible output matches the source
        assertEquals("a &amp; b", TelegramHtml.render("a &amp; b"))
        assertEquals("a &amp; b", TelegramHtml.render("a &#38; b"))
    }

    @Test
    fun softAndHardBreaksRenderNewlines() {
        assertEquals("a\nb", TelegramHtml.render("a\nb"))
        assertEquals("a\nb", TelegramHtml.render("a\\\nb"))
    }

    @Test
    fun blocksSeparateWithBlankLines() {
        assertEquals("a\n\nb", TelegramHtml.render("a\n\nb"))
    }

    @Test
    fun escapeEscapesAllThreeCharacters() {
        assertEquals("a&lt;b&gt;&amp;c", TelegramHtml.escape("a<b>&c"))
    }

    @Test
    fun everyRenderOutputIsParseable() {
        val outputs =
            listOf(
                "hello **world** [link](https://e.com) `code` ~~strike~~",
                "> quote\n> more\n\n- item\n- > quoted item",
                "```python\nx = 1 < 2 & 3\n```",
                "| a & b | c |\n| --- | --- |\n| <x> | y |",
                "a <b>unclosed\n\npara <tg-spoiler>sp</tg-spoiler>",
                "<a href=\"https://e.com/?x=1&amp;y=2\">label</a>",
                "a <b>bold</b> c",
                "- > deep\n  > quote",
            )
        outputs.forEach { content ->
            val output = TelegramHtml.render(content)
            assertTelegramHtmlParseable(output, "render of ${content.replace("\n", "\\n")}")
        }
    }

    @Test
    fun sweepRendersParseable() {
        for (content in sweepContents()) {
            val output = TelegramHtml.render(content)
            assertTelegramHtmlParseable(output, "sweep render of ${content.replace("\n", "\\n")}")
            // The MarkdownV2 twin's outputs serve as a differential check: both parse
            // under their own grammar
            assertTelegramParseable(MarkdownV2.render(content), "mdv2 twin")
        }
    }

    @Test
    fun handBuiltNonDocumentNodeRendersAlone() {
        val document = MarkdownV2.defaultParser.parse("first\n\nsecond")!!
        val paragraph = document.firstChild!!
        val output = TelegramHtml.render(paragraph)
        assertEquals("first", output)
    }

    @Test
    fun sentinelShapedHrefRendersAsRealLink() {
        // The nested-anchor literalization is a type-level mark, not a URL string: a
        // href that literally spells the old sentinel is an ordinary link. Pre-fix the
        // closing </a> mistook it for the mark and left an unclosed <a> behind — output
        // Telegram rejects ("Unclosed tag")
        val output = TelegramHtml.render("<a href=\"nested-literal\">text</a>")
        assertEquals("<a href=\"nested-literal\">text</a>", output)
        assertTelegramHtmlParseable(output, "sentinelShapedHref")
    }

    @Test
    fun deformatDecodesAnchorHrefsExactlyOnce() {
        // CommonMark keeps a link destination literally (no entity decoding), so this
        // href really contains "&amp;": the render escapes it once more and the
        // de-format must decode exactly that one layer back — pre-fix the whole-string
        // decode ran over the already-decoded URL a second time and displayed "&"
        val rendered = TelegramHtml.render("[t](http://x?a=&amp;b=2)")
        assertEquals("<a href=\"http://x?a=&amp;amp;b=2\">t</a>", rendered)
        assertEquals("t (http://x?a=&amp;b=2)", deformatHtml(rendered))
    }

    @Test
    fun deformatKeepsMalformedTagBrackets() {
        // Pre-fix both angle brackets vanished ("a <1a> b" de-formatted to "a 1a b") —
        // the degradation must stay lossless like the unterminated-< case
        assertEquals("a <1a> b", deformatHtml("a <1a> b"))
    }

    // ---------- depth-cap flattening escapes ----------

    // Past MAX_RENDER_DEPTH a subtree flattens to plain text; pre-fix that text landed
    // in the HTML output unescaped, so a deep-enough structure containing '&'/'<b>'
    // produced output the Bot API rejects. Every fallback site escapes now — these
    // sweep the list-item, quote-child and inline-emphasis paths
    @Test
    fun depthCapListFlattenEscapesHtml() {
        val content =
            (0 until 106).joinToString("\n") { "  ".repeat(it) + "- L$it" } +
                "\n" + "  ".repeat(106) + "- text & <b>bold</b>\n"
        val output = TelegramHtml.render(content)
        // The plain-view flatten resolves the mapped tag pair the way the renderer
        // displays it (bold formatting, no tags), so the escaped text carries no markup
        assertTrue(output.contains("text &amp; bold"), "tag pair not resolved: ${output.takeLast(80)}")
        assertFalse(output.contains("<b>bold"), "unescaped tag survived: ${output.takeLast(80)}")
        assertTelegramHtmlParseable(output, "depthCapListFlatten")
    }

    @Test
    fun depthCapQuoteFlattenEscapesHtml() {
        val output = TelegramHtml.render(">".repeat(110) + " text & <b>bold</b>")
        // The plain-view flatten resolves the mapped tag pair the way the renderer
        // displays it (bold formatting, no tags), so the escaped text carries no markup
        assertTrue(output.contains("text &amp; bold"), "tag pair not resolved: ${output.takeLast(80)}")
        assertFalse(output.contains("<b>bold"), "unescaped tag survived: ${output.takeLast(80)}")
        assertTelegramHtmlParseable(output, "depthCapQuoteFlatten")
    }

    @Test
    fun depthCapInlineEmphasisFlattenEscapesHtml() {
        // 105 levels of Markdown-nested emphasis: past the inline cap the inner levels
        // flatten through the same escaped fallback
        val content = "*".repeat(210) + "text & <b>bold</b>" + "*".repeat(210)
        val output = TelegramHtml.render(content)
        // The plain-view flatten resolves the mapped tag pair the way the renderer
        // displays it (bold formatting, no tags), so the escaped text carries no markup
        assertTrue(output.contains("text &amp; bold"), "tag pair not resolved: ${output.takeLast(80)}")
        assertFalse(output.contains("<b>bold"), "unescaped tag survived: ${output.takeLast(80)}")
        assertTelegramHtmlParseable(output, "depthCapInlineEmphasisFlatten")
    }

    // ---------- block tags complete a still-open inline <code> (fourth audit round) ----------

    @Test
    fun blockQuoteCompletesOpenInlineCodeTag() {
        // Pre-fix the wrapper nested inside the open code entity — a nesting Telegram
        // rejects ("Pre and Code can't contain nested entities"); only the four
        // fence-wrapped kinds completed the tag
        val output = TelegramHtml.render("a <code>b\n> q")
        assertEquals("a <code>b</code>\n\n<blockquote>q</blockquote>", output)
        assertTelegramHtmlParseable(output, "blockquoteCompletesCode")
    }

    @Test
    fun listItemCompletesOpenInlineCodeTag() {
        // The list path missed the completion too: a blockquote or pre inside a list item
        // landed inside the code entity through the item's rendered body
        val output = TelegramHtml.render("a <code>b\n\n- item\n\n  ```\n  c\n  ```")
        assertEquals("a <code>b</code>\n\n• item\n\n  <pre>c</pre>", output)
        assertTelegramHtmlParseable(output, "listItemCompletesCode")
    }

    @Test
    fun headingCompletesOpenInlineCodeTag() {
        val output = TelegramHtml.render("x <code>y\n\n# H")
        assertEquals("x <code>y</code>\n\n# H", output)
        assertTelegramHtmlParseable(output, "headingCompletesCode")
    }

    // ---------- <pre> completes a still-open anchor ----------

    @Test
    fun preCompletesOpenAnchor() {
        // Pre-fix the <pre> landed inside the unclosed <a> — "Cannot be nested inside
        // other entities" per the entities documentation; a Markdown link never spans
        // blocks, so the HTML anchor must not either
        val output = TelegramHtml.render("x <a href=\"https://e.com/u\">y\n\n```\ncode\n```")
        assertEquals("x <a href=\"https://e.com/u\">y</a>\n\n<pre>code</pre>", output)
        assertTelegramHtmlParseable(output, "preCompletesAnchor")
    }

    @Test
    fun emphasisOpenedInsideAnchorCompletesWithIt() {
        // Everything opened inside the completed anchor closes with it — a stranded <b>
        // would cross the </a> boundary into crossed tags
        val output = TelegramHtml.render("x <a href=\"https://e.com/u\"><b>y\n\n```\nc\n```")
        assertEquals("x <a href=\"https://e.com/u\"><b>y</b></a>\n\n<pre>c</pre>", output)
        assertTelegramHtmlParseable(output, "emphasisCompletesWithAnchor")
    }

    // ---------- custom emoji via the tg://emoji image syntax ----------

    @Test
    fun customEmojiImageSyntaxRendersAsTgEmojiTag() {
        // The Bot API's MarkdownV2 custom emoji spelling renders as this format's native
        // form, mirroring the <tg-emoji> tag path
        val output = TelegramHtml.render("![👍](tg://emoji?id=5368324170671202286)")
        assertEquals("<tg-emoji emoji-id=\"5368324170671202286\">👍</tg-emoji>", output)
        assertTelegramHtmlParseable(output, "customEmojiImage")
    }

    @Test
    fun customEmojiCompoundFallbacksStayCustomEmojiHtml() {
        // The MarkdownV2 twin's compound-fallback pin on this format's tag spelling: HTML
        // escaping never touches a keycap base, so '#' and '*' arrive bare (the twin's
        // label carries them escaped) and the single-emoji check must read them as
        // keycap bases outright — pre-fix a bare "#️⃣" was rejected and the working
        // custom emoji degraded to plain text
        val fallbacks = listOf("😀", "👋🏽", "👨‍👩‍👧", "🇺🇸", "🏴󠁧󠁢󠁥󠁮󠁧󠁿", "1️⃣", "#️⃣", "*️⃣")
        for (fallback in fallbacks) {
            val expected = """<tg-emoji emoji-id="5">$fallback</tg-emoji>"""
            assertEquals(expected, TelegramHtml.render("![$fallback](tg://emoji?id=5)"), "fallback: ${'$'}fallback")
            assertEquals(
                expected,
                TelegramHtml.render("""<tg-emoji emoji-id="5">$fallback</tg-emoji>"""),
                "fallback: ${'$'}fallback",
            )
            assertTelegramHtmlParseable(expected, "compound fallback ${'$'}fallback")
        }
        // A backslash is literal content here, never an escape opener: "\1️⃣" is text
        // followed by a keycap — the wrapper tags drop, the fallback ships as plain text
        assertEquals("""\1️⃣""", TelegramHtml.render("![\\1️⃣](tg://emoji?id=5)"))
        assertEquals("""\1️⃣""", TelegramHtml.render("""<tg-emoji emoji-id="5">\1️⃣</tg-emoji>"""))
    }

    @Test
    fun customEmojiImageSyntaxInsideLinkDegradesToAlt() {
        // Telegram links cannot nest: inside a link only the alt text survives
        assertEquals(
            "<a href=\"https://e.com/\">x 👍 y</a>",
            TelegramHtml.render("[x ![👍](tg://emoji?id=5368324170671202286) y](https://e.com/)"),
        )
    }

    @Test
    fun customEmojiEmptyFallbackDegradesToTheBareUrl() {
        // An empty fallback is a blank label: the pair degrades to the bare URL — the
        // same trade the anchor paths and the MarkdownV2/entities twins make, so all
        // three formats show the same text (pre-fix the pair rewound to nothing here,
        // a zero-length-only divergence from the whitespace-only shape beside it)
        assertEquals("tg://emoji?id=5368324170671202286", TelegramHtml.render("![](tg://emoji?id=5368324170671202286)"))
    }

    // ---------- fence language stays inside the attribute grammar ----------

    @Test
    fun nonAsciiFenceLanguageDegradesToBarePre() {
        // The class attribute's grammar is the ASCII word set: a non-ASCII language drops
        // to a bare <pre> rather than an attribute the parse mode may reject (the
        // MarkdownV2 twin keeps Unicode languages on its fence line — no grammar there)
        val output = TelegramHtml.render("```日本語\ncode\n```")
        assertEquals("<pre>code</pre>", output)
        assertTelegramHtmlParseable(output, "nonAsciiFenceLanguage")
    }

    @Test
    fun asciiFenceLanguageStillCarries() {
        assertEquals(
            "<pre><code class=\"language-kotlin\">val x = 1</code></pre>",
            TelegramHtml.render("```kotlin\nval x = 1\n```"),
        )
    }

    // ---------- custom-emoji fallbacks with unclosed tags inside ----------

    @Test
    fun customEmojiFallbackClosesUnclosedAnchorsInsteadOfCrashing() {
        // An unclosed anchor inside the fallback used to pop under an unchecked cast —
        // a ClassCastException crashing the whole render. It now completes before the
        // emoji closes, literalized exactly the way the MarkdownV2 twin renders it
        // (links cannot nest inside a custom emoji). The literal text is no single
        // emoji, so the wrapper itself degrades away (the single-emoji validation the
        // MarkdownV2 twin has always run) — the anchor completion still happens first,
        // so no tag strands
        assertEquals(
            "&lt;a href=\"u\"&gt;x tail",
            TelegramHtml.render("""![<a href="u">x](tg://emoji?id=5) tail"""),
        )
        assertEquals(
            "&lt;a&gt;x tail",
            TelegramHtml.render("""![<a>x](tg://emoji?id=5) tail"""),
        )
    }

    @Test
    fun customEmojiFallbackClosesInlineTagsTightly() {
        // The unclosed <b> completes before </tg-emoji>, so the entity ends at the
        // image — the same tight close a balanced fallback gets, not one swallowing the
        // text that follows. The tagged fallback is no single emoji, so the wrapper
        // degrades and the bold's balanced pair ships alone — the MarkdownV2 twin's
        // exact output shape (`*x*` without the `![…]` opener)
        assertEquals(
            "<b>x</b> tail",
            TelegramHtml.render("![<b>x](tg://emoji?id=7) tail"),
        )
        assertEquals(
            "<b>x</b> tail",
            TelegramHtml.render("![<b>x</b>](tg://emoji?id=7) tail"),
        )
    }

    @Test
    fun anchorInsideCustomEmojiFallbackLiteralizes() {
        // The tag path twin: an <a> opened inside a <tg-emoji> fallback literalizes —
        // links cannot nest inside a custom emoji, the same degradation the MarkdownV2
        // twin makes (its emoji entries are anchors, so its linkEntityOpen reads true).
        // The literal text breaks the single-emoji fallback, so the wrapper drops too
        assertEquals(
            "&lt;a href=\"u\"&gt;x&lt;/a&gt;",
            TelegramHtml.render("""<tg-emoji emoji-id="5"><a href="u">x</a></tg-emoji>"""),
        )
    }

// ---------- the sixth audit round: empty entities, sentinel closers, emoji symmetry ----------

    @Test
    fun emptyFenceRendersNothing() {
        // An empty body would render the empty <pre></pre> pair — Telegram rejects
        // empty entities, and the entities twin drops the range (its length > 0 gate),
        // so the block renders to nothing, in quotes and list items alike
        assertEquals("", TelegramHtml.render("```\n```"))
        assertEquals("", TelegramHtml.render("> ```\n> ```"))
        assertEquals("", TelegramHtml.render("- ```\n  ```"))
    }

    @Test
    fun whitespaceOnlyEntityRewindsAtOutputTime() {
        // The output-time trimEnd strips the trailing separator whitespace an unclosed
        // tag's blank content sits behind, which the position-exact emptiness check
        // could not see — the pair completed into a literal empty entity
        // (<b></b>). Whitespace-only content reads as empty there and the opener
        // rewinds; mid-render the whitespace still counts (it sits between words)
        assertEquals("a", TelegramHtml.render("a <b>\n\n<!-- c -->"))
        assertEquals("x[^1]\n\n[^1]: note &amp;", TelegramHtml.render("x[^1]\n\n[^1]: note & <b>"))
        assertEquals("a<b> </b>c", TelegramHtml.render("a<b> </b>c"))
    }

    @Test
    fun legitimateCloserPopsZeroOutputSentinels() {
        // A merged tag or a href-less sentinel anchor emitted nothing, so a legitimate
        // closer reaches the emitting entry beneath them: a </code> behind an unclosed
        // in-code <a> or <b> used to escape literally, surfacing as visible text and
        // stranding the block's remainder inside the code entity
        assertEquals("<code>x</code>", TelegramHtml.render("<code><a href=\"v\">x</code>"))
        assertEquals("<code>x</code> tail", TelegramHtml.render("<code><b>x</code> tail"))
    }

    @Test
    fun nestedTgEmojiTagDegradesToItsFallbackText() {
        // A custom emoji counts as link-open (see linkEntityOpen), so an inner tag
        // drops and its fallback renders as plain text — the same degradation the
        // image path makes of an inner emoji (the tags used to nest). The mixed
        // fallback is no single emoji, so the outer wrapper degrades too — plain text
        // alone remains, the MarkdownV2 twin's exact output
        assertEquals(
            "abc",
            TelegramHtml.render("<tg-emoji emoji-id=\"1\">a<tg-emoji emoji-id=\"2\">b</tg-emoji>c</tg-emoji>"),
        )
    }

    @Test
    fun blankEmojiFallbackDegradesToTheBareUrl() {
        // Telegram requires the fallback: one that renders to no visible text degrades
        // to the bare escaped URL — the same trade the anchor paths make of a blank
        // label (the pair used to render as an entity over whitespace)
        assertEquals("tg://emoji?id=5368324170671202286", TelegramHtml.render("![ ](tg://emoji?id=5368324170671202286)"))
    }

    @Test
    fun fenceInfoFirstWordIsTheLanguage() {
        // CommonMark §4.5: the info string's first word is the language, the rest is
        // metadata — the words used to glue into the bogus language-rustignore
        assertEquals(
            "<pre><code class=\"language-rust\">code</code></pre>",
            TelegramHtml.render("```rust ignore\ncode\n```"),
        )
    }

    // ---------- the seventh audit round: post-rewind empty labels, quote-anchor completion, emoji code ----------

    @Test
    fun unclosedTagAsTheWholeLabelDegradesToBareUrl() {
        // The label's blank test must see the post-completion state: an unclosed inner
        // tag as the label's only content passes any earlier blank test on its opener's
        // strength, then rewinds to nothing at the completion and used to leave the
        // empty <a></a> pair Telegram rejects
        assertEquals("https://e.com", TelegramHtml.render("[<b>](https://e.com)"))
        assertEquals("https://e.com", TelegramHtml.render("[<code>](https://e.com)"))
        assertEquals("https://e.com", TelegramHtml.render("[<em>](https://e.com)"))
        assertEquals("https://e.com", TelegramHtml.render("[<strong>](https://e.com)"))
        assertEquals("https://e.com", TelegramHtml.render("[<u>](https://e.com)"))
        assertEquals("https://e.com", TelegramHtml.render("[<s>](https://e.com)"))
        assertEquals("https://e.com", TelegramHtml.render("[<tg-spoiler>](https://e.com)"))
        // The image anchor twin makes the same trade of its alt text
        assertEquals("https://e.com", TelegramHtml.render("![<b>](https://e.com)"))
        // Contrast: a matched empty pair already rewound during the label, and an
        // unclosed tag with content closes inside the label as before
        assertEquals("https://e.com", TelegramHtml.render("[<b></b>](https://e.com)"))
        assertEquals(
            "<a href=\"https://e.com\"><code>x</code></a>",
            TelegramHtml.render("[<code>x](https://e.com)"),
        )
        assertTelegramHtmlParseable(TelegramHtml.render("[<b>](https://e.com)"), "unclosedTagLabel")
    }

    @Test
    fun blockquoteCompletesOpenAnchor() {
        // The wrapper is a block-level entity like <pre>: an anchor left open across the
        // block boundary would put the blockquote inside the link entity — the same
        // "Cannot be nested inside other entities" the pre path completes against. The
        // quote's own orphan </a> stays visible escaped text, exactly as inside a pre
        val output = TelegramHtml.render("x <a href=\"https://e.com/u\">y\n\n> q</a>")
        assertEquals(
            "x <a href=\"https://e.com/u\">y</a>\n\n<blockquote>q&lt;/a&gt;</blockquote>",
            output,
        )
        assertTelegramHtmlParseable(output, "blockquoteCompletesAnchor")
    }

    @Test
    fun codeInsideCustomEmojiKeepsTheCodeTags() {
        // A code-bearing fallback is never a single emoji, so the tg-emoji wrapper
        // degrades — and the code tags pass through freely, the formatting surviving
        // the fallback's own degradation exactly as the MarkdownV2 twin keeps its `
        // markers and the entities twin keeps its CODE range (pre-fix the tags dropped
        // here, a display divergence between the formats)
        assertEquals(
            "<code>x</code>",
            TelegramHtml.render("<tg-emoji emoji-id=\"5\"><code>x</code></tg-emoji>"),
        )
        assertEquals(
            "<code>x</code>",
            TelegramHtml.render("<tg-emoji emoji-id=\"5\"><kbd>x</kbd></tg-emoji>"),
        )
        assertEquals("<code>x</code>", TelegramHtml.render("![`x`](tg://emoji?id=5)"))
        assertEquals(
            "a <code>x</code> b",
            TelegramHtml.render("<tg-emoji emoji-id=\"5\">a `x` b</tg-emoji>"),
        )
        assertTelegramHtmlParseable(
            TelegramHtml.render("<tg-emoji emoji-id=\"5\"><code>x</code></tg-emoji>"),
            "codeInsideCustomEmoji",
        )
    }

    @Test
    fun boldStaysFormattedInsideCustomEmoji() {
        // Only the code family degrades inside a custom emoji: the bold family is legal
        // there ("can contain and be part of any other entity"). The tagged fallback is
        // no single emoji, so the wrapper degrades — but the bold's own pair survives
        // intact, the MarkdownV2 twin's exact output (`*x*` with the `![` opener gone)
        assertEquals(
            "<b>x</b>",
            TelegramHtml.render("<tg-emoji emoji-id=\"5\"><b>x</b></tg-emoji>"),
        )
    }

    // ---------- the eighth audit round: emoji completions at block boundaries, output-time fallbacks, table pipes ----------

    @Test
    fun preCompletesOpenCustomEmojiTag() {
        // Pre-fix the block landed inside the unclosed <tg-emoji> — a pre/blockquote
        // nested in the custom-emoji fallback, the containment the anchor twin
        // completes (preCompletesOpenAnchor); linkEntityOpen already counts a real
        // custom emoji among its link entities, so the boundary treats it alike. The
        // fallback is a single emoji so the tag legitimately survives the completion —
        // and closes tightly at the cluster; a non-emoji fallback drops the wrapper
        // outright instead (the single-emoji validation)
        val fence = TelegramHtml.render("<tg-emoji emoji-id=\"5\">😀\n\n```\nc\n```")
        assertEquals("<tg-emoji emoji-id=\"5\">😀</tg-emoji>\n\n<pre>c</pre>", fence)
        assertTelegramHtmlParseable(fence, "preCompletesEmoji")
        val quote = TelegramHtml.render("<tg-emoji emoji-id=\"5\">😀\n> q")
        assertEquals("<tg-emoji emoji-id=\"5\">😀</tg-emoji>\n\n<blockquote>q</blockquote>", quote)
        assertTelegramHtmlParseable(quote, "blockquoteCompletesEmoji")
        val plain = TelegramHtml.render("<tg-emoji emoji-id=\"5\">x\n\n```\nc\n```")
        assertEquals("x\n\n<pre>c</pre>", plain)
        assertTelegramHtmlParseable(plain, "preCompletesEmojiPlainFallback")
    }

    @Test
    fun blankCustomEmojiFallbackAtOutputKeepsItsUrl() {
        // The output-time blank widening let the empty branch win over the URL
        // degradation and silently dropped the address (pre-fix: "a") — the anchor
        // twin keeps its bare URL at output (closeAnchor's blank label) and mid-render
        // ships it (blankEmojiFallbackDegradesToTheBareUrl); zero-length and
        // whitespace-only fallbacks degrade alike now, every format showing the URL
        assertEquals("a tg://emoji?id=5", TelegramHtml.render("a <tg-emoji emoji-id=\"5\"> <!-- c -->"))
    }

    @Test
    fun tableDegradeSubstitutesCellPipes() {
        // The pipe layout admits no escape sequence, and a bare pipe reads as a column
        // edge (a GFM "\|" cell escape lands here as a plain pipe) — the fullwidth
        // lookalike keeps the cell one column, re-measured so the alignment stays
        // exact (the MarkdownV2 and entities twins share the same table renderer)
        assertEquals(
            "<pre>| a｜b |\n| ---- |\n| c    |</pre>",
            TelegramHtml.render("| a\\|b |\n| --- |\n| c |"),
        )
    }

    // ---------- the ninth audit round: list boundaries and zero-output closers ----------

    @Test
    fun listItemPreCompletesOpenAnchor() {
        // Pre-fix renderList completed only code tags: items render through child
        // visitors, so the wrapper tags their blocks emit landed inside an anchor this
        // visitor still held open — the same "Cannot be nested inside other entities"
        // shape the direct blocks complete away
        val output = TelegramHtml.render("<a href=\"u\">x\n\n- item\n\n  ```\n  c\n  ```")
        assertEquals("<a href=\"u\">x</a>\n\n• item\n\n  <pre>c</pre>", output)
        assertTelegramHtmlParseable(output, "listItemPreCompletesAnchor")
    }

    @Test
    fun listItemQuoteCompletesOpenAnchor() {
        val output = TelegramHtml.render("<a href=\"u\">x\n\n- > quoted")
        assertEquals("<a href=\"u\">x</a>\n\n• <blockquote>quoted</blockquote>", output)
        assertTelegramHtmlParseable(output, "listItemQuoteCompletesAnchor")
    }

    @Test
    fun listItemPreCompletesOpenCustomEmojiTag() {
        // The tg-emoji twin of the anchor case: completeOpenInlineCodeAndAnchorTags
        // completes the emoji tag too, so the item's <pre> stays outside it. The
        // fallback is a single emoji, so the tag survives the completion
        val output = TelegramHtml.render("<tg-emoji emoji-id=\"5\">😀\n\n- item\n\n  ```\n  c\n  ```")
        assertEquals("<tg-emoji emoji-id=\"5\">😀</tg-emoji>\n\n• item\n\n  <pre>c</pre>", output)
        assertTelegramHtmlParseable(output, "listItemPreCompletesEmoji")
    }

    @Test
    fun anchorCloserPopsZeroOutputSentinels() {
        // </a> now shares the </code> path's zero-output probe: a merged tg-emoji (or
        // any merged tag) between the anchor and its closer emitted nothing, so the
        // closer reaches the anchor beneath it (pre-fix: "<a href=\"u\">xy&lt;/a&gt;tail</a>"
        // — stray visible text with the tail swallowed into the link)
        val output = TelegramHtml.render("<a href=\"u\">x<tg-emoji emoji-id=\"1\">y</a>tail")
        assertEquals("<a href=\"u\">xy</a>tail", output)
        assertTelegramHtmlParseable(output, "anchorCloserPopsSentinels")
    }

    @Test
    fun anchorCloserBehindRealCodeStaysLiteral() {
        // A REAL code entity — one that emitted its opener — blocks the closer:
        // popping through it would emit </a> inside the code's content, crossed tags.
        // Only the zero-output entries above never block (the pinned innermost-only
        // discipline; the merged inner <code> is exactly the entry the probe skips)
        val output = TelegramHtml.render("<a href=\"u\">x<code>a<code>b</a>tail")
        assertEquals("<a href=\"u\">x<code>ab&lt;/a&gt;tail</code></a>", output)
        assertTelegramHtmlParseable(output, "anchorCloserBehindRealCode")
    }

    @Test
    fun emojiCloserMatchesTheImageTwinTightly() {
        // </tg-emoji> draws the same boundary the image spelling (see visit(image))
        // always drew: everything opened inside the fallback completes first, then the
        // emoji closes. Pre-fix the closer went literal whenever anything sat on top —
        // including zero-output merged entries — and the two spellings of one construct
        // diverged. None of these fallbacks is a single emoji, so the wrapper degrades
        // — with the inner entries still completed first, their balanced pairs plain
        // to see in the output
        assertEquals(
            "&lt;a&gt;x tail",
            TelegramHtml.render("<tg-emoji emoji-id=\"5\"><a>x</tg-emoji> tail"),
        )
        assertEquals(
            "<code>x</code> tail",
            TelegramHtml.render("<tg-emoji emoji-id=\"5\"><code>x</tg-emoji> tail"),
        )
        assertEquals(
            "<b>x</b> tail",
            TelegramHtml.render("<tg-emoji emoji-id=\"7\"><b>x</tg-emoji> tail"),
        )
        // The tight close a single-emoji fallback keeps: the boundary completes the
        // unclosed bold inside the entity, the cluster alone wrapped
        assertEquals(
            "<tg-emoji emoji-id=\"7\">😀</tg-emoji> tail",
            TelegramHtml.render("<tg-emoji emoji-id=\"7\">😀<b></tg-emoji> tail"),
        )
    }

    // ---------- the re-audit round: same-type tags, the quote seam's empty inner ----------

    @Test
    fun sameTypeTagNestingDegradesToTheOuterEntity() {
        // Telegram bars same-type entities from nesting; the MarkdownV2 twin's flat
        // markers cannot express the shape (`*a*b*c*`) and the entities twin degrades
        // the inner range — the tag drops here too, the content continuing inside the
        // outer entity whose formatting already covers it (the display is identical)
        assertEquals("<b>abc</b>", TelegramHtml.render("<b>a<b>b</b>c</b>"))
        assertEquals("<i>ab</i>", TelegramHtml.render("<i>a<i>b</i></i>"))
        // Different types still nest freely
        assertEquals("<b>a<i>b</i></b>", TelegramHtml.render("<b>a<i>b</i></b>"))
    }

    // ---------- the eleventh audit round: blank footnote definitions, inner emphasis boundaries ----------

    @Test
    fun blankFootnoteDefinitionDropsEntirely() {
        // See EntityRenderTest.blankFootnoteDefinitionDropsEntirely: pre-fix the bare
        // escaped label fused with the next block's first line ("[^1]: B") while this
        // pipeline's own truncation and chunking entries spaced them apart — the
        // MarkdownV2 twin's blank-body guard now drops the definition everywhere
        assertEquals("A[^1]\n\nB", TelegramHtml.render("A[^1]\n\n[^1]:\n\nB"))
        assertEquals("A[^1]\n\npara", TelegramHtml.render("A[^1]\n\n[^1]: <!--c-->\n\npara"))
    }

    @Test
    fun sameTypeEmphasisCompletesUnclosedTagsAtTheInnerBoundary() {
        // See EntityRenderTest's twin: the unclosed <i> inside the degraded inner
        // strong completed at output time and italicized "c d"; it now closes at the
        // inner boundary, matching the MarkdownV2 render's `*a b _c_ d*`
        val rendered = TelegramHtml.render("**a **b <i>c** d**")
        assertEquals("<b>a b <i>c</i> d</b>", rendered)
        assertTelegramHtmlParseable(rendered, "sameTypeInnerBoundary")
    }

    @Test
    fun whitespaceFenceInsideAQuoteChunksToNothingInsteadOfCrashing() {
        // A quote child that renders visible HTML but carries no placeable text (a
        // whitespace-only fence) yields zero pieces at the inner seam — the tail
        // subList used to throw IllegalArgumentException, both before this round (the
        // final handoff) and at the new tail-packing line. The quote now renders
        // nothing, the full render's own all-blank-child skip (the MarkdownV2 twin
        // emits its bare ">" marker; the entities twin skips alike)
        assertEquals(emptyList<String>(), TelegramHtml.renderChunked("> ```\n>  \n> ```", 30))
        assertEquals(emptyList<String>(), TelegramHtml.renderChunked("> ```\n>  \n> ```", 36))
        // A longer whitespace fence sweeps the whole crash window
        for (limit in 30..75) {
            val content = "> ```\n> " + " ".repeat(40) + "\n> ```"
            for (piece in TelegramHtml.renderChunked(content, limit)) {
                assertTrue(piece.length <= limit, "over-limit piece at $limit")
                assertTelegramHtmlParseable(piece, "whitespaceFenceQuote")
            }
        }
    }

    // ---------- the twelfth audit round: footnote completions, quote-in-quote flattening ----------

    @Test
    fun footnoteHtmlBlockAfterUnclosedEmojiStaysParseable() {
        // Code, anchor and custom-emoji tags from an earlier block complete at the footnote
        // entry now — the children render straight into this visitor's buffer, and a
        // completion firing inside them rewound offsets the label/body blank check had
        // already recorded: the stale setLength cut the freshly emitted </pre> mid-tag
        // ("</p", the unsupported-tag 400). The entities twin completes the same set at
        // its footnote entry
        val output = TelegramHtml.render("x<tg-emoji emoji-id=\"5\">\n\n[^1]: <u>")
        assertEquals("xtg://emoji?id=5\n\n[^1]: <pre>&lt;u&gt;</pre>", output)
        assertTelegramHtmlParseable(output, "footnoteAfterUnclosedEmoji")
        // the unclosed-anchor twin of the same shape
        val anchor = TelegramHtml.render("x<a href=\"https://e.com\">\n\n[^1]: <u>")
        assertTelegramHtmlParseable(anchor, "footnoteAfterUnclosedAnchor")
    }

    @Test
    fun quoteBehindListItemInsideQuoteFlattensToOneWrapper() {
        // appendQuoteChildren flattens DIRECT quote children only; a quote behind list
        // structure inside another quote used to bring its own wrapper — the nested
        // blockquote entities Bot API formatting rules forbid (the library's own HTML
        // validator rejects the shape). Inside a quote the inner wrapper flattens into
        // the outer one, the same splice direct nesting takes
        val output = TelegramHtml.render("> - > inner")
        assertEquals("<blockquote>• inner</blockquote>", output)
        assertTelegramHtmlParseable(output, "quoteInListItemInQuote")
        // The flatten path keeps the wrapper path's block-level completion discipline: a
        // code entity an earlier block of the same item holds open completes before the
        // quote's paragraphs land — pre-fix the quote text rendered inside the code entity
        // and a tag the quote opened sat nested inside it ("<b> inside <code>", the 400)
        val afterCode = TelegramHtml.render("> - <code>x\n>   > <b>inner")
        assertTelegramHtmlParseable(afterCode, "quoteInListItemAfterCode")
        assertTrue(afterCode.indexOf("</code>") < afterCode.indexOf("<b>"), "the code entity swallowed the quote: $afterCode")
        // the expandable spelling flattens alike — one wrapper, the outermost form wins
        val expandable = TelegramHtml.render("<blockquote expandable>\n- > inner\n</blockquote>")
        assertTrue(expandable.count { it == '<' } <= 2, "nested wrapper survived: $expandable")
        assertTelegramHtmlParseable(expandable, "expandableQuoteInListItem")
    }

    @Test
    fun degradedLinkBehindHreflessSentinelKeepsItsDestinationHtml() {
        // See the MarkdownV2 twin's degradedLinkBehindHreflessSentinelKeepsItsDestination:
        // behind an unclosed href-less <a> an empty-label link ships its destination as
        // escaped text instead of dropping it
        assertEquals("x  y /x", TelegramHtml.render("x <a> y [](/x)"))
        assertTelegramHtmlParseable(TelegramHtml.render("x <a> y [](/x)"), "sentinelLinkDestinationHtml")

        // The degrade completes the label's own tags first, then rewinds the blank label
        // to the bare destination: the label's whitespace goes with it ("<b> </b> u"
        // pre-fix), while content around the label — the input's own bold space here —
        // is faithful output the degrade does not touch. The MarkdownV2 ("* *u") and
        // entities (" u" + BOLD) twins pin the same region discipline
        assertEquals("<b> </b>u", TelegramHtml.render("""<a><b> </b>[ ](u)</a>"""))
        assertEquals("<b> </b>u", TelegramHtml.render("""<a><b> </b>![ ](u)</a>"""))

        // An in-link tg-emoji in the sentinel's label counts as an open emoji for the
        // sentinel test, so the destination drops with the label; its closer emits
        // nothing and the href-less sentinel beneath is zero-output too, so the </a>
        // literalizes — escaped text here (the "</a\>" the MarkdownV2 twin ships; the
        // entities twin keeps the blank label's space, its text ships verbatim): the
        // same degrade decision all three twins make, each in its format's own
        // whitespace discipline
        val blocked = TelegramHtml.render("""<a><tg-emoji emoji-id="5">[ ](u)</a>""")
        assertEquals("&lt;/a&gt;", blocked)
        assertTelegramHtmlParseable(blocked, "sentinelEmojiBlocksDestinationHtml")

        // A tag opened INSIDE the degraded label completes before the rewind, so its
        // balanced tags resolve away with the blank label and the sentinel's closer
        // matches silently. Rewinding a still-open opener instead would cut the opener
        // and strand its closer outside the rewound range — "u&lt;/a&gt;" closed by a
        // </b> nothing opened, a tag pair Telegram rejects
        assertEquals("u", TelegramHtml.render("""<a>[<b> ](u)</a>"""))
        assertEquals("u", TelegramHtml.render("""<a>![<b> ](u)</a>"""))
        assertTelegramHtmlParseable(TelegramHtml.render("""<a>[<b> ](u)</a>"""), "sentinelInnerTagCompletionHtml")
    }
}
