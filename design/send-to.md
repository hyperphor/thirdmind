# Send to page

Status: proposal, nothing implemented. 2026-12-12.

## Goal

One gesture files a block onto another page. Mark a block, name a page, and the block (with its
children) ends up at the end of that page under an `# Incoming` heading, which is created if the
page lacks one. The page is created too if it doesn't exist.

The cheapest working path is a ThirdMind action triggered by a `#SendTo [[Page]]` tag. It needs
no change to Tine or Logseq, works from any device that edits the graph (phone included), and
reuses ThirdMind's `graph_write` and action runner. An interactive "click, pick a page" command
in Tine needs a Tine fork and can come later, if typing the tag turns out to be the annoying part.

## Paths

| Path | How it works | Interactive picker | Undo | Effort | Main cost |
|---|---|---|---|---|---|
| A. ThirdMind action (recommended) | `lein watch --write` sees a block carrying `#SendTo [[Page]]` and moves its subtree to `Page` through `graph_write` | No: you type the tag; `[[` autocomplete picks the page | git (ammdi's autosave) | Small: one action plus a subtree-move helper | 10–20 s delay; needs the watcher running with `:write?` |
| B. A + an editor shortcut | A Tine slash command or template (or a Logseq one) that just types `#SendTo [[` | Half: the command types the tag, autocomplete does the rest | git | A + a few lines | Tine plugins need a `.wasm` even for one inserted string |
| C. Tine fork | Built-in "Send to…" in the block menu, palette and `/Send to`, using Tine's own cross-page move and quick switcher | Yes | Ctrl+Z, one step | ~1–2 days with tests | Keeping a fork rebased on a fast-moving repo; Tine only |
| D. Pagent | A `PAgents/SendTo` page whose prompt says "move blocks tagged #SendTo"; the launchd daemon runs it with `claude -p` | No | git | Small once the Pagent daemon exists | An LLM doing a deterministic edit: slower (15 min cadence), costs per run, can get it wrong |
| E. No code | Tag the block `#[[Page]]`; it shows in Page's Linked References | No | n/a | None | The block doesn't move |

The Tine plugin API (0.3) can't do the move itself: a plugin may only rewrite the block it was
invoked on, can't open a picker, and can't write to another page (`docs/plugins/README.md` in the
Tine repo). It can, however, contribute a slash command that inserts text, which is all B needs.

## The ThirdMind action

### Syntax

`#SendTo [[Page]]` anywhere in the block, with the destination being the first page reference
after the tag. Alternatives considered:

| Syntax | For | Against |
|---|---|---|
| `#SendTo [[Page]]` (chosen) | Reads naturally; `[[` gives page autocomplete in both editors | The parser must pick the ref after the tag, not some other link in the block |
| `#[[SendTo/Page]]` | One ref carries both command and argument | Makes a `SendTo/...` stub page per destination; ugly to type |
| `send-to:: [[Page]]` | Explicit, structured | Not a tag, so it misses the tag-handler path; properties are fiddly to type |

### Detection

Level-triggered, as proposed for `#AskClaude` in `ask-claude-tags.md`: any block that carries
`#SendTo` is pending, since a successful move removes it from the source file. This makes the
action safe across watcher restarts and tag edits, with none of the "is it new?" questions of
`ingest/new-tags`. Use the existing in-flight set so a block isn't moved twice while its write
waits for quiet.

Blocks inside an `#AskedClaude` answer, and a block whose only page reference is `SendTo`, are
skipped. A block with `#SendTo` and no destination is a no-op that is logged (or, later, the
agentic version below).

### Act

1. **Read the subtree.** `graph_write/snapshot` the source file, `find-block` by content, and take
   the block's lines through the end of its subtree. Today's `block-end` stops at the next bullet,
   so this needs a `subtree-end` (the next bullet at the same or shallower indent).
2. **Rewrite the first line.** Remove `#SendTo [[Page]]`. Optionally add `from:: [[Source page]]`.
3. **Write the destination first.** `rewrite!` the destination file: find a root block whose text
   is `Incoming` with any heading level, case-insensitive, or append `- ## Incoming` at the end.
   Re-indent the subtree one level under it, using the destination file's `indent-unit`, and
   append it as Incoming's last child. If the page has no file, create one under `pages/` using
   Logseq's file-name encoding (`:file/name-format :triple-lowbar`). A journal title such as
   `[[Dec 12th, 2026]]` resolves to its `journals/` file.
4. **Then remove the source.** `rewrite!` the source file, re-finding the block by content and
   refusing if the file changed.

Destination before source means a failure in between leaves the block in both places, never in
neither. The same rule Tine follows for its own cross-page moves.

A block with an `id::` keeps it, so `((refs))` to it keep resolving. ThirdMind's tmid follows the
block via content matching (the blyg's rekey logic already handles cross-page moves).

### Living with Tine (and Logseq)

- Both editors watch files and reload outside edits. Tine runs its watcher in poll mode and
  flags a save conflict if a page it holds unsaved edits for changes on disk. The 8 s quiet wait
  in `graph_write` makes that rare, since the source page was just edited and is usually idle by
  then.
- The editor's own undo doesn't cover the move. git is the undo, as for `#AskClaude`.
- Delay is settle (2 s) plus quiet (8 s) per file, so roughly 10–20 s from typing to moved.

### Code

- `send_to.clj`: `triggers` (level-based, over the diff's new blocks), `move!` (steps above).
- `graph_write.clj`: `subtree-end`, `create-page-file!`, and a helper to re-indent lines.
- `watch.clj`: a `"send-to"` entry in `default-actions`; README and GLOSSARY lines.
- Tests in `actions_test` against copies of the fixture graph: existing vs new page, existing vs
  missing Incoming, nested children, tab vs space indent, journal destination, source changed
  during the quiet wait.

## Tags as commands

ThirdMind's actions only respond to tags, and that's fine here: a tag with an argument is a
command line written into the graph. `#AskClaude`, `#FetchTitles` and `#SendTo` all fit
"command tag, optional page argument". If more of these appear, a small registry
(`{tag {:arg :page-ref :act f}}`) and a config list would replace one-off detectors, as
`design/TODO.md` already wants for configurable `#AskGPT`-style tags.

The editor side then needs only one thing: a way to type the tag quickly. In Logseq that's a
template or a `registerSlashCommand` in logseq-claude; in Tine, a template, or a minimal plugin
whose slash command inserts `#SendTo [[`. Whether Tine opens page autocomplete after a
plugin-inserted `[[` is untested.

## Where Pagents fit

A Pagent is the wrong tool for the plain move: the edit is deterministic, and handing it to
`claude -p` on a 15-minute schedule adds cost, delay and a chance of error.

(The watcher-action version of this, `#SendToBest`, is in `send-to-best.md`.)

A Pagent does fit the fuzzy variant: a bare `#SendTo` (or `#FileThis`) with no destination,
where Claude picks the page. The Pagent page would hold the filing instructions ("project notes go
to the project page, reading notes to the book's page…") and log each decision under `## Log`, so
misfilings are visible and correctable on the page. It could also run the ThirdMind action's move
code instead of editing files itself, keeping one write path.

## Behavior choices

Defaults in bold.

| Choice | Options |
|---|---|
| Original block | **Move** · copy · move and leave a `((ref))` behind |
| Incoming marker | **`## Incoming` heading** · plain `Incoming` block · `#Incoming` tag (makes every Incoming section show on the Incoming page) · configurable text |
| Position of Incoming | **Last root block**, reusing an existing one anywhere at root |
| Order inside Incoming | **Append (oldest first)** · prepend (newest first) |
| Provenance | **None** · `from:: [[source]]` · a date |
| Missing destination | **Create the page** · refuse and log |

## Open questions

- Move, copy, or move and leave a ref behind?
- `## Incoming` heading or `#Incoming` tag?
- Is the 10–20 s delay acceptable, or is that the reason to do the Tine fork (path C)?
- Should the bare-`#SendTo` "Claude picks the page" variant be part of v1?
- Where does #DefineAgent come in? It isn't in ThirdMind's code or design notes.
