# Tsundoku (积读)

English | [简体中文](README.md)

An Android multi-source ebook reader inspired by **Mihon**'s library and source management and by the reading experience of [Readest](https://github.com/readest/readest).

Read local EPUB, TXT and PDF files, or aggregate web sources, OPDS catalogs, RSS / Atom feeds and Legado (阅读) book sources. The reader is page-based by default and includes themes, typography controls, annotations, bookmarks, in-book search and a migratable SAF book library.

> The name comes from the Japanese word 「積読」 (*tsundoku*) — buying books faster than one can read them.

---

## Download

- **Stable builds:** [GitHub Releases](https://github.com/crpeer/Tsundoku/releases/latest)
- **Development previews:** [All Releases / Pre-releases](https://github.com/crpeer/Tsundoku/releases)
- Requires Android 8.0+ (API 26+)
- Every release includes an APK and an `.apk.sha256` checksum file. Development previews are signed with the same release key as stable builds and can be installed as upgrades, though features may still change.

---

## Features

### Library

- Mihon-style cover grid with adaptive columns
- Reading progress bars, read chapter counts and recent-reading order
- Filter the library by title or author
- Categories, tags and reading status, with sorting by recent reading / title / author / progress and filtering
- Edit title, author, description, category, tags and manual reading status
- Import local EPUB / TXT / PDF files, or open them directly from a file manager with “Open with Tsundoku”
- Download EPUB / TXT / PDF files from direct HTTP(S) links, detecting redirects, filenames and actual formats while rejecting ordinary web pages
- Batch offline caching for online chapters, with progress, cancellation, retry of failed chapters and per-book / global cleanup
- Book details, custom cover replacement, removal from library and optional `meta.json` retention
- Source switching on book details: searches other sources by title, keeps reading progress and maps chapters, annotations and bookmarks where possible

### Sources

| Type | Description |
| --- | --- |
| Web source | Declarative JSON rules using CSS selectors for search, chapter lists and content, with no coding required |
| Legado (阅读) | Supports single `bookSource` objects and source packs imported directly from JSON files, with filtering before import; supports CSS / XPath / basic JSONPath, sandboxed Rhino JS rules (`@js:` / `<js>` / dynamic search URLs and categories), discovery categories, GET / POST, headers, persistent cookies, in-app WebView login, paginated chapter lists and content replacement |
| OPDS | Standard catalog protocol with folder navigation and automatic download/import |
| RSS / Atom | Treats a subscription feed as a serialized book, with each entry as a chapter |
| Local files | EPUB / TXT / PDF |

“Add Source” uses the system file picker to read a JSON file directly, without copy-pasting. Manual editing/pasting remains available under the advanced option; the example template is display-only and is never prefilled into the input. The Discover and source-management screens prefer each site's icon when available.

### Search and updates

- Concurrent global search across all enabled sources, with per-source progress, results and failure states; sources with results are automatically moved to the top
- Optional “only show sources with results” filter; tapping a result opens details and adds the book to the library
- Refresh source catalogs and check feeds for updates; the latest scan results and timestamp survive app restarts
- In-app WebView login from source management / Discover lets users enter site credentials on the site's login page, then syncs and persists cookies for network requests
- In-book search across cached chapter text

### Reader

- **Page-based horizontal reading by default**, with whole-chapter scrolling available in reader settings
- Reader settings can be applied to “Global default” or “This book only”; each book can override settings independently and be reset to follow global defaults again
- Tap zones (default three-column, L-shaped, Kindle-style, edge, left/right or disabled) and horizontal swipe navigation
- Volume-key navigation: one page at a time in paged mode, one screen at a time in scroll mode
- Page transitions: none / slide / cover / fade
- Themes: system / paper / white / eye-care green / dark
- Typography: font size, line height, paragraph spacing, first-line indent, page margins, letter spacing, word spacing and justified text
- Font families: default / serif / sans-serif / Kai / monospace; font weights; horizontal and vertical writing directions
- TXT: detects UTF-8 / GBK and splits chapters on headings such as `第X章` and `Chapter N`
- EPUB: loads original XHTML and relative resources, preserving images, CSS and footnotes
- PDF: page-by-page rendering and horizontal paging using Android's system `PdfRenderer`
- Table of contents, previous/next chapter and automatic reading-position persistence
- Prefetches the next chapter in the background and caches it for instant navigation
- **Annotations and bookmarks:** long-press selected text to highlight in four colors, add notes, copy or search within the book; includes note editing, an annotation list and bookmarks
- Annotations store the original quote in addition to DOM paths, providing a fallback anchor if layout or DOM structure changes

### Book storage

Books use a Mihon-style “one folder per book” layout, making per-book backups and migration straightforward:

```text
[storage location]/
└── books/
    └── <book title>/
        ├── book.epub | book.txt | book.pdf   original file
        ├── cover.png                         cover image
        ├── meta.json                         progress, bookmarks and annotations
        └── pages/…                          unpacked EPUB chapters
```

- Books are stored in app-private storage by default. Open **More → Book storage location** to select a top-level `Tsundoku` folder via Android's SAF folder picker
- Avoid restricted system folders such as `Documents` and `Downloads`
- Switching locations copies existing books one by one with progress; files in the previous location are retained as a safety backup
- **Storage health check:** read-only scan for missing local book files, missing covers, orphan folders and revoked SAF access; it never deletes files automatically
- Metadata is written into each book's `meta.json` by default and can be moved back to private `meta/` storage in settings
- With an external SAF location, original files, covers, metadata and migrated EPUB pages live in the selected book folders. Newly imported EPUBs in external storage use the app-private `reader-cache` as their unpacked reading cache

References: [Mihon - Storage location](https://mihon.app/docs/faq/storage) · [Mihon - Local source](https://mihon.app/docs/guides/local-source/) · [Mihon - Reader settings](https://mihon.app/docs/guides/reader-settings)

### Backup and restore

- **More → Export backup** writes a versioned, SHA-256-verified ZIP containing the library, cached chapters, sources, progress, annotations, bookmarks and reading settings
- **More → Restore from backup** asks for confirmation first; chapters and annotations for matching books are replaced from the backup while books not present in the backup are kept
- v1 backups do not include original local book files (EPUB / TXT / PDF); those remain in the configured storage location and can be backed up with the book folders

---

## Tech stack

- **Kotlin 2.0.21** + **Jetpack Compose / Material 3**
- **Room:** books, chapters, sources, annotations and bookmarks, with explicit migrations and pre-upgrade backups
- **DataStore:** reader settings
- **OkHttp + Jsoup:** networking and HTML / EPUB / OPDS / RSS parsing
- **kotlinx.serialization:** source rules, Legado configs and `meta.json`
- **Coil:** local and remote cover loading
- **WebView + CSS multi-column pagination:** typography, paging, text selection and highlights
- **Android SAF (`DocumentsContract`):** custom storage locations and file migration
- Hand-written dependency container (`AppContainer`) instead of Hilt / Koin
- No first-party native code and no NDK usage
- Compile / target SDK 36, minimum Android 8.0 (API 26)

```text
app/src/main/java/app/tsundoku/reader/
├── data/
│   ├── import/      TXT / EPUB / PDF importers
│   ├── local/       Room entities, DAOs, migrations and backups
│   ├── net/         HTTP client (encoding detection, downloads)
│   ├── prefs/       reader settings
│   ├── repo/        library, annotation and update repositories
│   ├── source/      source engines (web / legado / opds / rss) and JSON parser
│   └── storage/     book folders, SAF, metadata and storage migration
├── domain/model/    domain models and source rule definitions
├── di/              AppContainer
└── ui/              Compose screens (library / updates / browse / search / detail / reader / more)
```

---

## Build and test

Requirements:

- JDK 17+ (JDK 21 recommended)
- Android SDK Platform 36 and Build-Tools 36
- Gradle is provided by the wrapper (8.14.3)

```bash
# Unit tests and lint
./gradlew :app:testDebugUnitTest :app:lintDebug

# Debug APK
./gradlew :app:assembleDebug

# Output
app/build/outputs/apk/debug/app-debug.apk
```

You can also open the repository root in Android Studio and sync normally.

> If the project path contains non-ASCII characters (for example `D:\CRPEER\编程\Tsundoku`), `gradle.properties` already sets `android.overridePathCheck=true`; otherwise AGP refuses the build.

### Releases and signing

Pushing a `v*` tag runs the Release workflow: unit tests and lint, signed APK build and verification, SHA-256 generation and GitHub artifact build-provenance attestation, then publishing to GitHub Releases. The tag version must match `versionName` in `app/build.gradle.kts`. Tags with suffixes such as `-dev` or `-beta` are automatically published as GitHub Pre-releases.

Repository Actions Secrets required:

- `RELEASE_KEYSTORE_BASE64`: Base64 contents of the release keystore
- `RELEASE_STORE_PASSWORD`: keystore password
- `RELEASE_KEY_ALIAS`: signing key alias
- `RELEASE_KEY_PASSWORD`: signing key password

Local release builds can use the `RELEASE_KEYSTORE_PATH`, `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS` and `RELEASE_KEY_PASSWORD` environment variables, or set `RELEASE_KEYSTORE_PROPERTIES` to a `keystore.properties` file outside the repository. Release builds fail explicitly when signing is not configured, rather than producing an unsigned APK.

---

## Writing a web source

Save the following config as a `*.json` file and choose **Add Source → Import from JSON file**; you can also paste it manually under the advanced option.

```json
{
  "name": "Example Site",
  "base_url": "https://example.com",
  "lang": "en",
  "search": {
    "url": "/search?q={{query}}&page={{page}}",
    "item": ".book-item",
    "title": "h3 a@text",
    "link": "h3 a@href",
    "cover": "img@src",
    "author": ".author@text"
  },
  "chapters": {
    "item": "#list dd a",
    "title": "@text",
    "link": "@href",
    "reverse": true
  },
  "content": {
    "selector": "#content",
    "remove": ["script", "style", ".ads"]
  }
}
```

Rule syntax: `css-selector@attribute`:

| Syntax | Meaning |
| --- | --- |
| `h3 a@text` | Extract text |
| `h3 a@href` | Extract a link and resolve it to an absolute URL |
| `img@data-src` | Extract any attribute |
| `@text` | Text of the element itself |
| `a@text\|\|.title@text` | Candidate selectors; use the first match |

Placeholders: `{{query}}` (URL-encoded) and `{{page}}`.

---

## Roadmap

- [x] Open EPUB / TXT / PDF directly from a file manager and import them into the reader
- [x] Import web / OPDS / RSS / Legado sources and source packs from JSON files
- [x] Versioned full backup / restore (library, sources, progress, annotations, bookmarks, reading settings)
- [x] Cancellable networking, cookies, per-host rate limiting and retries
- [x] Source deletion impact warning and read-only storage health check
- [x] Page-based reading by default, selectable scroll mode, and tap / swipe / volume-key navigation
- [x] In-app text-selection annotations, highlights, notes, bookmarks and page-turn animations
- [x] Mihon-style one-folder-per-book storage, SAF custom storage locations and book migration
- [x] Library categories, tags, reading status, sorting/filtering and book metadata editing
- [x] Per-book reader setting overrides
- [x] Change source on the book-details page
- [x] Sandboxed Rhino JS rules, in-app WebView login and persistent cookies
- [x] Batch chapter downloads and offline cache management (progress, cancellation, cleanup and per-book / global management)
- [x] Download and import EPUB / TXT / PDF from direct URLs
- [ ] Vertical-writing multi-column pagination
- [ ] TTS and read-aloud playback
- [ ] OPDS OpenSearch auto-discovery
- [ ] Sandboxed JavaScript-style extension sources (Mihon-like extensions)

---

## Disclaimer

This project does not bundle or distribute any book content. Sources are added by users; make sure any sources and content you use comply with local laws and the terms of service of the relevant sites.

---

## License

[MIT](LICENSE)
