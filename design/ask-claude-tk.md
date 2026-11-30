# #AskClaude answers as TK output in the blyg

Status: proposal, nothing implemented. 2026-11-29. Builds on
[ask-claude-tags.md](ask-claude-tags.md) (`#AskedClaude` for answers).

## Problem

When a `#blyg` item contains an `#AskClaude` block, the publisher handles Claude's answer two ways
at once:

- `content_html` shows the answer in a closed `<details class="ask-claude">` under the prompt
  (`content/item-hiccup`).
- `content_md` leaves it out, because `content/body-children` returns nothing for an
  `#AskClaude` block. All that's left in the markdown is the prompt and a `[#AskClaude](…)` tag
  link.

So readers see text that `content_hash` doesn't cover, and nothing tells them it was generated.
Both are problems under protocol 0.4: the hash should cover exactly what readers read (§5.7), and
a publisher that knows a span is machine-generated SHOULD disclose it.

The live blyg today has 11 items whose own text includes an answer, all fragments. For example,
`0kjm7tynrjqgn29a91pvapr20j` has 105 bytes of markdown and 2111 bytes of HTML. Another 10 items
show an answer only because they transclude one of those 11.

## What the protocol offers: TK

In the blygger spec, TK ("to come") is generation at authoring time, and it comes in two layers:

- **The authoring grammar is studio-private.** In blygger-studio it's
  `[TK]instruction[=]output[/TK]`, and none of it reaches the wire (tk-core-plan §1–2). The
  instruction stays private, and readers only ever see the output.
- **The wire carries output plus provenance** (protocol-v0.4 §5.7):
  - The output is ordinary markdown in `content_md`, with no markers.
  - An optional top-level `generated` array has one entry per generated span:
    `{"sources": […], "model": "…", "at": "…"}`.
    - `sources` names the items the generator drew on, and may be `[]` ("no sources declared").
    - `model` and `at` are RECOMMENDED.
    - An entry never carries the instruction text.
  - In `content_html`, each span is wrapped in `<div class="blyg-tk-gen">` (or a `<span>` for
    inline output). The class name is a permanent wire token.
  - Pins carry their version's `generated` array.
  - Rule 7: text generated outside the studio, such as pasted from a chat app, is disclosed the
    same way, with whatever is known.

`#AskClaude` already has the TK shape. The prompt is the instruction, and the answer is what
follows `[=]`. Logseq (or Tine) is our studio and the graph is the working copy, so the mapping
only concerns what the publisher emits.

## Design

### Mapping

| Graph | Wire |
|---|---|
| Block with `#AskClaude`: the prompt | The author's own text, published as now |
| The answer wrapper (`#AskedClaude` after migration; the bare `#AskClaude` wrapper or the prompt's children before) and the blocks under it | One generated span: markdown in `content_md`, `<div class="blyg-tk-gen">` in `content_html`, one `generated[]` entry |
| A hand label for pasted AI text (`#AskedClaude (really chatgpt)`) | The same: a span whose entry has no `model`, unless the block says which |

The prompt stays visible. In this graph the question is part of what the author wrote and
published, not hidden studio state. Rule 2 forbids instruction text only *inside the `generated`
array*, and the entry won't carry the prompt. The cost is that the item shows how the answer was
asked for, which TK would hide. I think that's right for AMMDI, where the exchange is the point.
The other choice is listed under open questions.

### `content_md`

`body-children` stops dropping answer subtrees, and `item-md` renders the answer as paragraphs
after the prompt, like any other children. The `[#AskClaude](…)` tag link is left out of both
markdown and HTML, because the `blyg-tk-gen` wrapper now does that job.

### `content_html`

The answer becomes `<div class="blyg-tk-gen">…</div>`, inside the `<details>` if we keep the
fold:

```html
<details class="ask-claude"><summary>…prompt…</summary>
  <div class="blyg-tk-gen"><ul class="claude">…answer…</ul></div></details>
```

The fold is presentation, and the protocol leaves presentation to the client. If an answer
contains a block ref or embed of a published item that renders as a `blyg-transclusion`
blockquote, the wrapper has to be closed before it and reopened after (§5.7). Answers don't do
that today, so the first version can refuse to publish such an item and say why, rather than
split wrappers.

### `generated[]`

There is one entry per answer, in document order. Each entry has these fields:

- **`sources`**: `[]` to begin with. The prompt sent to Claude is the outline of the block's
  tree, or the whole page (`ask_claude/prompt`). Naming the published blyg items inside that
  scope, at the versions they had when Claude was asked, would be accurate, but we don't record
  those versions at ask time. `[]` is honest ("no sources declared"). Real sources are a later
  step: see open questions.
- **`model`**: the wrapper block's `model::` property when it has one. `answer-lines` should
  start writing `model:: claude-opus-5-5`, the model `claude/ask` actually used, on the wrapper
  it creates. Older answers have no record of the model, so their entries leave the field out.
- **`at`**: the wrapper's `asked::` property, which `answer-lines` should also write (ISO 8601).
  If it's missing, use the wrapper block's `:created` time, which `lein times` derives from git
  blame of the graph (`times.clj`). If neither exists, leave the field out.

Wire changes (`blyg/wire.clj`): entries gain `:generated`, and `item-json` and `pin-json` emit it
when it's non-empty and omit it otherwise. A withdrawal never carries it (rule 4).

### Versions

Under the rule that a version bumps only when the source text changes (`publish/advance`), adding
the answer to `content_md` changes the source text of the 11 items. Each gets a new version, and
each thread that pins one gets a version noting "Revised a part.", so 21 bumps in all. That is
correct, since readers will now get the answer in the markdown, but it's worth publishing as a
single, deliberate run.

After that, the text inside an answer counts like any other text. A provenance change on its own,
such as `model::` added by hand to an old wrapper, refreshes the current version in place, the
way re-linking does.

### The static site

The site shows answers as a hover lozenge (`site/render.clj`, `hover-tags`). That doesn't need to
change, but adding `blyg-tk-gen` to the popup body would mark generated text the same way in both
places. Defining the class is cheap: `thirdmind-site.css` can give it a faint left rule. Any such
styling should come with the §5.7 caveat that the disclosure is the publisher's own claim and
can't be verified.

## Order

1. Land [ask-claude-tags.md](ask-claude-tags.md)'s code and migration first, or at least its
   `#AskedClaude` wrapper predicate. One test for "this block is generated output" is easier to
   carry onto the wire than today's three cases.
2. `answer-lines` writes the `model::` and `asked::` properties.
3. `content.clj` puts the answer in `content_md`, wraps it in the HTML and collects the
   `generated` entries; `wire.clj` emits them; `publish.clj` stores them on entries.
4. Tests:
   - an item with an answer has the answer in its markdown, one `blyg-tk-gen` div, and one
     `generated` entry carrying `model` and `at` when the wrapper has them;
   - a pin carries the `generated` array;
   - a label gets an entry with no model;
   - a `model::` change alone doesn't bump the version.
5. `lein blyg publish --dry-run`, expecting 21 bumps; then publish and push.

## Open questions

- **Hide the prompt?** True TK would publish only the answer. We could leave the prompt out of
  the item and keep it in the graph. I'd keep it, since the exchange is what the post is about,
  but it's the author's call, and it could be per block (a `#tk` tag on the prompt?).
- **Sources.** Should `ask_claude` record, when it asks, which published blyg items (and
  versions) were in the prompt's scope, so `sources` can name them? Rule 9 would then have
  remote sources send `source` mentions. None of our sources are remote yet.
- **Labels without a model.** "really chatgpt" names a product, not a model id. Should we put
  `model:: chatgpt` on those by hand, or leave them out?
- **Answers to answers.** A follow-up `#AskClaude` inside an answer produces nested generated
  spans, and TK forbids nesting. The simplest rule: the innermost answer is its own span, the
  outer span's wrapper is closed around it, and each gets its own entry.
