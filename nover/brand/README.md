# NOVER brand assets

All logo files are derived from the two images supplied by the owner
(`source/`). They are **not redesigned**: the PNGs are crops of the original
with the black background turned into transparency, and the SVGs are a
tight trace of the same pixels (checked against the original: 99.9 %
overlap for the mark, under 0.1 px average edge deviation). If an official
vector master exists, it should replace the traced SVGs.

| File | Use |
|---|---|
| `logo/nover-lockup-{white,black}.{svg,png}` | Mark + wordmark. Default logo. |
| `logo/nover-mark-{white,black}.{svg,png}` | The N mark alone (app icons, small spaces). |
| `logo/nover-wordmark-{white,black}.{svg,png}` | Wordmark alone. |
| `icons/windows/nover.ico` | Windows app and service icon (16–256 px). |
| `icons/android/mipmap-*` | Android launcher icons (adaptive foreground, legacy, round). |
| `nover-hero.png` | README / marketing header. |
| `tokens.json` | Colours, type, spacing, radius, motion for every client. |

## Rules

* Use the white logo on the dark backgrounds (`#080808`, `#111111`,
  `#171717`); the black variant only on light backgrounds.
* Never stretch, recolour (other than white/black), outline, add effects
  or rebuild the logo. Keep clear space of at least the height of the
  wordmark's letter "O" around it.
* Minimum size: mark 16 px, lockup 96 px wide.

## The supplied banner

`source/nover-banner-original.png` contains a feature row ("Military-Grade
Encryption", "Ultra-Fast Connections", "Global Server Network", "No Logs
Ever"). Those are marketing claims that NOVER cannot back yet (no audit, no
server network, no verified no-logs operation), so the product and the
README use `nover-hero.png`, a crop without that row. Do not publish the
row until each claim is true and documented.
