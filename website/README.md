# Voice website

The [site](https://voice.woitaschek.de/) serves listeners. Keep development instructions in the repository.
Run `npm ci` from the repository root. Start the local server with `npm run dev -w website`.
Run `npm run build -w website` and check the production output in `website/dist/`.

- The [landing page](src/pages/index.astro) uses numbered phone captures from [artwork](../artwork/README.md).
- Edit the [FAQ](src/pages/faq.md) and [Audiobookshelf guide](src/pages/audiobookshelf.md) in Markdown.
- The [privacy page](src/pages/privacy-policy.astro) renders [PRIVACY.md](../PRIVACY.md).
- Keep redirects in [astro.config.mjs](astro.config.mjs).

The [Pages workflow](../.github/workflows/deploy_pages.yml) builds affected pull requests and deploys changes from `main`.
