# Modrinth Project Description

## Title

TubeOverlay

## Summary (short description for the form)

Search YouTube inside Minecraft and watch videos in a draggable, resizable overlay without leaving the game. Client-side Fabric mod for Minecraft 26.4.1.

## Description (paste into the Modrinth body)

**TubeOverlay** is a client-side Fabric mod for Minecraft 26.4.1 that lets you search YouTube and watch videos in a draggable, resizable overlay without leaving the game. It is a search-only browser: no home feed, no recommendations, and no Shorts shelf.

### Features

- Search YouTube from an in-game modal with results only.
- Play videos in a resizable, draggable overlay inside Minecraft.
- Or keep the default browser handoff and open the official watch page.
- Search with a YouTube Data API v3 key, optional Google sign-in, or `yt-dlp` search without a Google account.
- Automatic `yt-dlp` search fallback if an API search fails, such as a revoked key or used-up quota.
- Cookie fallback for `yt-dlp`: if the selected browser cookie store or cookies file cannot be read, playback and search retry without cookies.
- HUD and pause-screen overlay support, play/pause, seek bar, audio-only mode, and volume that follows Minecraft's Master and Music sliders.
- Configurable overlay layout saved as fractions of the GUI size, so it survives resolution and GUI scale changes.

### Requirements

- Minecraft 26.4.1, Java Edition
- Fabric Loader 0.20.1 or newer
- Fabric API 0.170.0+26.4.1 or newer
- Java 25
- `yt-dlp` and `FFmpeg` for in-game overlay playback and `yt-dlp` search. They are not bundled; keep `yt-dlp` updated.

### Installation

1. Install Fabric Loader, Fabric API, and Java 25.
2. Put `tubeoverlay-0.1.0.jar` in your Minecraft `mods` folder.
3. Install `yt-dlp` and `FFmpeg` and make sure both are on `PATH`, or set their paths in Settings.
4. Launch the game, press `Y` to open TubeOverlay, and open Settings.

### Setup

**For search with the official API:** create a YouTube Data API v3 key in Google Cloud Console and paste it into **Settings > YouTube access > YouTube Data API key**. Save and search. No sign-in is needed.

**For search without any Google account:** turn **yt-dlp search** on in Settings and accept the warning. This uses the external `yt-dlp` program and returns one page of up to 20 results.

**For in-game playback:** turn **Direct overlay** on in Settings and accept the warning. The YouTube Data API cannot return playable video streams, so direct playback always uses `yt-dlp` to resolve streams and `FFmpeg` to decode them. Choose a max height if needed (480p by default). Press Save and pick a result.

**For cookies:** cookies are optional and only help when YouTube asks for a sign-in or bot check. Set **Cookies** to a signed-in browser, or enter the path to a Netscape format `cookies.txt` file. Enter a path only; pasted cookie contents are rejected. A browser source takes priority over a file.

### Usage

- Press `Y` in game to open the search screen. You can rebind it in Minecraft controls.
- Search and click a result. With Direct overlay off, it opens on YouTube in your browser. With Direct overlay on, it plays in the overlay.
- Use **Arrange** or drag the overlay edges and corners to reposition and resize it.
- Overlay controls: play/pause, seek bar with timestamps, audio-only toggle, open in browser, volume readout, and close.
- Volume follows Minecraft's **Master** and **Music** sliders.

### Configuration

Settings are stored in `config/tubeoverlay.json`. Important options:

- `youtubeApiKey`: YouTube Data API v3 key for search.
- `ytDlpSearch`: use `yt-dlp` for search instead of the API.
- `experimentalDirectOverlay`: enable in-game playback.
- `ytDlpPath` and `ffmpegPath`: executable names or paths.
- `directMaxHeight`: decoded video height cap, default 480.
- `ytDlpCookiesBrowser` and `ytDlpCookiesFile`: optional cookies source.
- `showOnHud`, `showOnPauseScreen`, `audioOnly`: display and playback toggles.

### Troubleshooting

- **Opens my browser instead of the overlay:** turn **Direct overlay** on in Settings, save, and pick the video again.
- **Chrome cookie error:** Chrome locks or encrypts its cookie database (`Could not copy Chrome cookie database`). The mod retries without cookies, so public videos should still play. Set Cookies to Off to skip the failed attempt, or use a `cookies.txt` file if YouTube asks for a sign-in check.
- **`yt-dlp` or `FFmpeg` not found:** install both, add them to `PATH`, or set their full paths in Settings.
- **API key revoked or quota used up:** search retries with `yt-dlp` automatically. If you remove the key entirely, turn **yt-dlp search** on so search stays enabled.
- **Bot check:** update `yt-dlp`; if it persists, use cookies from a signed-in browser or a fresh `cookies.txt`.

### Limits and Warnings

- Direct in-game playback and `yt-dlp` search use external programs to extract or scrape YouTube data. This is not endorsed by YouTube and may violate the YouTube Terms of Service.
- **Use at your own risk.** You are solely responsible for how you use TubeOverlay, for following the YouTube Terms of Service, and for following the laws that apply to you. MusoZorin and TubeOverlay are not responsible or liable for any account action, strike, suspension, loss, or damage that results from using this mod or the external tools it runs. The game asks you to accept this warning before you can turn on Direct overlay or `yt-dlp` search. If you do not accept it, leave both off.
- TubeOverlay is provided "as is", without warranty of any kind. See the LICENSE file for the full MIT warranty and liability disclaimer.
- TubeOverlay does not bypass DRM, paid content, private videos, or region locks.
- `yt-dlp` search returns a single page and has no Next page.
- The YouTube Data API allows 100 search requests per day per Google Cloud project.
- Keep API keys, OAuth secrets, and cookie data out of screenshots, shared configs, and commits.
- TubeOverlay is not affiliated with, endorsed by, or sponsored by YouTube, Google, Mojang, Microsoft, GitHub, or Modrinth.

### Credits

- **MusoZorin**: creator and maintainer.
- Thanks to **GitHub** and **Modrinth**.

### License

MIT License. See the LICENSE file in the repository.
