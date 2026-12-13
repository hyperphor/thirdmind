---
name: repo-site
description: Build or update an organized documentation website from the markdown files in a repo (or any directory), using ThirdMind's repo-site builder. The site has a page per .md file, directory pages, search, an index grid, a map, and Guides pages (reading tracks, topic guides, and a kind and one-line summary for every document) that Claude writes after reading the docs. Use when asked to make a doc site, docs website, or reading guide for a repo, to add or refresh one (e.g. "make a site for birdbrain", "update the em-semi-dk site"), or to package a repo's docs as a zip or a single HTML file.
---

# Repo doc site

ThirdMind (`/opt/repos/hyperphor/thirdmind`, called THIRDMIND below) turns a repo's markdown files
into a static site that works from disk. Claude's part is the judgment: reading the documents and
writing `guides.json`. The build is mechanical. Run every `lein` command from THIRDMIND.

What the builder does (no work for you): every `.md` file becomes a page, and each directory gets a
listing page. Relative links between files become site links, and file names mentioned in text
(`docs/X.md`) become links when they name a page. Other local files that pages link to (images, PDFs,
data) are copied into the site at their repo paths. Files git ignores, dot files and `node_modules`
are left out, and so is anything matching `:exclude`. Non-markdown files get no page of their own.

## Names

- NAME: a short name for the site, e.g. `birdbrain`. The config is `THIRDMIND/config/NAME.edn` and
  the guides are `THIRDMIND/config/NAME/guides.json`. Both are git-ignored in ThirdMind, so tell the
  user that the guides exist only there. If they want them tracked, `:guides` can be an absolute
  path into the repo itself.
- Output: `THIRDMIND/output/NAME/`, which holds `index.html` and the site in `site/`.
  `output/NAME.zip` has the same layout, and `output/NAME.html` is the whole site in one file.

## New site

1. **Config.** Copy `config-template.edn` (next to this file) to `config/NAME.edn` and fill in the
   `<...>` values. Copy `docs.css` (also next to this file) to `config/NAME/static/docs.css`; it is
   the site's look, and it replaces ThirdMind's loud default colors. Look at the repo first, and add
   `:exclude` regexes for markdown that isn't documentation: vendored code, test fixtures,
   changelogs. Keep files such as LLM prompts when they explain how the system works, and give
   them a kind of their own. Ask the user when it isn't clear. Set `:main-page "README.md"` for now, because the Guides page doesn't
   exist until guides.json does.
2. **Level-0 build.** Run `lein site build config/NAME.edn`, then `lein site status config/NAME.edn`.
   The status output is the list of documents you need to cover. If there are more than about 300,
   or most of them look generated, check `:exclude` with the user before going on.
3. **Read and write guides.json.** The format is in `guides-format.md`, next to this file. Read every
   markdown file the status lists: at least the opening and the headings, and the whole file for
   overviews and designs. Then write the file:
   - `kinds`: 5–12 kinds that fit this repo's documents, such as overview, how-to, design, plan,
     working note, review/report, reference, proposal, generated, agent rules. Don't invent a kind
     for a single document.
   - `pages`: one entry for every file. A `summary` is one line saying what the document says or
     decides, not "This document describes…". Make the summaries specific enough to choose between
     similar files.
   - `guides`: one `"track": true` guide, "Start here", which takes a newcomer through the repo in
     order: what it is, the main ideas, how to work in it, what is open. Add a topic guide for each
     real subsystem or theme, with its main document first and then the details. Put a `note` on
     each entry saying why to read it at that point. Two to eight guides is usual, and a 15-file repo
     may need only two or three.
   - `intro`: a few sentences on what the repo is.
   For a big repo (well over 100 files), offer to read the directories in parallel with subagents.
   Each one returns `pages` entries for its directory, and you merge them and write the guides
   yourself.
4. **Guides front page.** Set `:main-page "Guides"`, then build and run status again. Fix anything
   listed as not classified or as named but not a page, then build again.
5. **Look at it.** Open `output/NAME/index.html` and check the Guides page, one guide, and one
   document page. Use a headless browser screenshot if you can't open it directly. Report the page
   count, the guides, and the paths of the folder, zip and one-file outputs.

## Updating a site

When the repo has changed, run `lein site status config/NAME.edn`:
- **Not classified** lists new files. Read each one, add `pages` entries, and add it to a guide if it
  belongs in one.
- **Named in the guides but not a page** lists moved or deleted files. Repoint or remove those
  entries. Check `git -C <repo> log --name-status` for renames.
- `--unguided` lists the files that no guide reaches. That's fine for most of them, but a new
  overview or design doc probably belongs in a guide.
- When a document you summarized has changed a lot (check the repo's git log since the guides file
  was last written), reread it and update its summary.
Then rebuild. Builds are incremental: only changed files are rewritten, and the zip and one-file
outputs are remade only when something changed.

## Settings you may need

These all go in the config's `:site` map. The full set is in `site/repo.clj` and `site/render.clj`.
- `:exclude [regex ...]`: paths to leave out.
- `:short-title`: the site's name, shown in the navbar and in page titles.
- `:static-dir` and `:site-css`: the look. Edit `config/NAME/static/docs.css`, or put another
  stylesheet beside it and name it in `:site-css`. `config/emgraph/emergence.css` is a branded
  example.
- `:navbar`: the default has Guides, Directory, All Pages and Map.
- Drop `:zip`, `:one-file` or `:nest` for a site that will be served rather than handed around.
