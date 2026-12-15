---
name: {{name}}
description: {{description}}
keywords: {{keywords}}
---

# {{title}}

{{description}}

## How to work
1. Decide which topic the request is about, then open only the matching index:

   | Topic | Index |
   |---|---|
   | Anything else | `references/INDEX.md` |

2. From the index, open the 2-5 cards that match the request and use them as your criteria.
3. Say which cards you relied on. If the cards don't cover the request, say so rather than guessing.

## Sources and licences
- `references/<topic>/*.md`: cards made with QuPath Skill Builder. Each card names its source and licence; cards
  under `local/` stay on this computer and aren't shared.
- `examples/<topic>/`: example images, each with a same-named `.md` giving its source, licence and notes.

## Card layout
`card-template.md` is the layout QuPath Skill Builder asks the LLM to fill in for every card of this skill. Edit it to
change what cards contain.
