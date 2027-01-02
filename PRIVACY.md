# Privacy Policy

Voice is an audiobook player made by Paul Woitaschek. Your audiobooks, your progress, your bookmarks and your listening
history stay on your device and in your own folders. I run no server for Voice. This page describes what leaves your
device, who gets it and why.

## Features that use the internet

Some features need the internet, like the cover search, Audiobookshelf, or a link to help or a survey. Voice then
sends the service behind the feature only what the feature needs. For example, that is your search for a cover, or
your login and progress for your Audiobookshelf server. A link can add your app version and how and when you installed
Voice. Like every website, the service sees your IP address, and its own privacy policy applies.

These are the services:

- Audiobookshelf: only the server you connect Voice to.
- Authors: Wikipedia and Wikidata, from the Wikimedia Foundation.
- Cover search: DuckDuckGo, and the website of the cover you pick.
- Free audio series. When you open the catalog, Voice checks GitHub Pages for updates at most once a day.
  GitHub receives the app version and logs your IP address for security. Voice keeps your searches on your device.
  When you browse, Voice requests covers from the podcast providers.
  When you open a series, Voice asks its provider for details and episodes. Voice checks for new episodes
  when you open a series in your library. If you play a sample, stream or download, the audio host receives the request.
  Podcast providers can include ads in the audio.
- Links: the website that opens in your browser.

## Backups

If backups are on on your phone, Android backs up Voice's data, like your library, progress and bookmarks, to your
backup account, on most phones your Google account. The login to an Audiobookshelf server isn't backed up.

## Google Play build

The Google Play build includes Firebase from Google. On GitHub, it is the APK voice-release.apk. The F-Droid build, the
IzzyOnDroid build and voice-foss-release.apk from GitHub contain no Google libraries, and nothing in this section applies
to them.

### Crash reports

When Voice crashes or runs into an error, it sends a report to Firebase Crashlytics, so I can fix it. A report contains
what went wrong, your device model, your Android and app version, a random ID for this installation, and the last lines
of Voice's log, like when a scan started or playback paused. Voice keeps the names of your books and files out of
its log, but an error from Android itself can name the file it happened with.

Crash reports are always on in the Google Play build. Crashlytics deletes them after 90 days.

### Usage analytics, only if you agree

When you set up Voice, it asks if it may collect anonymous usage data. Analytics stays off until you agree, and you can
turn it off anytime in the settings.

With analytics on, Voice sends Google Analytics for Firebase which screens you open and which features you use, like
play and pause, the sleep timer or adding a folder. It never sends the names of your books or files. Google adds your
device model, your Android and app version, your language and an approximate location, like your country, taken from
your IP address. Google keeps this data for at most 14 months.

### Remote settings

When Voice starts, it asks Firebase Remote Config for settings, like whether a new feature is turned on. The request
includes a random ID for this installation and the app version.

### Support and ratings

Supporting Voice runs through Google Play's billing, and the rating prompt opens Google Play's review dialog. Google
handles both under its own privacy policy.

## Who sees the data

Only I see the crash reports and analytics, in the Firebase console. I use them to fix bugs and to decide what to work
on next. I don't sell data, show ads or use data for marketing. Google stores the data for me and may process it
outside the EU. See [Firebase's privacy information](https://firebase.google.com/support/privacy).

Analytics runs on your consent (Art. 6(1)(a) GDPR). Crash reports and remote settings rely on my legitimate interest in
keeping Voice working (Art. 6(1)(f) GDPR).

## Your rights

You can turn analytics off anytime, and uninstalling Voice stops everything. You can ask me what data I have about you,
and have it corrected or deleted. You can also object to its use and complain to a data protection authority.

## Privacy contact

For questions about your data, email Paul Woitaschek at [voice-app@posteo.com](mailto:voice-app@posteo.com).

When Voice starts sending a new kind of data, this page changes with that release.

Last updated: 2026-12-31
