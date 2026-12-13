# guides.json

Read by `hyperphor.thirdmind.site.repo/read-guides`. Paths are relative to the repo root, with `/`.
Text fields marked *md* are markdown (inline for one-liners).

```json
{
  "title": "Guides",
  "intro": "md: two or three sentences on what the repo is and how these guides are organized",
  "kinds": [
    {"id": "overview", "label": "Overviews and entry points"},
    {"id": "design",   "label": "Designs and specs"}
  ],
  "guides": [
    {
      "id": "start-here",
      "title": "Start here",
      "track": true,
      "summary": "md: who this is for and what they'll know at the end",
      "sections": [
        {
          "title": "What this is",
          "text": "md, optional: a sentence of connective tissue",
          "pages": [
            "README.md",
            {"path": "docs/OVERVIEW.md", "note": "md: why read this one, at this point"}
          ]
        }
      ]
    },
    {
      "id": "parser",
      "title": "The parser",
      "summary": "md",
      "sections": [ ... ]
    }
  ],
  "pages": {
    "README.md":        {"kind": "overview", "summary": "md: one line, what the file says"},
    "docs/OVERVIEW.md": {"kind": "overview", "summary": "..."}
  }
}
```

- A section's `title` and `text` are optional; a guide with one section can leave both out.
- `track: true` makes a guide a numbered reading path (read in order). Without it, a guide is a
  topic guide: its main document first, then the details.
- `pages` should have an entry for every markdown file (`lein site status` lists the ones
  missing). Each `kind` must be an id in `kinds`. Pages are listed by kind on the Guides page and
  carry a badge and their summary elsewhere.
- A guide doesn't need to list every page; `status --unguided` shows the ones no guide reaches.
