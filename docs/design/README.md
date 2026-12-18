# Design sources

Original artwork of NapReceiver in the colours of the app icon (night indigo, moon white, amber).
None of it shows a child (see "Appeal to children" in `../play-console.md`).

| File | What | Used as |
|---|---|---|
| `app-icon.svg` | The app icon (issue #77). | Launcher icon in `app/src/main/res`, `site/icon.svg`, `site/icon-512.png` (store icon, RGBA), `site/apple-touch-icon.png` (180 × 180, RGB, scaled down from `site/icon-512.png` with Pillow, Lanczos). |
| `notification-icon.svg` | The small icon of the notification. | `app/src/main/res`. |
| `feature-graphic-en.svg`, `feature-graphic-de.svg` | The feature graphic of the Play listing (issue #161): the cot inside the outline of a house, the moon and a lightly crossed-out cloud outside, the name and one line. | `fastlane/metadata/android/<language>/images/featureGraphic.png` |
| `feature_graphic.py` | Writes the two feature graphic SVGs, with the text as paths (Roboto); how to render the PNGs is in its docstring. | |

The camera scene of the store screenshots is not here but next to the test camera that sends it:
`e2e/store/scene.py` builds it from 3D coordinates and writes `e2e/store/scene.svg`, rendered as
`e2e/store/scene.png`.

The PNGs are rendered with `rsvg-convert` (librsvg of Ubuntu), as the store check does. The store
check (`.github/workflows/store.yml`) makes sure that `site/icon-512.png` and `e2e/store/scene.png`
are still the renders of their SVGs.
