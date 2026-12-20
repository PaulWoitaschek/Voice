---
name: coding
description: Kotlin conventions for Voice. Use when writing or reviewing Kotlin code.
---

# Kotlin conventions

## Default arguments

Require arguments unless omission has a clear, safe meaning.
Put defaults needed only by tests or previews in their helpers.
When reviewing defaults, check what happens if a caller forgets an argument.
