# LightChat

A tiny, fast, ChatGPT-style AI chat client for Android. Bring your own API key and talk to any OpenAI-compatible provider — the whole app is **under 2 MB** (R8 release build ~1.5 MB), built with zero third-party libraries.

## Why LightChat

- **Tiny** — a few MB, not a few hundred. No bloat, no bundled AI runtimes.
- **Private** — no analytics, no tracking, no third-party services. Your chats and keys stay on your device.
- **Yours** — connect any OpenAI-compatible endpoint: OpenRouter, Kilo, a local llama.cpp server, anything that speaks `/v1/chat/completions` (and `/v1/responses` for codex-style agents).

## Features

**Chat**
- Streaming responses with live typing display
- Markdown rendering: tables, code blocks (copy / save as file), quotes, nested lists
- Inline images in replies — tap to view, share, or save
- Message actions: copy, edit, regenerate; Retry clears the old error before retrying
- Enter sends, Shift+Enter makes a new line
- Selectable text everywhere
- Wider reply bubble — long answers use nearly the full screen width
- Auto context compression: when a chat crosses the context budget (Settings, default ~24k chars), older messages are folded into a background summary call; the first message and the last four stay verbatim, and a failed summary call falls back to the plain history. Set 0 to disable
- Auto-retry on resume: a stream that died while the app was backgrounded is retried once when you come back

**Files & attachments**
- Attach files, images, or camera photos
- Built-in PDF and DOCX text extraction — hand-rolled parsers
- Scanned / garbled PDFs are detected automatically and sent as page images instead
- Attachments show size caps and safe file names

**Models & providers**
- One-tap model list fetching per provider
- Model picker with search and horizontal provider filter chips
- Per-provider allowed-models whitelist
- Per-provider custom headers (e.g. HTTP-Referer / X-Title for OpenRouter)
- 180-second first-chunk and idle timeouts for slow reasoning models

**Routing & failover**
- Provider priority with auto failover — busy or rate-limited providers are skipped automatically
- Named combos: one ordered chain per combo, edited in place — drag a row onto another to reorder (arrows still work), rename combos, no model cap
- Test all: sends one real request per model in a combo (with a one-tap confirm for big runs) and the results persist globally
- One auto strategy: the chain runs in Test-all order — Ready fastest first, then rate-limited Ready, then untested, Failed last
- Combo test results also order the model picker's combo row; a combo keeps fallback inside itself
- Last-reply marker in the model picker, per-provider stats with time decay

**Organise**
- Chat folders / projects with collapsible sidebar groups
- Sidebar search with date grouping (Today / Yesterday / Previous 7 / 30 days / Older)
- Manual web search toggle (one message at a time) with source links; search APIs (Brave, Tavily, Serper.dev, Exa) run one at a time by default so each search spends only one provider's quota, rotate to spread quota further, and each can be switched off with a tickbox (an optional parallel race mode trades quota for speed)
- System prompt saved per chat

**Trust & debugging**
- Crash-safe saves with corrupt-file backups
- On-screen Logs screen with a shareable `debug.log` trace
- Failed provider responses are not a dead end: the first 200 characters of an unparseable response body are logged to the trace

## Build

```
./build.sh
```

Requires JDK 17, kotlinc, and Android SDK build tools (aapt2, d8, zipalign, apksigner). Paths are configured at the top of the script. No Gradle — the build is a plain Kotlin compile, so it stays reproducible and fast. Dependencies are fetched on the first build: OkHttp 4.12.0, org.json, and androidx RecyclerView 1.2.1 (with its support jars) from Google Maven.

## Releases

Grab the latest signed APK from the [Releases](https://github.com/Maynul-haque/lightchat/releases) page.

**Current build: v1.5.4 (versionCode 70)** — the last fully working release. Builds after v1.5.4 were rolled back and are no longer published; use v1.5.4. Verify the signing certificate SHA-256 matches `7ccf82f03ad2bf97724ed65377770617f4f65739915339dd7d417385da9eb97d`.

## License

LightChat is free software under the [AGPL-3.0](LICENSE).
