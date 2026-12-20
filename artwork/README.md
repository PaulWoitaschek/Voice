# Play Store artwork

Release your [emulator](../.agents/skills/emulator/SKILL.md) before running `./scripts/take_store_screenshots.ts`.
The script leases its own emulator. Check the [website](../website/src/pages/index.astro) when you change the numbered captures.

Run `npm run render -w artwork` from the repository root.
The renderer replaces screenshot folders, so edit the source images and captions.
Only locales with `fastlane/metadata/android/<locale>/marketing.yml` get localized images.
