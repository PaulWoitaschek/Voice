# Releasing Voice

## Release order

1. The [Release workflow](../.github/workflows/release.yml) runs on request from `main`.
   It uploads the Play bundle to the internal track and creates a GitHub draft with both APKs.
   Keep `voice-foss-release.apk` first. IzzyOnDroid takes the first matching APK and Obtainium remembers its position.
2. Use [release-notes](../.agents/skills/release-notes/SKILL.md) for the draft. The maintainer publishes it.
   Publication creates the tag that F-Droid checks. IzzyOnDroid takes the FOSS APK from the release.
3. [Promote to Play](../.github/workflows/play_promote.yml) runs separately from `main`.
   It submits the **latest published GitHub release** for a 0.1% production rollout.
   Check its tag before promotion. A newer internal build or draft does not change this selection.

If the upload to Play succeeds but GitHub fails, recover the APKs from the workflow artifacts.
Play already has the version code. Keep abandoned drafts until the next publication so the next build gets a new name.

## Verify F-Droid

- Check [recipe updates](https://gitlab.com/fdroid/fdroiddata/-/commits/master/metadata/de.ph1b.audiobook.yml) for
  `bot: Update Voice to <versionCode>`. The bot can skip a tag when a newer one already exists.
- Check the [build cycle](https://monitor.f-droid.org/builds/build) or
  `https://monitor.f-droid.org/builds/log/de.ph1b.audiobook/<versionCode>` for the build result.
- Check [published versions](https://f-droid.org/packages/de.ph1b.audiobook/) for the publication date.

## Versions

[determine_release_tag.ts](../scripts/determine_release_tag.ts) reads tags and drafts.
Version names use `YY.M.RELEASE`. The counter starts at 1 each UTC month.
Tags append the Android version code, for example `26.12.1-5436263`.
[play.ts](../scripts/play.ts) uses the code to identify the build.

- Release and tester builds add whole minutes since 2026-11-13 20:00 UTC to `5411003`.
  The previous scheme ended at `5411002`. The script rejects dates before the switch or after 2039.
- Without `-Pvoice.versionCode`, [local builds](../app/build.gradle.kts) use the end of the current UTC day.
- Run `./scripts/determine_release_tag.ts --test` to check the calculation locally.

## Signing and tester builds

The workflows use the protected `release` environment. CI passes signing properties directly to Gradle.
The Play upload key signs the bundle. The GitHub key matches the key Play uses for installed apps.
It signs both GitHub APKs and tester APKs, so testers can install over a Play build.

| Environment secrets | Use |
|---|---|
| `PLAY_SERVICE_ACCOUNT` | Base64 JSON for Play uploads and promotion |
| `GOOGLE_SERVICES` | Base64 content of `app/src/play/google-services.json` |
| `PLAY_SIGNING_KEYSTORE`, `GH_SIGNING_KEYSTORE` | Base64 keystores |
| `PLAY_SIGNING_STORE_PASSWORD`, `GH_SIGNING_STORE_PASSWORD` | Keystore passwords |
| `PLAY_SIGNING_KEY_ALIAS`, `GH_SIGNING_KEY_ALIAS` | Key aliases |
| `PLAY_SIGNING_KEY_PASSWORD`, `GH_SIGNING_KEY_PASSWORD` | Key passwords |
| `FIREBASE_APP_DISTRIBUTION_SERVICE_ACCOUNT` | Base64 JSON with the Firebase App Distribution Admin role in the Play build's Firebase project |

Use [firebase-app-distribution](../.agents/skills/firebase-app-distribution/SKILL.md) for tester builds.
The [workflow](../.github/workflows/firebase_app_distribution.yml) appends the short commit hash to the version name.
Testers install the APK through Firebase App Tester.

## Baseline profile

F-Droid cannot run an emulator, so Voice includes the profile in Git.
The [weekly workflow](../.github/workflows/baseline_profile.yml) records it on Mondays and opens a pull request for changes.
It uses the repository secret `GOOGLE_SERVICES` because the release environment needs approval.
After a large change, refresh it locally with `./gradlew :app:generateBaselineProfile` and `app/src/play/google-services.json`.
