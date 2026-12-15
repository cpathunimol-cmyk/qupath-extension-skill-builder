# QuPath Skill Builder

A QuPath 0.7 extension that builds and fills the skills used by
[QuPath LLM Assistant](https://github.com/cpathunimol-cmyk/qupath-extension-claude), for example `qupath-pathology`.
It turns web pages, wiki pages, documents and your own QuPath images into reference cards and example images.
Nothing reaches the skill until you have reviewed it.

```
Sources ──► fetch & clean ──► draft cards (LLM or verbatim) ──► you review ──► references/ + examples/ ──► indexes + checks
(web, wiki,   text with page     checked against the source      approve,       cards and images      INDEX files,
 PDF, DOCX)   markers, cached    ("found in source" score)        edit, discard   (shared or local/)     SKILL.md table
```

Research support only: cards summarise their sources and are not diagnostic criteria. Review every card.

## Install

In QuPath 0.7: **Extensions → Manage extensions → Add catalog**, then enter:

```
https://raw.githubusercontent.com/cpathunimol-cmyk/qupath-catalog/main/catalog.json
```

Install **QuPath Skill Builder** and restart QuPath with a full quit (Cmd+Q on macOS). Then open
**Extensions → Skill Builder → QuPath Skill Builder...**.

To make cards with an LLM you need one of the following:
- **Claude Code**: the `claude` command, logged in (`claude auth login`).
- **Ollama**: a local server with a chat model (e.g. `ollama pull gemma4`).
- **colibri, LM Studio or llama.cpp**: any OpenAI-compatible local server.

Without an LLM, the **No LLM** option copies the cleaned source text into the card instead. This works best for
open-licence wikis.

Skill Builder uses the same skills folder, `claude` command and server addresses as QuPath LLM Assistant.

## The window

**Top bar**
- **Skills folder** (default `~/.claude/skills`) and **Skill**. **New skill...** creates `qupath-<name>` with a
  SKILL.md, a card template and an empty index.
- **Organ / topic**. **Add...** creates `references/<organ>/` and `examples/<organ>/` with a Keywords line, and lists
  the organ in the indexes and in SKILL.md.
- **Keywords...** edits the words that make LLM Assistant pick this organ for local models. Keywords match at word
  starts, case-insensitive.
- **LLM**: Claude Code, Ollama or colibri/OpenAI-compatible, plus the model.

**1 Sources**
- **Add web pages**, **Add wiki pages** (Libre Pathology by default; enter page titles, one per line) or **Add
  documents** (PDF, DOCX, TXT, MD, HTML).
- For each source, say its licence and whether it must stay on this computer.
- **Entities** is optional:
  - left empty, each wiki page becomes one card, and for documents the LLM lists the entities it describes;
  - otherwise, type them comma-separated.
- **Make draft cards** processes the selected sources, or all of them if none is selected.

**2 Review drafts**
- Each draft is shown next to the source excerpt it was made from.
- Drafts marked ⚠ have bullets whose words don't appear in the source. Check those first.
- Edit, then **Approve** (moves the card and its images into the skill and rebuilds the indexes) or **Discard**.
- **Approve all without ⚠** exists for long runs. Read the cards anyway: the check tells you whether a card's words
  come from the source, not whether the card is right.

**3 Examples**
- **Add the selected annotation (or the current view) from QuPath** saves a JPEG of at most 1024 px (adjustable),
  rendered with your display settings and without overlays.
- A sidecar `.md` records entity, stain, scale (µm/px and objective equivalent), who confirmed the diagnosis and your
  notes.
- The image's name and path are not recorded.
- **Add image files...** imports images from disk. Images from someone else need a licence.

**4 Index & check**
- **Rebuild indexes** regenerates every `INDEX.md` and the SKILL.md routing table from the files on disk. Text you
  wrote (titles, intros, Keywords lines) and the order of entries are kept.
- **Check skill** reports:
  - cards without a source or licence;
  - drafts not yet reviewed;
  - broken links;
  - images without a note;
  - notes that may contain patient identifiers;
  - oversized images;
  - copyrighted cards outside `local/`.

## What a card looks like

```markdown
# Papillary thyroid carcinoma

> **Source:** Libre Pathology, "Papillary thyroid carcinoma", https://librepathology.org/wiki/... (revision 52952, 2024-05-09; retrieved 2026-12-15).
> **Licence:** CC BY-NC-SA 4.0 (...). Summarised from the source by an LLM (...) with QuPath Skill Builder. Check it against the source and current WHO/CAP criteria before relying on it.
> **Review:** reviewed 2026-12-15.

**Organ:** thyroid

## At a glance
- **Microscopy:** ...
- **Differential (light microscopy):** ...
- **IHC:** ...
...
```

- The header (source, licence, review) is written by the extension, never by the model.
- The body follows the skill's `card-template.md` if it has one. Otherwise it follows the built-in pathology layout
  (or a generic one for other skills). Edit `card-template.md` to change what cards contain.
- When a source has page numbers (PDFs), each bullet ends with `(p. N)`.

## Sources, licences and privacy

| Material | What to do |
|---|---|
| Open licences: Libre Pathology (CC BY-NC-SA), Wikipedia (CC BY-SA), Commons images (per file) | Shared cards. The licence and attribution are written into every card and sidecar |
| Your own documents and cases | Shared or local, your choice. Remove patient details |
| Copyrighted material: textbooks, WHO books, CAP protocols, most articles, commercial sites | **This computer only**: tick the box, and cards go to `references/<organ>/local/` |

- **What git ignores:** Skill Builder adds `.build/` (sources and cache), `staging/` (drafts) and every `local/`
  folder to the skill's `.gitignore`. Pushing the skills repository therefore shares only reviewed, shareable
  material. Local cards are still listed in the INDEX (under "Local cards"), so the assistant can use them on your
  computer.
- **Web access:** it respects robots.txt, waits at least 1 s between requests to the same site (longer if the site
  asks), and identifies itself as `QuPath-Skill-Builder`.
- **Wikis:** they are read through their API where robots.txt allows it, and as normal pages otherwise.
- **Commons images:** licence, author and caption come from each image's public `File:` page. Only CC BY, CC BY-SA,
  CC0 and public-domain images are kept.
- **Not covered:** sites whose terms forbid automated access, and scanned PDFs. For scanned PDFs, run OCR first (e.g.
  `ocrmypdf in.pdf out.pdf`).

## Layout it produces (pathology skill)

```
qupath-pathology/
├── SKILL.md                      routing table: one row per organ (added automatically)
├── references/INDEX.md           table of organs
├── references/<organ>/INDEX.md   Keywords line + one line per card (+ "Local cards")
├── references/<organ>/*.md       shared cards
├── references/<organ>/local/     cards kept on this computer
├── examples/INDEX.md             external images + local confirmed cases
├── examples/<organ>/<card>--*.jpg + .md
├── examples/<organ>/local/       images kept on this computer
├── .build/  staging/             sources, cache, drafts (git-ignored)
└── .gitignore
```

## Build

```bash
./gradlew build shadowJar     # build/libs/qupath-extension-skill-builder-<version>-all.jar (bundles jsoup and PDFBox)
```

Bundled libraries: [jsoup](https://jsoup.org) (MIT) and [Apache PDFBox](https://pdfbox.apache.org) (Apache 2.0).
