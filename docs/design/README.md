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
| `site/img/home-network.svg` | What stays at home: camera, router and phone in the house (badges 1 to 3); the camera's dashed line to its maker leaves through the router and can be cut there (badge 4). | Home pages after the first paragraph of "What the app does"; the "without a cloud" pages under "How it works". |
| `site/img/alarm-sequence.svg` | The alarm in four stations on a time line: connection drops, the app reconnects, the alarm, acknowledged. | Home pages, "How the alarm works". |
| `site/img/router-time-exception.svg` | The router blocks the camera's internet, only the time passes to a clock; picture and sound stay at home. | The clock pages under "block it, but let the time through"; the guide after the consequences of the internet block. |
| `site/img/need-camera.svg`, `need-wifi.svg`, `need-phone.svg` | Line pictograms, 64 × 64, light and dark by their own `<style>`. | The guide above the price table; the Tapo pages under "What you need". |
| `site/img/step-camera.svg` … `step-alarm.svg` | The six steps of the guide as line pictograms; `step-address.svg` is the router with a closed padlock beside it (glyph `lock-line`, the shape of `lock` as a line); the arrow of `step-camera.svg` is one arc of 290° with a filled head (base 2.6, length 2.2 stroke widths). | The guide under "Set it up in six steps", each a link to its step. |
| `site/img/only-at-home.svg` | Only at home: in the house the phone plays the sound (1), the Wi-Fi rings end at the walls; outside, the phone sounds the alarm (2). | The "without a cloud" pages under "The honest limits". |
| `site/img/way-time.svg`, `way-unblock.svg`, `way-time-server.svg` | Line pictograms for the three ways to the time: clock, open lock, router with clock. | Tiles at the end of "Why the clock goes wrong" on the clock pages. |
| `site/img/cameras-tested.svg`, `cameras-should.svg`, `cameras-no.svg` | Check, question mark and cross in a circle. | Home pages, before the three groups under "Which cameras work". |
| `site/og-en.jpg`, `site/og-de.jpg` | The link preview (`og:image`), 1200 × 630: the feature graphic of the language scaled by 1.15 on a wider sky. Source `docs/design/link-preview-<en, de>.svg`, written by `docs/design/link_preview.py`; the JPEGs (quality 90) were rendered by hand and CI does not reproduce them. | `og:image` of every page of the language. |
| `site/img/<en, de>/app-open.png`, `app-notification.png`, `app-alarm.png`, `app-setup.png` | Store screenshots 1, 4, 2 and 6 of the language, scaled to a third (360 × 640), full colour; built by `.github/site/app_pictures.py build` (standard library only), never by hand; the workflow "Store screenshots" builds them together with new store screenshots. | The tiles of the three states, on the home pages and the Tapo pages; `app-setup.png` in step 4 of the guide; `app-alarm.png` also in step 6 of the guide. |
| `site/img/<en, de>/google-play-badge.png` | Google's badge "Get it on Google Play" / "Jetzt bei Google Play", Google's own files unchanged (646 × 250 PNG, downloaded on 22 Dec 2026 from `https://play.google.com/intl/en_us/badges/static/images/badges/<en, de>_badge_web_generic.png`). Not a picture of the site: no source here, never edited, not under the GPL; `check_site.py` compares their SHA-256 (spec W8, issue #227). For a new version of Google's artwork, replace the files and the fingerprints together. | Home pages (after the introduction and under "How to get the app") and the end of the guides, as the link to the store entry. |

To draw a new picture, copy the glyphs it needs from `glyphs.svg` unchanged and place them with
`<use href="#camera" x=".." y=".." width=".." height=".."/>`. Look at it at 720 and at 360 px
width before it goes in.
