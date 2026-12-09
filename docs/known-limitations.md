# Module telegram-markdownv2

Kotlin Multiplatform library that converts CommonMark (incl. GFM tables and strikethrough) into Telegram MarkdownV2, HTML or the entities protocol, with structure-preserving truncation and lossless chunking for over-length content. The [README](https://github.com/kamiiroawase/telegram-markdownv2#readme) holds the usage guide; this page holds the complete list of known limitations. [中文版](https://github.com/kamiiroawase/telegram-markdownv2/blob/main/docs/known-limitations.zh-CN.md)

## Known limitations

The README lists the five that matter most. This is the full list, grouped by area, with the exact edge cases.

### Telegram's own limits

- A single message carries at most 100 formatting ranges (a server-side cap — extras are dropped silently at send time); chunking splits by characters only, not by range count

### Degraded output

- MarkdownV2 is not plain Markdown: `__` is underline, not bold; don't post-process rendered output as ordinary Markdown
- The HTML side still degrades block-level input HTML (`<div>` and friends) to escaped text inside a `<pre>` instead of passing it through; the one exception is the block-level `<blockquote>` / `<blockquote expandable>` (the open tag on its own line, the closing tag the block's last line, the content parsed as inline Markdown) — it maps to a real block quote: the MarkdownV2 side emits the `**>` line marker (the `**` on the first line only, separating the quote from whatever precedes it) plus the **`||` expandability mark ending the last line** (tdlib reads `expandable_blockquote` from a `||` closing the quote's final line — without it the whole quote ships as a regular one), the HTML side the `<blockquote>` / `<blockquote expandable>` wrappers, the entities side `blockquote` / `expandable_blockquote` entities; chunking carries the `||` on the last piece (its width is reserved ahead), truncation ships a regular quote when it cannot fit (the smaller loss); nested quotes flatten by each format's existing rules, and the entities side keeps its known quote-in-quote overlap (below); the `render(document)` overloads rewrite nothing on a caller-supplied AST, so the spelling applies to the string entry points the library parses itself
- A code block inside a list item: the continuation indent (aligned to the list marker's width) lands inside the pre entity, so all three formats display the code lines with indentation noise and differ from each other (the MarkdownV2 side prefixes every line with marker-width spaces; the HTML/entities sides indent continuation lines only) — the pinned trade-off when list continuity and code-block validity can't both hold

### Input parsing

- Parser differences vs commonmark-java: weaker HTML block detection (`<!-- -->`, `<!DOCTYPE>` treated as inline paragraph content); a closing HTML tag inside emphasis (the `</b>` in `*a<b>x</b>*`) is not recognized as inline HTML
- The upstream task-list and autolink extensions post-process with recursive tree walks that stack-overflow on deeply nested input (measured on mingwX64 at a 1500-level quote chain) — the default set installs this library's behavior-matched iterative stand-ins (internal implementations emitting the same node types); the official footnotes extension has no such recursion and is used as-is

### Chunking and truncation

- MarkdownV2 chunking: an oversized quoted piece whose inline formatting crosses one of its line breaks (an emphasis, link or code span straddling a soft break) flattens to quoted escaped text — per-line halves would ship unterminated entities Telegram rejects; formatting drops, every character stays
- Chunking has three whitespace-only exceptions to no-character-loss: pending blank lines drop when a code-block seam fires before real content joins them (top or middle alike), a whitespace-only code line longer than the per-chunk budget drops whole, and an all-whitespace flattened piece drops because the server rejects blank messages — everything lost is whitespace Telegram would never display, or would reject the whole message for
- Chunking has one structural-marker exception on top: only at a limit too small to hold a structural marker plus one escape unit (a tiny custom maxLength) do the list marker ("• ", "10. ") or heading hashes yield to the body text — body text itself never drops; at slightly larger limits an oversized first inline node flattens with the marker kept (formatting degrades, the marker survives, the text stays); an expandable quote's first-line "**" flag belongs to the same family — it rides the first piece whenever it fits and yields at the tiny limits (all three formats yield there alike)

### Entities output

- Entities chunking re-renders the blocks on each side of a seam independently, so an unclosed inline HTML tag can degrade differently per piece than it does in the full render (a literalized closing tag visible in one piece where the full render folds it into a range; a blank-label link degrading to its bare URL in a piece where the full render extends the range to the end of the text). Every piece is valid on its own and shows exactly what Telegram displays for it — the same trade family as the string formats' "pathological HTML pairs spanning nodes degrade to literal closers"
- The entities side emits nested blockquote ranges for a quote inside a quote (`> > x`) — the Bot API formatting rules say blockquote entities can't nest, but the server repairs this silently at send time (the inner range drops) and the message delivers; consumers that strictly validate the raw entity array need to deduplicate themselves

### Deep nesting and performance

- Quote/list/inline-emphasis nesting beyond 100 levels flattens to plain text (stack safety on pathological input); flattened consecutive blocks join with no separator, so deeply nested content can render as run-together words. Chunking and truncation apply the same cap — an oversized quoted chain past the depth flattens to quoted plain text instead of recursing per level
- Pathologically deep nesting spends its time in the upstream parser: a multi-thousand-level nested list (~4MB input) takes seconds end to end, ~90% of it inside commonmark-kotlin parsing; services accepting untrusted input should cap input size themselves
- Over-length content renders fully first, then shrinks (two passes); the shrink retry loop is worst-case O(n²) — negligible at the default 4096 limit
