# Releasing Voice

- The workflow leaves the draft description empty. Add a title and release notes before publication.
- Keep the FOSS APK first in the GitHub draft. IzzyOnDroid takes the first matching APK.
  Obtainium remembers the position of the APK.
- The maintainer publishes the draft. Publication creates the tag that F-Droid checks.
  [Promote to Play](../.github/workflows/play_promote.yml) selects the latest published GitHub release.
  Check the tag before promotion, especially if a newer build exists on the internal track.
- If Play accepts the bundle but GitHub fails, recover the APKs from the workflow artifacts.
  Play already has the version code.
- Keep abandoned drafts until the next publication. Otherwise the next build can reuse a version name.

## Check F-Droid

1. Look for `bot: Update Voice to <versionCode>` in the
   [recipe history](https://gitlab.com/fdroid/fdroiddata/-/commits/master/metadata/de.ph1b.audiobook.yml).
   The bot can skip a tag when a newer one already exists.
2. Check the [build cycle](https://monitor.f-droid.org/builds/build) or
   `https://monitor.f-droid.org/builds/log/de.ph1b.audiobook/<versionCode>`.
3. Check [published versions](https://f-droid.org/packages/de.ph1b.audiobook/) for the publication date.
