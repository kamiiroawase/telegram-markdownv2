package io.github.kamiiroawase.markdownv2

// Shared helpers of the behavior-level test suites (exact-output assertions, nothing
// about internal structure)

internal val maxMessageLength = MarkdownV2.MAX_MESSAGE_LENGTH

private enum class Kind { BOLD, ITALIC, UNDERLINE, STRIKE, CODE, PRE, TEXTURL, BLOCKQUOTE, SPOILER, CUSTOM_EMOJI }

/**
 * Asserts [output] is a message tdlib's parse_markdown_v2 — the parser the Bot API
 * actually runs — accepts: a faithful port of its accept/reject decisions, so every
 * 400 it would answer with fails here. The rules, in the source's own terms:
 *
 * - a backslash followed by any char 1..126 is an escape pair, consumed wherever it
 *   appears;
 * - outside code entities the reserved set is "_*[]()~`>#+-=|{}.!" plus newline: a
 *   reserved char must open or close the entity the parser's stack expects, else the
 *   message draws "Character 'x' is reserved"; inside code/pre the set narrows to the
 *   backtick;
 * - "_" pairs by context: it closes an italic only when the next char is not "_", and
 *   "__" is one underline unit — glued underscore markers re-pair into shapes the
 *   parser leaves unterminated ("Can't find end of the entity");
 * - "||" opens a spoiler entity and the next "||" closes it (a lone "|" draws the
 *   reserved-character error);
 * - "!" reserved unless it opens the custom emoji shape "![" — whose entity closes at
 *   "]" with the same "](url)" tail scan a link takes;
 * - ">" may open a quote only while can_start_blockquote holds: set at message start
 *   and by an unescaped newline, cleared by any ordinary character, untouched by the
 *   reserved markers and CR;
 * - a newline inside a quote ends any open entity unless the next char is ">" — the
 *   one exception being the expandability mark: a spoiler that opened in the last two
 *   characters of the quote's final line closes there and the quote ships as
 *   expandable_blockquote (the same rule tdlib's parse_markdown_v2 applies, at a
 *   newline and at end of input alike);
 * - a link's "](url)" tail is scanned by a dedicated loop that stops at the unescaped
 *   ")";
 * - the input may not end with an open entity.
 *
 * Every render, truncation and chunk piece must pass here.
 */
internal fun assertTelegramParseable(
    output: String,
    context: String,
) {
    val stack = ArrayDeque<Kind>()
    var haveBlockquote = false
    var canStart = true
    var index = 0
    // Input index where the open SPOILER's "||" began, or -1 — the expandability mark is
    // read from a spoiler whose opener sits exactly two bytes before a quote-ending
    // newline (three, with \r between, the CRLF variant tdlib also takes)
    var spoilerMarkIndex = -1

    // The NUL past-the-end read of std::string's operator[] — past-the-end looks like
    // U+0000, which matches none of the marker comparisons below
    fun at(i: Int): Char = if (i < output.length) output[i] else '\u0000'

    fun isSpace(c: Char): Boolean = c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\u000B' || c == '\u000C'
    while (index < output.length) {
        val c = output[index]
        if (c == '\\' && at(index + 1).code in 1..126) {
            canStart = at(index + 1) == '\n'
            index += 2
            continue
        }
        // The expandable blockquote opener: "**" at a line-start position gluing onto a
        // ">" — the asterisks are the expandable flag, the ">" opens the quote the
        // regular marker path below handles (only a quote's FIRST line carries them;
        // continuation lines are ordinary ">" lines, and a quote directly followed by
        // another "**>" line ends at that newline, the separator the official example
        // documents as an empty bold entity). Unambiguous at a line start: a bold
        // opener's '>' content always escapes, so bare "**>" there is necessarily the
        // flag
        if (c == '*' && canStart && at(index + 1) == '*' && at(index + 2) == '>') {
            index += 2
            continue
        }
        val top = stack.lastOrNull()
        val reserved =
            when (top) {
                Kind.CODE, Kind.PRE -> {
                    c == '`'
                }

                else -> {
                    c == '_' || c == '*' || c == '[' || c == ']' || c == '(' || c == ')' ||
                        c == '~' || c == '`' || c == '>' || c == '#' || c == '+' || c == '-' ||
                        c == '=' || c == '|' || c == '{' || c == '}' || c == '.' || c == '!' || c == '\n'
                }
            }
        if (!reserved) {
            if (c != '\r' && c.code !in 0xDC00..0xDFFF) canStart = false
            index++
            continue
        }
        val isEnd =
            when {
                stack.isEmpty() -> false
                haveBlockquote && c == '\n' && (index + 1 >= output.length || output[index + 1] != '>') -> true
                top == Kind.BOLD -> c == '*'
                top == Kind.ITALIC -> c == '_' && at(index + 1) != '_'
                top == Kind.CODE -> c == '`'
                top == Kind.PRE -> c == '`' && at(index + 1) == '`' && at(index + 2) == '`'
                top == Kind.TEXTURL -> c == ']'
                top == Kind.UNDERLINE -> c == '_' && at(index + 1) == '_'
                top == Kind.STRIKE -> c == '~'
                top == Kind.SPOILER -> c == '|' && at(index + 1) == '|'
                top == Kind.CUSTOM_EMOJI -> c == ']'
                else -> false // BLOCKQUOTE never ends at its own marker
            }
        if (isEnd) {
            // The expandability mark: a spoiler that opened in the last two bytes before
            // this quote-ending newline closes there and the quote ships expandable —
            // tdlib's one ExpandableBlockQuote assignment. The blockquote must sit
            // directly beneath (the mark is the quote's own trailing shape)
            if (c == '\n' && top == Kind.SPOILER) {
                val markHere =
                    spoilerMarkIndex == index - 2 ||
                        (spoilerMarkIndex == index - 3 && index > 0 && output[index - 1] == '\r')
                if (markHere && stack.size >= 2 && stack[stack.size - 2] == Kind.BLOCKQUOTE) {
                    stack.removeLast() // the mark's spoiler
                    stack.removeLast() // the blockquote closes with it (tdlib's ExpandableBlockQuote branch)
                    spoilerMarkIndex = -1
                    haveBlockquote = false
                    canStart = true
                    index++
                    continue
                }
            }
            if (c == '\n' && top != Kind.BLOCKQUOTE) {
                throw AssertionError("newline inside a quote ends a $top entity ($context): $output")
            }
            when (top) {
                Kind.UNDERLINE -> {
                    index++
                }

                Kind.SPOILER -> {
                    index++
                    spoilerMarkIndex = -1
                }

                Kind.PRE -> {
                    index += 2
                }

                Kind.TEXTURL, Kind.CUSTOM_EMOJI -> {
                    if (at(index + 1) == '(') {
                        var j = index + 2
                        while (j < output.length && output[j] != ')') {
                            if (output[j] == '\\' && at(j + 1).code in 1..126) j += 2 else j++
                        }
                        if (j >= output.length) {
                            throw AssertionError("unterminated link URL ($context): $output")
                        }
                        index = j
                    }
                }

                Kind.BLOCKQUOTE -> {
                    haveBlockquote = false
                    canStart = true
                }

                else -> {}
            }
            stack.removeLast()
            index++
            continue
        }
        // begin-of-entity path
        when (c) {
            '_' -> {
                if (at(index + 1) == '_') {
                    stack.addLast(Kind.UNDERLINE)
                    index += 2
                } else {
                    stack.addLast(Kind.ITALIC)
                    index++
                }
            }

            '*' -> {
                stack.addLast(Kind.BOLD)
                index++
            }

            '~' -> {
                stack.addLast(Kind.STRIKE)
                index++
            }

            '[' -> {
                stack.addLast(Kind.TEXTURL)
                index++
            }

            '!' -> {
                if (at(index + 1) == '[') {
                    stack.addLast(Kind.CUSTOM_EMOJI)
                    index += 2
                } else {
                    throw AssertionError(
                        "Character '!' is reserved and must be escaped ($context): $output",
                    )
                }
            }

            '|' -> {
                if (at(index + 1) == '|') {
                    spoilerMarkIndex = index
                    stack.addLast(Kind.SPOILER)
                    index += 2
                } else {
                    throw AssertionError(
                        "Character '|' is reserved and must be escaped ($context): $output",
                    )
                }
            }

            '`' -> {
                if (at(index + 1) == '`' && at(index + 2) == '`') {
                    index += 3
                    var langEnd = index
                    while (langEnd < output.length && !isSpace(output[langEnd]) && output[langEnd] != '`') langEnd++
                    if (langEnd != index && langEnd < output.length && output[langEnd] != '`') index = langEnd
                    if (index < output.length && (output[index] == '\n' || output[index] == '\r')) {
                        if (at(index + 1) != output[index] && (at(index + 1) == '\n' || at(index + 1) == '\r')) {
                            index += 2
                        } else {
                            index++
                        }
                    }
                    stack.addLast(Kind.PRE)
                } else {
                    stack.addLast(Kind.CODE)
                    index++
                }
            }

            '\n' -> {
                canStart = true
                index++
            }

            '>' -> {
                if (canStart) {
                    if (!haveBlockquote) {
                        stack.addLast(Kind.BLOCKQUOTE)
                        haveBlockquote = true
                    }
                    index++
                } else {
                    throw AssertionError(
                        "Character '>' is reserved and must be escaped ($context): $output",
                    )
                }
            }

            else -> {
                throw AssertionError(
                    "Character '$c' is reserved and must be escaped ($context): $output",
                )
            }
        }
    }
    // EOF: a trailing blockquote closes here; anything else open is an error. The one
    // exception mirrors tdlib's end-of-input arm — a spoiler that opened in the last two
    // bytes of the message closes as the expandability mark and the quote ships expandable
    if (haveBlockquote && stack.isNotEmpty() && stack.last() == Kind.SPOILER &&
        (
            spoilerMarkIndex == output.length - 2 ||
                (spoilerMarkIndex == output.length - 3 && output[output.length - 1] == '\r')
        )
    ) {
        stack.removeLast()
        spoilerMarkIndex = -1
    }
    if (haveBlockquote && stack.isNotEmpty() && stack.last() == Kind.BLOCKQUOTE) stack.removeLast()
    if (stack.isNotEmpty()) {
        throw AssertionError("Can't find end of the ${stack.last()} entity ($context): $output")
    }
}

/** Resolves the library's escape sequences (\ + special char); a lone backslash stays. */
internal fun removeEscapes(text: String): String =
    buildString {
        var index = 0
        while (index < text.length) {
            if (text[index] == '\\' && index + 1 < text.length) {
                append(text[index + 1])
                index += 2
            } else {
                append(text[index])
                index++
            }
        }
    }

// The tag set Telegram's HTML parse mode documents support for — tdlib's parse_html
// start-tag table verbatim (no <br>: the server answers "Unsupported start tag" for it,
// which is why this library emits a plain newline instead of the tag)
private val HTML_SUPPORTED_TAGS =
    setOf("b", "strong", "i", "em", "s", "strike", "del", "u", "ins", "code", "pre", "a", "blockquote", "tg-spoiler", "tg-emoji", "span")

private val HTML_ENTITY = Regex("^&(amp|lt|gt|quot|#[0-9]+|#[xX][0-9a-fA-F]+);")

/**
 * Asserts [output] is a message tdlib's HTML parser — the parser the Bot API runs with
 * parse_mode = HTML — accepts, for the subset this library emits. The rules:
 *
 * - text never contains a bare `<` or `>` and every `&` opens a well-formed entity the
 *   parser resolves (the five named forms this renderer emits, plus numeric references);
 * - only documented tags appear, and they nest properly: a closing tag matches the
 *   innermost open one, and nothing is left open at the end;
 * - `<a>` carries a non-empty href, never nests inside another link, and its label is
 *   not blank (Telegram rejects empty link entities);
 * - `<tg-emoji>` carries a numeric emoji-id;
 * - `<pre>` holds text and at most one language-marked `<code>` wrapper (the shape
 *   Telegram's own examples document), and code never nests a second code level.
 *
 * Every HTML render, truncation and chunk piece must pass here.
 */
internal fun assertTelegramHtmlParseable(
    output: String,
    context: String,
) {
    fun fail(message: String): Nothing = throw AssertionError("$message ($context): $output")

    val stack = ArrayDeque<String>()
    // Links cannot nest, so at most one anchor is ever open — one flag suffices
    var anchorHasText = false
    var index = 0
    while (index < output.length) {
        val char = output[index]
        when (char) {
            '<' -> {
                val end = output.indexOf('>', index + 1)
                if (end == -1) fail("unterminated tag")
                val inner = output.substring(index + 1, end)
                if (inner.isEmpty()) fail("empty tag")
                val closing = inner[0] == '/'
                val body = if (closing) inner.substring(1) else inner
                val name = body.takeWhile { it.isLetterOrDigit() || it == '-' }
                if (name.isEmpty() || !name[0].isLetter()) fail("malformed tag name in <$inner>")
                val attrs = body.substring(name.length)
                val tag = name.lowercase()
                if (tag !in HTML_SUPPORTED_TAGS) fail("unsupported tag <$name>")
                if (tag == "br") {
                    index = end + 1
                    continue
                }
                val top = stack.lastOrNull()
                if (!closing) {
                    // The content restrictions bind openings only: a closing tag against
                    // its own match on top of the stack is exactly the legal close
                    if (top == "code") fail("<$tag> inside <code>")
                    if (top == "pre" && tag != "code") fail("<$tag> inside <pre>")
                    if (tag == "code" && "code" in stack) fail("nested code")
                    if (tag == "pre" && "pre" in stack) fail("nested pre")
                    // Officially "blockquote and expandable_blockquote entities can't be
                    // nested" — a wrapper inside a wrapper is the forbidden shape (the
                    // MarkdownV2 port below makes no such check: its glued ">>" markers
                    // are that format's pinned, documented deviation)
                    if (tag == "blockquote" && "blockquote" in stack) fail("nested blockquote entities")
                    // A pre or blockquote is a block-level entity: inside an open anchor,
                    // tg-emoji or inline code it is the "Cannot be nested inside other
                    // entities" shape Telegram rejects — the completions before every
                    // block-emitting site keep it unreachable
                    if ((tag == "pre" || tag == "blockquote") &&
                        ("a" in stack || "tg-emoji" in stack || "code" in stack)
                    ) {
                        fail(
                            "<$tag> inside <${if ("a" in stack) {
                                "a"
                            } else if ("tg-emoji" in stack) {
                                "tg-emoji"
                            } else {
                                "code"
                            }}>",
                        )
                    }
                    if (tag == "code" && top == "pre" && !attrs.matches(Regex("^ class=\"language-[\\w+#-]*\"$"))) {
                        fail("code inside pre must carry the language class")
                    }
                    if (tag == "a") {
                        if ("a" in stack) fail("nested link entities")
                        if (!attrs.matches(Regex("^ href=\".+\"$"))) fail("anchor without a non-empty href")
                    }
                    if (tag == "tg-emoji" && !attrs.matches(Regex("^ emoji-id=\"\\d+\"$"))) {
                        fail("tg-emoji without a numeric emoji-id")
                    }
                    if (tag != "a" && tag != "code" && tag != "tg-emoji" && attrs.isNotBlank()) {
                        // The one documented blockquote attribute: the expandable flag
                        // (the parser of Telegram's own examples accepts exactly this
                        // spelling and nothing else on the wrapper)
                        if (!(tag == "blockquote" && attrs.matches(Regex("^ expandable$")))) {
                            fail("unexpected attributes on <$tag>")
                        }
                    }
                    stack.addLast(tag)
                } else {
                    if (top != tag) fail("</$tag> closes <$top>")
                    if (tag == "a") {
                        if (!anchorHasText) fail("empty link label")
                        anchorHasText = false
                    }
                    stack.removeLast()
                }
                index = end + 1
            }

            '>' -> {
                fail("bare '>' in text")
            }

            '&' -> {
                val match = HTML_ENTITY.find(output.substring(index)) ?: fail("bare or malformed entity")
                // the reference resolves to a visible character — a label made of entities
                // ("&amp;") is not an empty one
                anchorHasText = true
                index += match.value.length
            }

            else -> {
                if (!char.isWhitespace()) anchorHasText = true
                index++
            }
        }
    }
    if (stack.isNotEmpty()) fail("unclosed <${stack.last()}>")
}

// Structured shapes for the limit-sweep invariant tests: every shrink/seam path (the four
// fence-wrapped kinds, lists and nesting, quotes, headings, paragraph inline nodes,
// surrogate pairs) at a range of limits. The exact-output tests pin hand-picked lengths;
// the budget arithmetic only breaks at specific boundary lengths, which a sweep crosses.
internal fun sweepContents(): List<String> =
    buildList {
        add("```\nabcdefghij\nklmnopqrst\nuvwx\n```")
        add("    indented code aaaa\n    more lines bbbb\n    third cccc")
        add("| h1 | h2 |\n| --- | --- |\n| aaaa | bbbb |\n| cccc | dddd |")
        add(
            "- aaaa bbbb cccc dddd\n" +
                "- eeee ffff gggg\n" +
                "  - hhhh iiii jjjj kkkk\n" +
                "    - llll mmmm\n" +
                "- second top",
        )
        add("1. item with a long body " + "word ".repeat(12) + "\n2. short\n3. " + "more ".repeat(15))
        add("> quote line one\n> quote line two\n>\n> - quoted item one\n> - quoted item two")
        // The expandable quote spelling: the "**" first-line lead must ride every seam
        // the string formats make, the wrapper/budget arithmetic must count the wider
        // HTML tag, and the entities ranges must keep their own type per piece
        add("<blockquote expandable>\nquoted aaaa bbbb\nmore quote cccc dddd eeee ffff\n</blockquote>")
        add("<blockquote expandable>\n<blockquote>\ninner aaaa bbbb\n</blockquote>\nouter cccc dddd eeee ffff gggg hhhh\n</blockquote>")
        // Top-level nested quotes with enough body to force truncation and chunking
        // splits: every seam must flatten them into a single wrapper level exactly like
        // the full render — Bot API formatting rules say blockquote entities can't nest
        // (see assertTelegramHtmlParseable's rule)
        add("> > inner aaaa bbbb\n>\n> outer cccc dddd eeee ffff gggg hhhh iiii jjjj kkkk llll")
        add("> > " + "quote ".repeat(30))
        // A quoted list item holding a fenced code block: the fence opens behind the
        // item marker and closes behind the continuation indent, so every seam's fence
        // pairing must see through list structure — a bare "```" line-start read
        // strands openers and closers on different chunks; the ordered twin crosses the
        // escaped-dot marker shape
        add("> - ```\n>   code aaaa\n>   code bbbb\n>   code cccc\n>   ```")
        add("> 1. ```\n>    code dddd\n>    code eeee\n>    ```")
        // Quotes inside list items degrade (their '>' markers cannot sit at a line start
        // behind list structure), so the sweep also crosses the degradation's budget
        // arithmetic: multi-paragraph, fenced and nested-quote bodies
        add("- quoted aaaa bbbb\n- > cccc dddd eeee\n- > > ffff gggg")
        add("1. > aaaa bbbb cccc\n2. > ```\n   > code eeee\n   > ```")
        add("> | h1 | h2 |\n> | --- | --- |\n> | aaaa | bbbb |\n> | cccc | dddd |")
        // A quoted paragraph whose inline formatting crosses its soft break: the quote seam's
        // per-line split must keep the entity whole (flatten the piece) — pre-fix both halves
        // shipped as unterminated entities Telegram rejects
        add("> *span aaaa bbbb\n> ends cccc dddd*")
        add("> [span aaaa\n> ends](https://e.com/eeee) tail ffff")
        // A quote reached behind list structure INSIDE another quote: the HTML wrapper
        // pair cannot nest, so the full render degrades the inner quote to its
        // paragraphs, and every chunking/truncation seam that re-renders the flattened
        // children must carry that context — a seam that dropped it shipped
        // <blockquote> nested inside the wrapper, the entity nesting the Bot API bars
        // (the MarkdownV2 and entities twins degrade or flatten by structure and are
        // unaffected; their sweeps cross the same shapes for the budget arithmetic).
        // A SHORT list child beside a long sibling: the quote must split, yet the list
        // fits a piece whole — the direct-placement path that consumes the seam's own
        // child render (an oversized child re-renders through its own seam instead) —
        // in both placements, first in a piece and behind an earlier sibling
        add("> - > aaaa bbbb\n>\n> cccc dddd eeee ffff gggg hhhh iiii jjjj kkkk llll mmmm")
        add("> cccc dddd eeee ffff gggg hhhh iiii jjjj kkkk llll mmmm\n>\n> - > aaaa bbbb")
        // An oversized list child: its own seam re-renders the items (fenced quote body
        // inside one of them)
        add("> 1. > aaaa bbbb cccc\n> 2. > ```\n>    > code eeee\n>    > ```\n> 3. > dddd")
        // The footnote spelling is the one route the truncation seam takes into
        // shrinkHtml's quote branch (chunking flattens footnote bodies to text)
        add("> [^1]:\n>     > aaaa bbbb cccc dddd eeee ffff gggg hhhh iiii jjjj kkkk llll")
        add("- | h1 | h2 |\n  | --- | --- |\n  | aaaa | bbbb |\n  | cccc | dddd |\n- tail")
        add("# " + "heading ".repeat(20))
        // Empty headings: no line group ever glues onto the marker lead, so the sweep
        // crosses the limit below the escaped hashes' length where the lead must flatten
        add("###")
        add("######")
        // A blank-bodied item is skipped by every rendering path alike
        add("- aaaa\n-\n- bbbb")
        // A heading whose only content renders to nothing: the marker lead is the whole
        // visible output (platform-independent twin of the gated comment shape)
        add("###### ![]()")
        add("para **bold** text [link](https://example.com/path) `code` more text to push length")
        add("😀😀😀 *bold 😀* `code 😀` [😀 link](https://example.com/x)")
        add("<div>\nblock html content\nmore html\n</div>")
        add("###### <!-- c -->")
        // Glued underscore-family emphasis degrades (Visitor.atUnderscoreGlue): sibling
        // tags, nested tags and empty pairs, so the sweep crosses those degradation
        // budgets alongside the plain shapes
        add("<i>aaaa</i><i>bbbb</i> cccc <u>dddd</u><u>eeee</u>")
        add("<u>aaaa<i>bbbb</i></u> cccc <i></i> dddd")
        // The promoted input extensions: task lists, footnotes, autolinks — every sweep
        // suite crosses their budget arithmetic alongside the plain shapes
        add("- [ ] aaaa bbbb\n- [x] cccc dddd")
        add("note[^1]\n\n[^1]: aaaa bbbb cccc dddd eeee ffff")
        add("see https://e.com/aaaa?bbb=cccc dddd [explicit](https://e.com/eeee)")
        // Same-type tag nesting degrades in every format (Telegram bars same-type
        // entities from nesting) — the sweeps cross the degradation's budget paths
        add("<b>a<b>bbbb</b>c</b> <i>x<i>yyyy</i></i>")
        // The custom emoji spellings' degradation tiers: the blank fallback's bare
        // URL, and the not-one-emoji fallback's plain text
        add("![ ](tg://emoji?id=5368324170671202286) tail words to push the length out")
    }

/**
 * Asserts [piece] is an entities-protocol message the Bot API accepts as-is: every
 * range sits inside the text with positive length, never splits a surrogate pair, and
 * carries exactly the fields its type requires (text_link a non-empty url, custom_emoji
 * a numeric id, nothing else carrying either). Overlapping ranges must nest by
 * containment — crossing ranges are the one shape tdlib rejects outright — and the
 * nesting obeys the type-level containment discipline: pre and code contain nothing,
 * block-level ranges sit inside no other entity, and links and custom emoji never nest
 * in each other (a blockquote inside a blockquote is the one documented exemption).
 *
 * Every entities render, truncation and chunk piece must pass here.
 */
internal fun assertEntitiesValid(
    piece: EntityText,
    context: String,
) {
    fun fail(message: String): Nothing = throw AssertionError("$message ($context): $piece")

    // A boundary lands between the halves of a surrogate pair when the char before it
    // is a high surrogate and the char at it a low one
    fun boundarySafe(position: Int) {
        if (position > 0 && position < piece.text.length) {
            val before = piece.text[position - 1]
            val at = piece.text[position]
            if (before.isHighSurrogate() && at.isLowSurrogate()) {
                fail("range boundary at $position splits a surrogate pair")
            }
        }
    }

    for (entity in piece.entities) {
        if (entity.offset < 0) fail("negative offset: $entity")
        if (entity.length <= 0) fail("non-positive length: $entity")
        if (entity.offset + entity.length > piece.text.length) {
            fail("range beyond text (text is ${piece.text.length}): $entity")
        }
        if (entity.type == MessageEntityType.TEXT_LINK) {
            if (entity.url.isNullOrEmpty()) fail("text_link without a url: $entity")
        } else if (entity.url != null) {
            fail("url on a ${entity.type.wireName} entity: $entity")
        }
        if (entity.type == MessageEntityType.CUSTOM_EMOJI) {
            if (entity.customEmojiId.isNullOrEmpty()) fail("custom_emoji without an id: $entity")
            if (!entity.customEmojiId.all { it.isDigit() }) fail("non-numeric custom_emoji_id: $entity")
        } else if (entity.customEmojiId != null) {
            fail("custom_emoji_id on a ${entity.type.wireName} entity: $entity")
        }
        boundarySafe(entity.offset)
        boundarySafe(entity.offset + entity.length)
    }

    // Overlap must be containment, never crossing
    for (i in piece.entities.indices) {
        for (j in i + 1 until piece.entities.size) {
            val a = piece.entities[i]
            val b = piece.entities[j]
            val aEnd = a.offset + a.length
            val bEnd = b.offset + b.length
            val overlaps = a.offset < bEnd && b.offset < aEnd
            val aContainsB = a.offset <= b.offset && bEnd <= aEnd
            val bContainsA = b.offset <= a.offset && aEnd <= bEnd
            if (overlaps && !aContainsB && !bContainsA) {
                fail("crossing ranges: $a vs $b")
            }
        }
    }

    // Close order — the documented EntityText contract: a range strictly containing a
    // later one is the container, so it must come AFTER its nested ranges, never before.
    // Identical ranges (the nested-quote deviation) contain each other non-strictly and
    // pass in either order
    for (i in piece.entities.indices) {
        for (j in i + 1 until piece.entities.size) {
            val a = piece.entities[i]
            val b = piece.entities[j]
            val aEnd = a.offset + a.length
            val bEnd = b.offset + b.length
            val aStrictlyContainsB =
                a.offset <= b.offset && bEnd <= aEnd && (a.offset < b.offset || aEnd > bEnd)
            if (aStrictlyContainsB) {
                fail("close order violated: $a (at $i) strictly contains later $b (at $j)")
            }
        }
    }

    // Type-level containment — the discipline every pipeline ships (crossing ranges above
    // catch only the geometry): "pre and code entities can't contain other entities";
    // block-level ranges (pre, blockquote) sit inside no other entity ("Cannot be nested
    // inside other entities"); links never nest; a custom emoji holds exactly its one
    // emoji, so nothing of link or code shape sits inside it ("all other entities can't
    // contain each other"); and same-type formatting never nests ("entities can't be
    // nested inside entities of the same type" — the string twins' flat markers cannot
    // express the shape, and the entities pipeline degrades the inner tag into the
    // outer range). The one documented exemption: a blockquote inside a blockquote (the
    // nested-quote deviation the server repairs silently); formatting ranges span
    // freely (the pinned bold-over-pre containment), and a code span inside a
    // text_link label is the shipped label-with-code shape
    fun containmentViolation(
        inner: MessageEntityType,
        outer: MessageEntityType,
    ): String? {
        if (outer == MessageEntityType.CODE || outer == MessageEntityType.PRE) {
            return "$outer containing $inner"
        }
        return when (inner) {
            MessageEntityType.PRE, MessageEntityType.BLOCKQUOTE, MessageEntityType.EXPANDABLE_BLOCKQUOTE -> {
                if (outer == MessageEntityType.TEXT_LINK || outer == MessageEntityType.CUSTOM_EMOJI) {
                    "$inner inside $outer"
                } else {
                    null
                }
            }

            MessageEntityType.TEXT_LINK, MessageEntityType.CUSTOM_EMOJI -> {
                if (outer == MessageEntityType.TEXT_LINK || outer == MessageEntityType.CUSTOM_EMOJI) {
                    "$inner inside $outer"
                } else {
                    null
                }
            }

            MessageEntityType.CODE -> {
                if (outer == MessageEntityType.CUSTOM_EMOJI) {
                    "code inside custom_emoji"
                } else {
                    null
                }
            }

            else -> {
                if (inner == outer) {
                    "$inner inside $outer"
                } else {
                    null
                }
            }
        }
    }

    for (i in piece.entities.indices) {
        for (j in i + 1 until piece.entities.size) {
            val a = piece.entities[i]
            val b = piece.entities[j]
            val aEnd = a.offset + a.length
            val bEnd = b.offset + b.length
            val aStrictlyContainsB =
                a.offset <= b.offset && bEnd <= aEnd && (a.offset < b.offset || aEnd > bEnd)
            val bStrictlyContainsA =
                b.offset <= a.offset && aEnd <= bEnd && (b.offset < a.offset || bEnd > aEnd)
            if (aStrictlyContainsB) {
                containmentViolation(b.type, a.type)?.let { fail("$it: $a strictly contains $b") }
            }
            if (bStrictlyContainsA) {
                containmentViolation(a.type, b.type)?.let { fail("$it: $b strictly contains $a") }
            }
        }
    }
}
