# Design sources

Original artwork of NapReceiver in the colours of the app icon (night indigo, moon white, amber).
None of it shows a child (see "Appeal to children" in `../play-console.md`).

| File | What | Used as |
|---|---|---|
| `app-icon.svg` | The app icon (issue #77). | Launcher icon in `app/src/main/res`, `site/icon.svg`, `site/icon-512.png` (store icon, RGBA), `site/apple-touch-icon.png` (180 × 180, RGB, scaled down from `site/icon-512.png` with Pillow, Lanczos). |
| `notification-icon.svg` | The small icon of the notification. | `app/src/main/res`. |
| `feature-graphic-en.svg`, `feature-graphic-de.svg` | The feature graphic of the Play listing (issue #161): the cot inside the outline of a house, the moon and a lightly crossed-out cloud outside, the name and one line. | `fastlane/metadata/android/<language>/images/featureGraphic.png` |
| `feature_graphic.py` | Writes the two feature graphic SVGs, with the text as paths (Roboto); how to render the PNGs is in its docstring. | |
| `glyphs.svg` | The shared glyphs of the site pictures (issue #207): `camera`, `phone`, `lock`, `sound` (the two arcs of the app icon) and `router`, each a `<symbol>`; the file shows each once. | Copied unchanged, with the same id, into every picture under `site/img/` that uses it; `.github/site/check_site.py` fails when a copy differs. |

The camera scene of the store screenshots is not here but next to the test camera that sends it:
`e2e/store/scene.py` builds it from 3D coordinates and writes `e2e/store/scene.svg`, rendered as
`e2e/store/scene.png`.

The PNGs are rendered with `rsvg-convert` (librsvg of Ubuntu), as the store check does. The store
check (`.github/workflows/store.yml`) makes sure that `site/icon-512.png` and `e2e/store/scene.png`
are still the renders of their SVGs.

## Pictures of the site

The drawings of the site are hand-written SVGs and live directly in `site/img/`; they are their
own source (spec W7, issue #207). Rules, checked by `.github/site/check_site.py`: no words in the
picture (numerals only, as paths or `<text>`), the words go in the HTML caption or legend; a
`<title>` and a `<desc>`; no scripts, fonts or references outside the file; each brings its own
night panel with round corners, so one file serves the light and the dark page; at most 8 KB.
Colours as in the app icon: night indigo `#1A237E` (gradient `#283593` to `#121A66`), moon white
`#E8EAF6`, lines `#9FA8DA` and `#C5CAE9`, surfaces `#3949AB`, amber `#FFD180` only for sound,
light and numerals, red only for the alarm. No child, no people, no brand marks; the camera never
at or above the cot, nothing that promises the child's safety (O13).

Styles (decided 19 Dec 2026): scenes and diagrams filled, in the house style of the feature
graphic, with numbered amber badges where an HTML legend explains them; small pictograms as line
art. Pictures 16:9.

| File | What | Used on |
|---|---|---|
| `site/img/scene-locked.svg` | The phone locked on the nightstand, the sound keeps playing; the nursery in a round inset. | Home pages and the Tapo pages, after the introduction. |
| `site/img/<en, de>/app-open.png`, `app-notification.png`, `app-alarm.png` | Store screenshots 1, 4 and 2 of the language, scaled to a third (360 × 640), full colour; built by `.github/site/app_pictures.py build` (standard library only), never by hand; the workflow "Store screenshots" builds them together with new store screenshots. | The tiles of the three states, on the home pages and the Tapo pages. |

To draw a new picture, copy the glyphs it needs from `glyphs.svg` unchanged and place them with
`<use href="#camera" x=".." y=".." width=".." height=".."/>`. Look at it at 720 and at 360 px
width before it goes in.
