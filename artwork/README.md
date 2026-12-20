# Play Store artwork

Run these commands from the repository root.

```sh
npm ci
(cd artwork && npx playwright install chromium)
npm run render -w artwork
```

The renderer replaces generated images under `fastlane/metadata/android/<locale>/images/`.
It removes old screenshot folders. Edit the inputs and review the generated diff.

| Input | Output |
|---|---|
| [Logo](public/logo.svg) | Store icon for `en-US` |
| [Phone captures](public/raw/phone/) | Phone screenshots and images on the [website](../website/README.md) |
| [Feature capture](public/raw/feature/1.png) | Phone in the feature graphic |
| `fastlane/metadata/android/<locale>/marketing.yml` | Localized captions and feature text. Only locales with this file get localized images. |

Edit [templates](src/templates/) and [styles](src/styles/) for layout.
Set the background for each phone capture in `PHONE_TONES` in [template.ts](src/templates/template.ts).

## Refresh the captures

Run `./scripts/take_store_screenshots.ts` from the repository root before rendering.
The script needs `ffmpeg` and `adb`. Release your [emulator](../.agents/skills/emulator/SKILL.md) first.
The script leases its own emulator, loads a demo library and sets the status bar with Android demo mode.
It uses kiosk mode for the library, bookmarks, history and feature graphic.
Review the numbered captures before rendering. The website selects them by number.
