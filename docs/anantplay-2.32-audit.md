# AnantPlay 2.32.0 vs StreamHub — audit and integration log

Date: 2026-12-13
Target base: `feature/github-website-sync`
Experiment branch: `experiment/anantplay-2.32-audit-integration`

## Audit scope / evidence

Compared upstream AnantPlay 2.32.0 release notes and source architecture with StreamHub's WebView/player code, `Sniffer.java`, `Warp.java`, and `assets/frame.js`. This is a source-level audit; Android device behavior and APK build are not yet validated.

## Key findings

### 1. Site scripts refreshed remotely (upstream 2.32.0)
Upstream `Scripts.java` uses four site-driving scripts (`frame.js`, `roles.js`, `spatnav.js`, `autosearch.js`), refreshes at app startup and every 6 hours, and keeps cached scripts in app-private storage. It restricts script base URL to HTTPS and the upstream built-in index. Failed/empty/HTML responses do not replace a cached working script.

**StreamHub decision:** high potential value for rapidly fixing site parser/navigation, but do NOT wire remote JavaScript from user-added website catalogs or arbitrary index JSON: these scripts execute in pages with app bridge exposure. Future integration should use a repository-owned HTTPS endpoint, explicit host/source trust, content integrity/version checks, atomic writes, size/time limits, and bundled/local fallback. Deferred pending implementation of those safety controls.

### 2. Passive player scan / settings overlay (implemented in this branch)
StreamHub's `assets/frame.js` contained fallback scans that automatically invoked `viaAudio()` and `viaSettings()`, opening player panels during a passive scan. This can alter page UI, surface/cover settings overlays, and make scan actions resemble user clicks.

**Change:** removed the automatic calls; passive scans still inspect already-visible and DOM-backed lists, select controls, headings, details, and the dedicated server/source menu path. This deliberately trades some coverage of languages/sources hidden behind generic player settings for a safer non-invasive scan. The helper functions remain in file for possible explicit/user-initiated paths.

### 3. Quality labels
Upstream 2.32.0 release notes identify a fix where quality lists could contain playback speed or skip timings. StreamHub's frame scanner already had heading/row exclusions and rejected numeric seek-like options. I added upstream's narrowly-scoped `stopHeadRe` boundary for `Playback speed` / `Speed` headings so those sections delimit quality rows rather than contaminating the quality list. This is a source-level change; site-specific validation is still needed.

### 4. WARP connection
Upstream 2.32.0 says it tries candidate addresses concurrently and bounds page wait to about 8 seconds. StreamHub `Warp.java` has generation-safe helper lifecycle, routing and bypass list; the concurrency optimization is not yet ported. A safe port needs review of the actual address discovery/bootstrap code and cancellation/timeout behavior before changing this sensitive networking path.

### 5. Sniffer and native handoff
StreamHub `Sniffer.java` contains safeguards for promo/preroll path patterns, stale requests across episode switches, host/folder relation, MP4 size probing (>100 MB), and preserving request headers. These are fork-specific protections against ads/old streams being handed to the native player. They should be retained; upstream code should not be copied wholesale over this component.

### 6. Low-memory / adblock optimization
Upstream reports smaller artwork usage for low-memory devices and lower adblock-list memory usage. StreamHub's home poster cache previously capped at up to 64 MB on every device. This branch adds upstream-style device detection (low-RAM flag, <1.5 GB total RAM, or <128 MB app heap) and lowers that cache to at most 8 MB on low-memory devices. Memory-pressure eviction also begins at the less severe running-low level for those devices. The existing StreamHub layout/catalog is otherwise left intact.

## Change log

- [x] Create isolated experiment branch from `feature/github-website-sync`.
- [x] Prevent passive scan from auto-opening generic Audio and Settings menus in `assets/frame.js`.
- [x] Deep compare quality/audio/subtitle scan paths; add `stopHeadRe` boundary for playback-speed headings. Device/site-specific parser validation remains.
- [x] Port upstream bounded parallel WARP endpoint startup, retaining StreamHub custom DNS parsing/fallback.
- [ ] Evaluate remote scripts with trust/integrity/offline safeguards; no arbitrary catalog-provided code.
- [x] Port upstream sorted 64-bit domain hashes for adblock lookup (large memory reduction versus String HashSet); preserve bundled fallback and document tiny hash-collision tradeoff.
- [x] Add low-memory detection and reduce decoded Home poster cache cap to 8 MB max on low-memory devices; evict earlier on memory pressure.
- [ ] Run static/source checks and GitHub Actions build; report outcome.
- [ ] Device validation: Cloudflare challenges, source/audio/subtitle list, ad-vs-main stream handoff, WARP route, phone/TV layouts.

## Current validation status

The passive-scan guard, quality-heading boundary, hashed AdBlock storage with bundled fallback, bounded-parallel WARP startup with custom DNS retained, and low-memory poster-cache tuning are committed to the experiment branch. GitHub Actions build is running; no Android device test has yet been observed. Do not treat this branch as stable or merge-ready until CI and device checks pass.
