# Voice website

Keep the site focused on listeners. Development instructions belong in the repository.

- The [landing page](src/pages/index.astro) shares numbered captures with the [Play Store artwork](../artwork/README.md).
  Check both when you replace a capture.
- Edit [PRIVACY.md](../PRIVACY.md) to change the privacy policy on the site.
- Edit [series.json](../core/freebooks/src/main/assets/series.json) to update the catalog. Keep each series ID stable.
  The app bundles this file. The site publishes the same file at `/catalog/v1/series.json`.
