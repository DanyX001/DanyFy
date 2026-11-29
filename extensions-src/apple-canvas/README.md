# Apple Music Canvas (`io.danyfy.applecanvas`)

Animated looping album visuals (**Apple Music Motion Artwork**) for **DanyFy**, working in both **Classic** and **Immersive** Now Playing modes whenever Spotify Canvas isn't available.

## How It Works
1. Whenever Spotify Canvas isn't returned for the active song, DanyFy calls this extension's `canvas.provide` hook.
2. It queries Apple Music's public catalog API (`amp-api.music.apple.com` with `?extend=editorialVideo&views=other-versions`), falling back to iTunes Search and album HTML pages when needed, to find animated `motionDetailSquare` (1:1 square) or `motionDetailTall` (3:4 portrait) artwork—even when explicit/clean/Dolby/deluxe editions differ.
3. It selects an H.264 HLS variant (`.m3u8`) matching your quality preset so DanyFy's ExoPlayer loops cleanly while caching resolved links locally.

## Permissions Declared
- `canvas.provide` — Supplies looping motion visuals to Classic & Immersive Canvas players.
- `network` (`amp-api.music.apple.com`, `itunes.apple.com`, `music.apple.com`, `mvod.itunes.apple.com`, `*.itunes.apple.com`) — Public catalog API lookups and `.m3u8` resolution.
- `storage` — Caches resolved album links and the public web catalog token locally.
- `settings.page` & `notify` — Configure Square (1:1) vs Portrait (3:4), Video Quality, and Clear Cache.
