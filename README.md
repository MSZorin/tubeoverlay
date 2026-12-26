# TubeOverlay

[![Minecraft](https://img.shields.io/badge/Minecraft-26.4.1-62B479?style=flat-square)](https://www.minecraft.net/)
[![Loader](https://img.shields.io/badge/Fabric-0.20.1-DBA463?style=flat-square)](https://fabricmc.net/)
[![Java](https://img.shields.io/badge/Java-25-ED8B00?style=flat-square)](https://jdk.java.net/25/)
[![License](https://img.shields.io/badge/License-MIT-blue?style=flat-square)](LICENSE)

A client-side Fabric mod for Minecraft 26.4.1 that lets you search YouTube and watch videos in a draggable, resizable overlay without leaving the game. Search results only: no home feed, no recommendations, no Shorts shelf.

- **Browser handoff (`BROWSER`):** Opens the official YouTube watch page in your system browser and shows a handoff card in the overlay.
- **In-game overlay (`DIRECT`, experimental):** Resolves streams with external `yt-dlp` and decodes video and audio with `FFmpeg` inside Minecraft.
- **Search your way:** Use a YouTube Data API v3 key, optional Google sign-in, or `yt-dlp` search without any Google account. If an API search fails on its first page, for example because a key was revoked or its quota ran out, search retries with `yt-dlp` automatically.
- **Cookie fallback:** If `yt-dlp` cannot use the selected browser cookies or a bad `cookies.txt` path, playback and `yt-dlp` search retry once without cookies. Public videos work without cookies.

## Requirements

| Item | Version / Notes |
| --- | --- |
| Minecraft | 26.4.1, Java Edition |
| Fabric Loader | 0.20.1 or newer |
| Fabric API | 0.170.0+26.4.1 or newer |
| Java | 25 |
| `yt-dlp` and `FFmpeg` | Only needed for in-game overlay playback and `yt-dlp` search. Not bundled. Keep `yt-dlp` updated. |

The mod is client-side only. It does not need to be installed on a server.

## Installation

1. Install Fabric Loader, Fabric API, and Java 25 for Minecraft 26.4.1.
2. Download `tubeoverlay-0.1.0.jar` from the releases page or Modrinth.
3. Put the jar in your Minecraft instance `mods` folder.
4. For in-game playback, install `yt-dlp` and `FFmpeg` and make sure both commands work from a terminal, or set their full paths in Settings.

## Setup

### Search with the YouTube Data API (recommended)

This is the simplest search setup and needs no Google sign-in.

1. Open Google Cloud Console and create or select a project.
2. Enable **YouTube Data API v3**.
3. Open **APIs and Services > Credentials > Create credentials > API key**.
4. In Minecraft, press `Y`, open **Settings**, paste the key into **YouTube Data API key**, and press **Save**.
5. Type a query and press **Search**.

Keep API keys out of screenshots, shared configs, and commits.

### Search with Google sign-in (optional)

Sign-in is only used for search, and a saved API key takes priority.

1. Configure an OAuth consent screen as **External**, add your account as a test user, and add `https://www.googleapis.com/auth/youtube.readonly`.
2. Create a **Desktop app** OAuth client ID. New Desktop clients do not need a client secret.
3. Paste the client ID in **Settings**, save, and press **Sign in**.
4. Approve access in your browser. The mod receives the callback on `http://127.0.0.1:<ephemeral-port>/callback`.
5. Sign-in uses PKCE and the loopback flow. Tokens are stored locally in `config/tubeoverlay-tokens.json`. Signing out deletes that file and requests token revocation.

The OAuth consent screen is read-only. Test-mode consent screens expire every 7 days.

### Search with yt-dlp (no API key)

1. Open **Settings** and turn **yt-dlp search** on. Accept the warning.
2. Make sure `yt-dlp` works from a terminal, or set its path in Settings.
3. Search as usual. No Google account or API key is used.

`yt-dlp` search returns one page of up to 20 results. It cannot load a Next page. It scrapes YouTube and may break when YouTube changes, so keep `yt-dlp` updated.

### In-game playback (Direct overlay)

1. Open **Settings** and turn **Direct overlay** on. Read and accept the experimental warning.
2. In the same Settings screen, check **yt-dlp executable path** and **FFmpeg executable path**. The defaults `yt-dlp` and `ffmpeg` work when both are on `PATH`. Surrounding quotes around a pasted path are removed automatically.
3. Choose **Max height** if you want a different decode size: 240p, 360p, 480p (default), 720p, or 1080p. The overlay keeps the source aspect ratio and caps the height.
4. Press **Save**, search, and pick a result.

Direct mode does not use the YouTube Data API for playback. The API only returns search metadata; it cannot return playable video streams. `yt-dlp` resolves the stream URLs and `FFmpeg` decodes them.

### Cookies (optional)

YouTube sometimes asks `yt-dlp` for a sign-in or bot check. Cookies can help.

- **Cookies** cycles through Off, Chrome, Firefox, Edge, and Brave. A browser source takes priority over a cookies file.
- **Cookies file path** accepts the path to a Netscape format `cookies.txt` file, not the file contents. Pasted cookie contents are rejected in Settings and cleared when the config loads.
- If the browser cookie store cannot be read, `yt-dlp` retries once without cookies. Public videos still play.
- Cookie data is never logged.

## Usage

- Press `Y` in game (with no screen open) to open the search screen. You can rebind the key in Minecraft controls under **Miscellaneous**.
- Search, then click a result to play it. With Direct overlay off, the video opens on YouTube in your browser and the overlay shows a handoff card. With Direct overlay on, the video starts in the overlay.
- Use **Arrange** to move and resize the overlay. You can also drag the overlay from anywhere in its header area, or drag any edge or corner to resize it. The layout is stored as fractions of the GUI size and saved when you let go.
- The HUD overlay is display-only during normal play. On the pause screen the overlay is interactive.
- Overlay controls: play/pause, seek bar with timestamps, audio-only toggle, open in browser, volume readout, and close.
- Volume follows Minecraft's **Master** and **Music** volume sliders. Adjust those sliders in Minecraft options to change playback volume.
- Audio-only mode plays the audio pipe without video. It is saved in the config and can be toggled from the overlay or Settings.
- On the pause screen, dragging the overlay moves it, and dragging an edge or corner resizes it. Clicking the overlay controls works there too.

## Configuration

Settings are stored in `config/tubeoverlay.json`. Missing or out-of-range values are sanitized when loaded. Secrets are never logged.

| Key | Default | Meaning |
| --- | --- | --- |
| `youtubeApiKey` | `""` | YouTube Data API v3 key used for search. |
| `googleClientId` | `""` | Optional Google OAuth Desktop client ID. |
| `googleClientSecret` | `""` | Optional OAuth client secret, sent only when non-blank. |
| `overlayX`, `overlayY`, `overlayWidth`, `overlayHeight` | `0.5`, `0.0`, `0.5`, `0.5` | Overlay rectangle as fractions of the GUI size. Default is the top-right quarter of the screen. |
| `showOnHud` | `true` | Draw the overlay on the HUD during playback. |
| `showOnPauseScreen` | `true` | Show the interactive overlay on the pause screen. |
| `audioOnly` | `false` | Start direct playback in audio-only mode. |
| `experimentalDirectOverlay` | `false` | Enable in-game playback with `yt-dlp` and `FFmpeg`. |
| `ytDlpSearch` | `false` | Search with `yt-dlp` instead of the YouTube Data API. |
| `ytDlpPath` | `"yt-dlp"` | `yt-dlp` executable name or full path. |
| `ffmpegPath` | `"ffmpeg"` | `FFmpeg` executable name or full path. |
| `ytDlpCookiesBrowser` | `""` | Empty for Off, or `chrome`, `firefox`, `edge`, or `brave`. |
| `ytDlpCookiesFile` | `""` | Path to a Netscape format `cookies.txt`. Used only when no browser is set. |
| `directMaxHeight` | `480` | Max decoded video height, clamped to 240 through 1080. |

## Troubleshooting

### It opens Chrome / my browser instead of the overlay

Direct overlay is off by default. Open **Settings** and turn **Direct overlay** on, accept the warning, and press **Save**. If you want a video in the overlay, pick it again after enabling direct mode.

### "yt-dlp could not resolve this video" with a Chrome cookie error

The full message is usually `Could not copy Chrome cookie database` (yt-dlp issue 7271). Chrome locks or encrypts its cookie database, so `yt-dlp` cannot read it. TubeOverlay now retries once without cookies, so public videos should still play. To avoid the failed first attempt, set **Cookies** to Off in Settings, or use a `cookies.txt` file.

### YouTube asks for a sign-in or bot check

Update `yt-dlp` first. If it still happens, set **Cookies** to a browser where you are signed in to YouTube, or use a valid `cookies.txt` file. A browser source takes priority over a cookies file. Browser cookies can still fail on some Chrome installs, so a fresh `cookies.txt` exported from a signed-in browser is often more reliable.

### `yt-dlp` or `FFmpeg` was not found

Install both programs, add them to `PATH`, or enter their full executable paths in Settings. You can test them in a terminal with `yt-dlp --version` and `ffmpeg -version`.

### API key was revoked, disabled, or out of quota

The YouTube Data API allows 100 search requests per day per project. If an API search fails on its first page, search retries with `yt-dlp` automatically. If you remove the API key entirely, turn **yt-dlp search** on in Settings so search stays enabled.

### Black or empty video area

Try audio-only mode from the overlay or Settings. If audio plays but no video appears, your `FFmpeg` build may lack the decoder or rawvideo support needed by direct mode. Update `FFmpeg` and `yt-dlp`, then try again.

### Search result clicks do not react

This was fixed in 0.1.0: Minecraft 26.4.1 remaps left click to button `1`, and the mod now uses `MouseButtonEvent.isLeftMouse()`. Make sure you are using the latest jar.

## Build from Source

You need JDK 25 and a working Gradle wrapper. From the project root:

```bash
export JAVA_HOME=/path/to/jdk-25
./gradlew test
./gradlew clean build
```

On Windows PowerShell:

```powershell
$env:JAVA_HOME = 'C:\path\to\jdk-25'
.\gradlew.bat test
.\gradlew.bat clean build
```

The built mod jar is written to `build/libs/tubeoverlay-0.1.0.jar`. The sources jar is written next to it.

### Verification status

- `gradlew --offline clean build` succeeds with JDK 25.0.5.1, Gradle 9.8.0, and Fabric Loom 1.19.7.
- 93 unit tests pass, 0 failures.
- The real `yt-dlp` cookie fallback was checked directly on this machine with `yt-dlp` 2026.12.12: with Cookies set to Chrome the first attempt failed with the Chrome cookie database error, and the automatic retry without cookies resolved video and audio.
- The mod was not launched in Minecraft by automated tests for an end-to-end run of the in-game UI, OAuth round trip, or direct video rendering. Test those in game before reporting or assuming they work.

## Project Structure

```text
build.gradle, settings.gradle, gradle.properties   Gradle and Fabric Loom setup
src/main/java/dev/tubeoverlay/
  TubeOverlayClient.java       Client entrypoint, keybind, HUD, pause-screen wiring
  config/TubeOverlayConfig.java  Config load, sanitize, save, cookie validation
  oauth/OAuthManager.java      Loopback + PKCE OAuth, token storage, refresh, revoke
  oauth/OAuthTokenSet.java     Persisted token fields
  oauth/Pkce.java              PKCE verifier and challenge helpers
  overlay/OverlayLayout.java   Normalized overlay rectangle and pixel clamping
  overlay/OverlayController.java  Overlay rendering, controls, drag and resize gestures
  playback/PlaybackManager.java   Playback state machine and video frame upload
  playback/DirectPlaybackSession.java  FFmpeg processes, pipes, audio line, frame queue
  playback/YtDlpResolver.java  yt-dlp resolve command, JSON parsing, HTTP headers
  screen/SearchScreen.java     Search modal and result list
  screen/SettingsScreen.java   Settings screen with draft values and validation
  screen/ArrangeOverlayScreen.java  Overlay arrange mode
  youtube/YouTubeClient.java   YouTube Data API v3 search and video details
  youtube/SearchService.java   API or yt-dlp search routing with API fallback
  youtube/YtDlpSearch.java     yt-dlp search command, runner, JSON lines parser
src/main/resources/
  fabric.mod.json              Mod metadata, dependencies, entrypoint
  assets/tubeoverlay/lang/en_us.json  English UI strings
src/test/java/dev/tubeoverlay/  Unit tests for non-Minecraft logic
```

## Limits and Warnings

- **YouTube Terms of Service:** Direct in-game playback and `yt-dlp` search use external programs to extract or scrape YouTube data. This is not endorsed by YouTube and may violate the YouTube Terms of Service. `yt-dlp` and `FFmpeg` are not bundled with TubeOverlay. Keep `yt-dlp` updated, because changes on YouTube can break resolution at any time.
- **Use at your own risk:** You are solely responsible for how you use TubeOverlay, for following the YouTube Terms of Service, and for following the laws that apply to you. MusoZorin and TubeOverlay are not responsible or liable for any account action, strike, suspension, loss, or damage that results from using this mod or the external tools it runs. The game asks you to accept this warning before you can turn on Direct overlay or `yt-dlp` search. If you do not accept it, leave both off.
- **No warranty:** TubeOverlay is provided "as is", without warranty of any kind. See [LICENSE](LICENSE) for the full MIT warranty and liability disclaimer.
- **DRM and paid content:** TubeOverlay does not bypass DRM, paid content, private videos, or region locks. Such videos fail with an error.
- **API quota:** The YouTube Data API gives 100 search requests per day per Google Cloud project. When the quota is used up, search falls back to `yt-dlp` if it is installed.
- **Search limits:** `yt-dlp` search returns a single page of results and has no Next page. The YouTube Data API supports multiple pages.
- **Window focus and background playback:** Direct playback is tied to the game window. It is not a system-wide media player. Closing the game stops playback.
- **Secrets:** Keep your YouTube API key, OAuth client secret, `cookies.txt`, and exported cookie data out of screenshots, shared configs, and commits. The cookies file field accepts a path only.
- **Not affiliated:** TubeOverlay is not affiliated with, endorsed by, or sponsored by YouTube, Google, Mojang, Microsoft, GitHub, or Modrinth.

## Credits

- **MusoZorin**: creator and maintainer.
- Thanks to **GitHub** and **Modrinth**.

## License

MIT License. See [LICENSE](LICENSE).

---

small note: it's still in beta. if you experience any bugs, contact @Musozorin in telegram or make an issue.
