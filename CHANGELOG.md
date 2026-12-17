# Changelog

## Unreleased

### Removed
- Removed the optional self-hosted media-library integration; StreamHub continues to use its public catalog, website sources and provider addons.
- Cleared retired server credentials on first launch while preserving existing Cast pairing secrets.

Only the current version is kept here: each `vX.Y.Z` tag publishes the TV and Android APKs, and this section becomes the release notes.

## 2.27.2-streamhub.1

### ✨ New
- StreamHub Player can load external subtitle files from device storage: SRT, VTT, ASS and SSA.
- Site-player subtitle tracks discovered in the page are passed to the native player with their labels.
- Ported AnantPlay 2.27.2's expanded server, audio-language and subtitle discovery from streaming pages.

### 🐛 Fixed
- Loading a local subtitle keeps the current playback position and replaces the previously selected external subtitle.

## 2.24.0

### ✨ New
- **MyAnimeList and AniList.** *Settings, Player*: connect your account on its own sign-in page. An anime episode you watch to 80% in the player sets your progress there, and the last episode completes the show.
- **Subtitle addon.** *Settings, Player, Subtitle addon*: a Stremio subtitle addon to ask before OpenSubtitles, for a language OpenSubtitles lacks.
- **Sinhala subtitles** draw with a bundled Sinhala font on devices that have none, and a subtitle the addon is still making is asked for again. From dictationb1's pull request #34.
- **The loading cats are back, if you want them:** *Settings, Sites, Loading screen, Cats*. The spinner stays the default, and the cats stay off when the device's animations are off.

### 🐛 Fixed
- **Fire TV: you can type in Search again.** OK on the search box opens the keyboard instead of searching an empty box.
- An anime's page lists all your favorite sites, also the ones you typed in yourself.
