# Feature request: open a single Markdown file, using a repo as the graph

**Tine version:** 0.10.0-beta.2 (macOS)

## What I want to do

I keep design notes as Markdown inside code repositories (for example `design/ravi-prep.md` in a Clojure project). I'd like to run one command from a terminal or editor and have Tine open that file as a page, with the rest of the repo's Markdown available as the graph around it:

```bash
tine open ~/repos/birdbrain/design/ravi-prep.md
```

If the repo isn't a graph yet, Tine should treat the repo root as the graph, or offer to make it one.

## What happens today

- `tine open <GRAPH>` takes a graph folder. There's no way to name a file, and no way to say which page to show once the graph is open.
- The read commands find a graph by walking up to the nearest `logseq/config.edn`. `open` doesn't do this, and a repo usually has no `logseq/` folder anyway.
- Tine already reads a plain folder as a graph. `tine doctor` on the repo root found 105 pages and wrote nothing, so most of the work is already there. Two things stop it from being useful on a repo:
  - **Page names collide.** Pages are named from the file's base name, so the repo's 11 `README.md` files (top level, `design/nl2sql-architectures/`, `resources/rdf/`, vendored data, and so on) all claim the page `readme`, and `doctor` exits 1.
  - **Repo directories get scanned.** Without a `config.edn`, `node_modules/`, `target/`, checked-in datasets and vendored repos are read as pages. `:hidden` can exclude them, but only once a `config.edn` exists.
- The app bundle declares the `tine:` URL scheme but no document types (`CFBundleDocumentTypes`), so macOS doesn't offer Tine under Open With for `.md` files.

## Suggested extensions

Roughly in priority order. The first two cover my case; the rest make it work outside the terminal.

1. **`tine open FILE`.** When the argument is a file, find its graph the same way the read commands do (`--graph`, then `TINE_GRAPH`, then the nearest `logseq/config.edn` above the file), open that graph, and go to the page for that file. Address the page by path, not by name, so collisions don't matter. If a window already has that graph open, open the page in it as a new tab.

2. **Fallback when no graph encloses the file.** Something like `--root git|dir|ask`:
   - `git`: use the top of the enclosing git work tree (`git rev-parse --show-toplevel`) as the graph root.
   - `dir`: use the file's own folder.
   - `ask` (default in the app): show a dialog naming the proposed root.

   Opening this way shouldn't write into the repo unless asked. If Tine needs state of its own (`tine-graph-id`, indexes, backups), it could keep it in app support for folders that have no `logseq/`.

3. **`tine init [DIR]`** (or `tine open --create`), which writes a minimal `logseq/config.edn` for a repo:
   - `:hidden` filled in from `.gitignore`, plus common build and vendor folders
   - journals off (`:feature/enable-journals? false`)
   - the opened file, or the top-level `README.md`, as the home page

   Even better would be honoring `.gitignore` directly when scanning, with or without a config.

4. **Path-qualified page identity as an option.** For example, a config flag that names pages by their path relative to the root (`design/nl2sql-architectures/README`), maybe shown as a namespace. Without it, a repo with more than one README can't be opened cleanly.

5. **A file form of the URL scheme**, for example `tine://open?path=/abs/path/file.md`, with the same resolution rules as item 1. Editors, Hookmark, Alfred and the like could then hand a file to Tine without a shell.

6. **Declare Markdown and Org document types** in `Info.plist` (role Editor or Viewer, rank Alternate), so Finder's Open With and `open -a "Tine Beta" file.md` go through the same path as item 1.

## Alternative: smaller commands, the caller picks the root

Items 1–3 put the root-finding logic in Tine. A smaller alternative leaves it to the caller: a script or editor finds the git root itself and asks Tine for three simpler things.

```bash
root=$(git rev-parse --show-toplevel)
tine graph list --json            # is $root already a graph?
tine graph create "$root"         # if not, make it one
tine page open design/ravi-prep.md --graph "$root"
```

- **`tine graph list`** prints the graphs Tine knows (the sidebar graph menu's list), one path per line, with `--json` for name, path, graph id and whether a window has it open.
- **`tine graph create PATH`** turns an existing folder into a graph and adds it to that list. Unlike **New graph…** in the app, it must accept a folder that already has files in it. It writes only `logseq/config.edn` (journals off, `:hidden` from `.gitignore` if possible) and refuses if one is already there. `--no-config` could register the folder without writing anything into it.
- **`tine page open PATH --graph GRAPH`** opens the graph in the app (or reuses the window that has it) and shows the page stored at `PATH`, relative to the graph root or absolute. It addresses the page by file, so duplicate page names don't matter. `tine page open "Page name"` could accept a page name the same way `tine page show` does, with the path form used when the argument ends in `.md` or `.org` or has `--file`. `--graph` follows the other page commands; it could also be a positional argument as in `tine page open GRAPH PATH`.

Tine stays out of git and makes no guesses about roots, and each command is easy to test on its own. Item 1's `tine open FILE` could later be built on these three.

## Questions

- Does opening a plain folder in the app write a `logseq/` directory or other files into it? For a repo it matters whether the first open changes the work tree.
- Is a duplicate page identity fatal in the app, or does one file win? `doctor` reports it as a failure.
