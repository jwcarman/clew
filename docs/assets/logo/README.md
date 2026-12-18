# clew brand kit

Tagline: **Always find your way back.**

The mark is a square labyrinth with Ariadne's thread, in amber, leading from
the centre out through each wall's gap: clew replays its journal to find its
way back out. It sits on the shared jwcarman docs theme
(`docs/stylesheets/jwcarman.css`), with no colours of its own.

| File | Use |
|---|---|
| `maze.svg`, `maze-dark.svg` | large mark (docs hero), cobalt / cobalt-soft |
| `maze-small.svg`, `maze-small-dark.svg` | small mark, thicker walls (nav bar, 64 px and under) |
| `favicon.svg` | cobalt rounded tile, white walls, amber thread |
| `lockup.svg`, `lockup-dark.svg` | mark + "clew" wordmark, outlined (no font needed), for the README |

Palette (shared theme): ink `#171b3a`, cobalt `#3a4bc7` (mark on light),
cobalt-soft `#9aa6f0` (mark on dark), signal `#f2a93b` (the thread, the
mark's one accent), paper `#f7f7fb`, slate `#0f1226`. Wordmark: Instrument
Sans 700, lowercase.

## Wiring it in, once the docs site exists

- `mkdocs.yml`, under `theme:`: `logo: assets/logo/maze-small-dark.svg` (the
  header is ink in both schemes) and `favicon: assets/logo/favicon.svg`.
- `docs/index.md`, first inside the `.jw-hero` div:
  ```html
  <p class="jw-hero__logo">
    <img src="assets/logo/maze.svg#only-light" alt="" width="112" height="112">
    <img src="assets/logo/maze-dark.svg#only-dark" alt="" width="112" height="112">
  </p>
  ```
  and set the hero's `.jw-hero__tagline` to "Always find your way back."
  Plus `.md-typeset .jw-hero__logo { margin: 0 0 0.25rem; line-height: 0; }`
  in `docs/stylesheets/clew.css`.
- `README.md`, in place of `# clew`:
  ```html
  <h1>
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="docs/assets/logo/lockup-dark.svg">
      <img alt="clew" src="docs/assets/logo/lockup.svg" width="420">
    </picture>
  </h1>
  ```
