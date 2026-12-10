#!/usr/bin/env node
import { createHash } from "node:crypto";
import { createReadStream, existsSync, readdirSync, readFileSync, statSync } from "node:fs";
import { basename, extname, join } from "node:path";
import { fail, main, repoRoot } from "./lib/cli.ts";
import { call, inEdit, playApi } from "./lib/play.ts";

const PACKAGE = "de.ph1b.audiobook";
const PRODUCTION_ROLLOUT = 0.001;
const SERVICE_ACCOUNT = join(repoRoot(), "app", "play_service_account.json");
const LISTING_FIELDS = { title: "title", short_description: "shortDescription", full_description: "fullDescription", video: "video" } as const;
const IMAGE_TYPES = ["featureGraphic", "icon", "tvBanner"];
const SCREENSHOT_TYPES = ["phoneScreenshots", "sevenInchScreenshots", "tenInchScreenshots", "tvScreenshots", "wearScreenshots"];
const IMAGE_EXTENSIONS = [".png", ".jpg", ".jpeg"];

async function uploadInternal(aab: string, dryRun: boolean) {
  if (!existsSync(aab)) {
    fail(`${aab} doesn't exist.`);
  }
  const play = playApi(SERVICE_ACCOUNT);
  await inEdit(play, PACKAGE, dryRun, async (editId) => {
    const { versionCode } = await call(
      play.edits.bundles.upload({
        packageName: PACKAGE,
        editId,
        ackBundleInstallationWarning: false,
        media: { mimeType: "application/octet-stream", body: createReadStream(aab) },
      }),
    );
    const release = { status: "completed", versionCodes: [String(versionCode)] };
    await call(play.edits.tracks.update({ packageName: PACKAGE, editId, track: "internal", requestBody: { track: "internal", releases: [release] } }));
    console.log(`Put ${versionCode} on the internal track.`);
  });
}

async function promote(versionCode: string, versionName: string, dryRun: boolean) {
  if (!/^[1-9]\d*$/.test(versionCode)) {
    fail("The version code must be a positive number.");
  }
  const play = playApi(SERVICE_ACCOUNT);
  await inEdit(play, PACKAGE, dryRun, async (editId) => {
    const production = await call(play.edits.tracks.get({ packageName: PACKAGE, editId, track: "production" }));
    if ((production.releases ?? []).some((release) => release.versionCodes?.includes(versionCode))) {
      fail(`${versionCode} is already on production`);
    }
    // platform: Google Play keeps the releases on the track that this one doesn't replace. The build doesn't
    // have to be on internal anymore, as Play takes it by its version code.
    const release = { name: versionName, versionCodes: [versionCode], status: "inProgress", userFraction: PRODUCTION_ROLLOUT };
    await call(play.edits.tracks.update({ packageName: PACKAGE, editId, track: "production", requestBody: { track: "production", releases: [release] } }));
    console.log(`Put ${versionName} (${versionCode}) on production for ${PRODUCTION_ROLLOUT * 100}% of listeners.`);
  });
}

function sha256(path: string): string {
  return createHash("sha256").update(readFileSync(path)).digest("hex");
}

function imageFiles(directory: string): string[] {
  if (!existsSync(directory) || !statSync(directory).isDirectory()) {
    return [];
  }
  return readdirSync(directory)
    .filter((file) => IMAGE_EXTENSIONS.includes(extname(file).toLowerCase()))
    .sort()
    .map((file) => join(directory, file));
}

async function uploadMetadata(dryRun: boolean) {
  const metadata = join(repoRoot(), "fastlane", "metadata", "android");
  const languages = readdirSync(metadata)
    .filter((entry) => !entry.startsWith(".") && statSync(join(metadata, entry)).isDirectory())
    .sort();
  const play = playApi(SERVICE_ACCOUNT);
  const counts = { listings: 0, uploads: 0, deletions: 0 };
  await inEdit(play, PACKAGE, dryRun, async (editId) => {
    const edit = { packageName: PACKAGE, editId };
    const listings = (await call(play.edits.listings.list(edit))).listings ?? [];
    const uploadImage = async (path: string, language: string, imageType: string) => {
      console.log(path.slice(metadata.length + 1));
      const mimeType = extname(path).toLowerCase() === ".png" ? "image/png" : "image/jpeg";
      await call(play.edits.images.upload({ ...edit, language, imageType, media: { mimeType, body: createReadStream(path) } }));
      counts.uploads++;
    };
    const remoteImages = async (language: string, imageType: string) =>
      (await call(play.edits.images.list({ ...edit, language, imageType }))).images ?? [];

    for (const language of languages) {
      const directory = join(metadata, language);
      const images = join(directory, "images");

      const current = listings.find((listing) => listing.language === language) ?? {};
      const listing = { ...current, language };
      for (const [file, field] of Object.entries(LISTING_FIELDS)) {
        const path = join(directory, `${file}.txt`);
        if (existsSync(path)) {
          listing[field] = readFileSync(path, "utf8");
        }
      }
      // platform: Google Play trims the texts.
      if (Object.values(LISTING_FIELDS).some((field) => (listing[field] ?? "").trim() !== (current[field] ?? "").trim())) {
        console.log(`${language}: listing`);
        await call(play.edits.listings.update({ ...edit, language, requestBody: listing }));
        counts.listings++;
      }

      for (const imageType of IMAGE_TYPES) {
        const path = imageFiles(images)
          .filter((file) => basename(file, extname(file)).toLowerCase() === imageType.toLowerCase())
          .at(-1);
        if (!path) {
          continue;
        }
        const hash = sha256(path);
        if (!(await remoteImages(language, imageType)).some((image) => image.sha256 === hash)) {
          await uploadImage(path, language, imageType);
        }
      }

      for (const imageType of SCREENSHOT_TYPES) {
        const paths = imageFiles(join(images, imageType));
        if (!paths.length) {
          continue;
        }
        // perf: Keeps the screenshots that already match in order, so an unchanged listing uploads nothing.
        for (const image of await remoteImages(language, imageType)) {
          if (paths.length && image.sha256 === sha256(paths[0]!)) {
            paths.shift();
          } else {
            await call(play.edits.images.delete({ ...edit, language, imageType, imageId: image.id! }));
            counts.deletions++;
          }
        }
        for (const path of paths) {
          await uploadImage(path, language, imageType);
        }
      }
    }
    console.log(`${languages.length} languages: ${counts.listings} listings changed, ${counts.uploads} images uploaded, ${counts.deletions} removed.`);
  });
}

const OPTIONS = { "dry-run": { type: "boolean" } } as const;
const DRY_RUN_HELP = "--dry-run  Makes all changes in an edit, lets Google Play check them, and then deletes the edit";

await main(`Uploads Voice to Google Play, as ${PACKAGE}.`, {
  "upload-internal": {
    help: "upload an app bundle to the internal track, without the listing",
    usage: `[--dry-run] <aab>\n\n${DRY_RUN_HELP}`,
    options: OPTIONS,
    positionals: [1, 1],
    run: ({ values, positionals: [aab] }) => uploadInternal(aab!, values["dry-run"] === true),
  },
  "upload-metadata": {
    help: "upload the store listing and images in fastlane/metadata/android, without changelogs",
    usage: `[--dry-run]\n\n${DRY_RUN_HELP}`,
    options: OPTIONS,
    run: ({ values }) => uploadMetadata(values["dry-run"] === true),
  },
  promote: {
    help: `start the production rollout of a build that Google Play has, at ${PRODUCTION_ROLLOUT * 100}%`,
    usage: `[--dry-run] <version code> <version name>\n\n${DRY_RUN_HELP}`,
    options: OPTIONS,
    positionals: [2, 2],
    run: ({ values, positionals: [versionCode, versionName] }) => promote(versionCode!, versionName!, values["dry-run"] === true),
  },
});
