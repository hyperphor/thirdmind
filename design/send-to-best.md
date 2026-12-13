# Send to best page

Status: proposal, nothing implemented. 2026-12-12. Builds on `send-to.md`.

## Goal

`#SendToBest` works like `#SendTo [[Page]]`, except that ThirdMind picks the destination. The block
(and its children) moves to the chosen page's `## Incoming` section, and a link to it is left behind
on the source page.

Detection and the move itself are the same as for `#SendTo`. The only new part is the **picker**:
block in, page name out.

## What ThirdMind already has

- **Full-text search.** Tunamelt keeps an SQLite FTS5 index over every page and block.
  `search/search` groups block hits by page and ranks pages by how many blocks match.
- **Refs.** Ingest stores each block's resolved `:refs`, so the block's own links and its source
  page's links are free.
- **Graph size.** ammdi has 2,933 pages. All their titles come to about 57 KB, roughly 15k tokens,
  which fits easily in one prompt.
- **LLM calls.** `ask_claude.clj` builds outline prompts and calls Claude through ellum.

No vector db is needed to start.

## Picker

### 1. Candidates (no LLM)

About 20 pages, merged from:

- **FTS.** An `OR` query over the block's words and its children's words, run with `:raw? true`,
  scoring each page by the summed bm25 of its block hits. Tunamelt's default `fts-query` ANDs every
  word as a prefix, so a whole block used as the query will almost always match nothing. Drop
  stopwords and very short words, quote each word, and join them with `OR`.
- **Refs.** Pages the block links to, and pages its source page links to.
- **Titles.** Page titles (and aliases) that appear in the block's text.

Exclude the source page, journal pages, and command-tag pages (`SendTo`, `AskClaude`, …).

### 2. Choice (one Claude call)

The prompt holds:

- the block with its children, its parent block, and the source page's name;
- for each candidate: the title plus its first few lines, or its top FTS snippet;
- optionally, the full title list, so Claude can pick a page that isn't a candidate.

Claude replies with one page name, or `none`. The reply is checked against the graph's page names
(through `ingest/page-key`). An unknown name or `none` means no move, and the reason is logged.

### Cheapest first test

Skip step 1: send the block plus all 2,933 titles and let Claude choose. That's one call of about
15k tokens, and it shows how good the choices are before any retrieval code exists. It fails on
pages with vague names, which is what the candidates' snippets fix.

## Leaving a link behind

The source block is replaced by a one-line stub, `Sent to [[Page]]`, at the same position. If the
block has an `id::`, it keeps it, so `((refs))` to the moved block still resolve.

Show the choice on the stub, so a misfiling is visible and easy to fix by hand.

## Detection and move

Same as `send-to.md`. A block tagged `#SendToBest` is pending until it moves, and the in-flight set
stops it from being picked twice. The picker runs before the destination-then-source writes through
`graph_write`. An LLM call adds a few seconds on top of the 10–20 s quiet wait.

`#SendToBest` could also be a bare `#SendTo` with no destination. A separate tag is clearer and
keeps a forgotten `[[ref]]` from triggering an LLM call.

## If FTS isn't good enough

Add embeddings only if the candidates keep missing the right page, for example when a block uses
different words than the page does:

- Embed each page (title plus first N blocks) during ingest, re-embedding only changed pages.
- Store the vectors in Tunamelt alongside the page objects.
- Use brute-force cosine similarity. At 3k pages that's instant, so there's still no vector db.

Embeddings would replace or add to the FTS step. The Claude call stays.

## Code

- `send_to_best.clj`: `candidates` (FTS, refs, titles), `pick` (prompt, ellum call, validation).
- `send_to.clj`: move takes a destination from either a tag argument or `pick`, and can leave a stub.
- `watch.clj`: a `"send-to-best"` entry in `default-actions`.
- Tests: `candidates` against the fixture graph's FTS index. `pick` with a stubbed ellum response,
  including an unknown name and `none`.

## Open questions

- Should `pick` ever create a new page, or only choose an existing one?
- Stub text: `Sent to [[Page]]`, a `((ref))` to the moved block, or both?
- Is the pick log on the stub enough, or does it need a page of its own?
- Should a confidence threshold make it ask instead of moving (for example, by adding a
  `#SendTo [[Page]]?` suggestion for you to confirm)?
