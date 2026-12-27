# Legado source compatibility

This document describes the behavior implemented in Tsundoku, not the full Legado specification. Unknown fields remain in the original imported JSON so support can be expanded without requiring users to re-import sources.

## Source types

| `bookSourceType` | Legado type | Tsundoku status |
|---:|---|---|
| 0 | Novel | Supported adapter path; individual rules may still be unsupported |
| 1 | Comic | Preserved on import, disabled by default, not executable |
| 2 | Audio book | Preserved on import, disabled by default, not executable |
| 3 | Music | Preserved on import, disabled by default, not executable |
| 4 | Video | Preserved on import, disabled by default, not executable |
| Other | Unknown | Preserved, disabled by default, not executable |

The current `BookSource` interface and reader content model are novel-oriented. Importing a non-novel source must not imply that its content type is supported.

## Rule coverage

| Area / field | Current implementation |
|---|---|
| `searchUrl` | Basic URL interpolation, page placeholders, and URL options |
| URL options | GET/POST, body, charset, headers, retry count |
| `ruleSearch.bookList/name/author/intro/coverUrl/bookUrl` | Basic HTML selectors and JSONPath paths |
| `ruleExplore` | Static explore URL and basic list rules; dynamic category grammar is incomplete |
| `ruleBookInfo.name/author/intro/coverUrl/tocUrl` | Used by the details flow |
| `ruleBookInfo.init` | Not executed |
| `ruleToc.chapterList/chapterName/chapterUrl/nextTocUrl` | Basic directory parsing and pagination |
| `ruleToc.formatJs/isVolume/updateTime` | Not implemented |
| `ruleContent.content/nextContentUrl/replaceRegex` | Basic content extraction, next-page collection, and replacement |
| `ruleContent.webJs/sourceRegex/title/imageStyle` | Not fully implemented |
| `@js:` / `<js>` | Restricted Rhino subset; not a drop-in full Legado JS runtime |
| `java.put/get` | In-memory per-source runtime state; reset when the source configuration changes or the source is deleted |
| `java.ajax` | Basic request bridge; full Legado request-option compatibility is not implemented |
| Cookie login | OkHttp cookie state is partitioned by source ID; WebView's platform CookieManager remains a shared browser store |
| Regex post-processing | RE2/J linear-time engine; look-around and backreferences outside RE2 syntax are unsupported |

## Compatibility principles

- Import preserves original JSON fields even when Tsundoku does not yet execute them.
- Unsupported source types are disabled by default and rejected by the novel adapter with an explicit message.
- Unsupported rule syntax should be reported rather than silently interpreted as an empty result wherever possible.
- A field marked as supported means the current implementation has a code path; it does not guarantee compatibility with every expression accepted by upstream Legado.
