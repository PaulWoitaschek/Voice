---
name: coding
description: Kotlin conventions for Voice. Use when writing or reviewing Kotlin functions, constructors and their callers, including tests and previews.
---

# Kotlin conventions

## Default arguments

Make parameters required unless omitting an argument has a clear, safe meaning.
Ask what would happen if a caller forgot the argument.

- Require state that the caller must supply, even when the value can be null.
  For example, require `failure: PlaybackFailure?` so a caller cannot silently hide a playback error.
- Require callbacks for actions the UI offers. An empty callback can leave a button that does nothing.
- A default such as `modifier: Modifier = Modifier` lets callers leave the layout unchanged.
- Keep defaults that let Voice read older data with missing fields.
- Put defaults needed only by tests or previews in their helpers.
  Pass the values that determine the test outcome explicitly.

When reviewing a new or changed default, check the callers that omit the argument.
Check serialization before removing a default from a stored or network model.
Remove defaults that no caller or data format needs.
