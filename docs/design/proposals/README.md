# Proposals for the store pictures (issue #161)

These are **proposals** to choose from, not final assets. Nothing here is used by the app,
the site or the store yet. Each SVG is hand-written original artwork in the colours of the app
icon (`../app-icon.svg`); the PNG next to it is a render of the SVG (Microsoft Edge, headless) so
that it can be shown in the issue. No child is shown: a cot, a blanket, a mobile, a night light,
a window with the moon and a soft toy (see "Appeal to children" in `../../play-console.md`).

## Camera scene (1280 × 720, what the camera stream delivers)

The picture the test camera would send in a loop while the store screenshots are taken.

| File | Idea |
|---|---|
| `scene-a.svg` | A night nursery seen from a camera high in a corner: cot with mobile, window with the moon, a warm night light on a side table, a soft toy on the floor. Closest to what a real camera shows. |
| `scene-b.svg` | The same things flat and frontal, in the shapes of the app icon (its moon in a round window). Calm and clearly drawn; does not pretend to be a camera picture. |
| `scene-c.svg` | The room of A as an infrared camera shows it at night: grey-green, a bright centre, dark corners, a little grain, the date and time top left like on most cameras. |

All three keep the top 12 % (the state line in full screen) and the bottom-right corner (the
round button) free of anything important. `mock-home-screen.png` and `mock-full-screen.png` are
rough mock-ups (not the real app) that show the scenes at the size they would have in a
screenshot. In full screen the state line covers the date and time of C, as it does with a real
camera.

## Feature graphic (1024 × 500, no transparency)

Text stays out of the outer 15 % and out of the bottom third.

| File | Idea |
|---|---|
| `feature-a-en.svg` | The icon, the name and one line: "Baby monitor without the cloud". Simple, but Google advises against branding that repeats the icon. |
| `feature-b-en.svg`, `feature-b-de.svg` | The app's picture with its state line, without a device frame, next to "Your camera. Your phone. Your Wi-Fi." / "Deine Kamera. Dein Handy. Dein WLAN." |
| `feature-c-en.svg` | An illustration: the cot inside the outline of a house, the moon and a cloud outside, with a small wordmark and "Baby monitor without the cloud". |

## Fonts

The text uses the font stack `Roboto, 'Segoe UI', 'Helvetica Neue', Arial, sans-serif` (and a
monospace stack for the time in C). A renderer without Roboto falls back to another font, so the
final PNGs should come from a machine with Roboto installed, or the chosen graphic's text should
be turned into paths.
