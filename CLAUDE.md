# CLAUDE.md

ThirdMind: side process + knowledge store for a Logseq graph. Spec:
`design/knowos-via-logseq.md`. Persistence is Tunamelt
(`checkouts/tunamelt` symlink; `lein install` in `../tunamelt` so it resolves).
Claude calls go through ellum (`com.hyperphor/ellum`, `../ellum`; `lein install` it).

## Build & Test

```bash
lein test
lein run /opt/mt/repos/ammdi     # real graph; treat it as read-only
lein watch /opt/mt/repos/ammdi   # side process; Ctrl-C to stop
lein watch | lein serve | lein times   # with no args: graph, db, port etc. from config/ammdi.edn,
                                       # a gitignored link to /opt/mt/repos/ammdi/thirdmind.edn
lein site build demo/config.edn  # the demo graph → target/demo-site
lein site build config/x.edn     # with :repo "<dir>" in place of :graph: a site from its markdown files
lein site status config/x.edn    # (a :repo config) files its guides.json doesn't cover; skill: skills/repo-site
lein blyg publish [--dry-run]    # #blyg items → the site repo's blyg dir (settings: config :blygger)
lein blyg push                   # commit + push only that dir
lein blyg mention                # webmentions for stubs now live
lein blyg preview                # #blyg items → target/blyg-preview.html (reads the db only)
lein site published [--list]     # the published set; `lein site why <page>` shows how a page is reached
lein site build [--out dir]      # sync the db, render the site (default :build-dir; refuses the live dir)
lein site build --no-sync --live # into the live dir (:output-dir); the release build
lein site push [message]         # commit + push only the live site dir (untracks stale-case names)
lein site leaks [dir]            # hidden-block leak check over built pages (default the live dir)
```

## Layout

```
src/clj/hyperphor/thirdmind/
  parse.clj   — line-based Logseq markdown parser (names, properties, outline, refs)
  ingest.clj  — parsed graph → Tunamelt page/block/file objects; ref/alias resolution;
                update-file! (incremental, one file) and new-tags
  config.clj  — per-graph config (demo/config.edn; yours in config/, gitignored): :graph :db :port :write? :site {...} :blygger {...};
                site-settings (site and blyg both read :site)
  core.clj    — -main: fresh db, ingest, report; outline, most-referenced
  search.clj  — `lein search`: t/search (FTS) hits grouped into pages
  watch.clj   — `lein watch [--write]`: poll graph, sync changed files, run tag handlers,
                (with --write) actions: detectors over each file's diff, and (with
                :blygger :auto-publish?) blyg publish + push once #blyg edits go quiet
  graph_write.clj — the only graph write path: wait for quiet, re-find block by content, atomic write
  smart_url.clj   — bare URL newly typed → [title](url)
  identity.clj    — block identity: match a page's old blocks to new by content
                    (`lein replay-ids <repo>` scores it on git history)
  ids.clj         — ThirdMind block ids (:tmid on block objects), in <db>.ids.db, which
                    rebuilds keep; one record per graph file, orphaned when the file goes
  blyg/content.clj — #blyg block → content_md / content_html (site links, privacy)
  blyg/wire.clj    — protocol 0.3 wire format (ids, hash, versions, tombstones, pins, JSON, feed);
                     pure: `surface` returns {path text}
  blyg/publish.clj — the publisher: #blyg blocks → state entries (by :tmid) → versions
  blyg/pages.clj   — archive and permalink HTML, filled into the live pages as templates
  blyg/remote.clj  — reply targets fetched (snapshots); webmentions sent
  blyg/cli.clj     — `lein blyg preview | publish | diff | push | mention | parity`
  site/include.clj — what the site publishes: goddinpotty's entry/exit walk over the db
  site/render.clj  — published pages → HTML in goddinpotty's markup, search index, Index and Map
                     pages, graphs/map.json; build! writes only changes
  site/files.clj   — local files that published file: links reach (crawling HTML/CSS refs), copied
                     into linked-files/ in their own layout; absolute links made relative
  site/repo.clj    — a site from a repo of markdown files (config :repo, no db; design/repo-man.md):
                     page per .md, directory pages, file refs linked, same search/Index/Map;
                     with :guides (JSON an LLM writes: guides + a kind/summary per file) Guides pages
  site/onefile.clj — a built site as one HTML file (:site :one-file): pages, files, search data in a
                     gzipped payload; resources/site/onefile.js shows pages by the URL's hash
resources/site/map.js — client-side page and site maps (Vega) over graphs/map.json
skills/repo-site/ — Claude Code skill (linked from ~/.claude/skills): a doc site for any repo, guides.json
                    written by reading its docs; config template, guides format, docs.css
  site/cli.clj     — `lein site published | why | build | push | leaks` (design/static-site.md)
  ask_claude.clj  — `… #AskClaude` / `#AskClaudePage` → answer nested under a #AskClaude wrapper (claude.clj: API)
test/resources/graph — fixture graph covering parser edge cases
demo/graph — demo graph for the README: one page per site feature; demo/config.edn
```

## Rules

- Every page URI goes through `ingest/page-key`; never build one by hand.
- Watcher tests copy the fixture graph to a temp dir.
- The real graph is read-only except for `lein watch --write` actions (through graph_write.clj),
  and `lein blyg publish`'s state files in the ammdi repo (`.thirdmind-blyg-state.edn`,
  `.thirdmind-ids.edn`). The site's fetch caches (`.thirdmind-twin-pages.edn`,
  `.thirdmind-tweets.edn`) live there too, read only. Settings for site and blyg are in the
  config's `:site` (`config/site-settings`); nothing reads goddinpotty's repo.
