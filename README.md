# TubeOverlay

[![Minecraft](https://img.shields.io/badge/Minecraft-26.4.1-62B479?style=flat-square)](https://www.minecraft.net/)
[![Loader](https://img.shields.io/badge/Fabric-0.20.1-DBA463?style=flat-square)](https://fabricmc.net/)
[![Java](https://img.shields.io/badge/Java-25-ED8B00?style=flat-square)](https://jdk.java.net/25/)
[![License](https://img.shields.io/badge/License-MIT-blue?style=flat-square)](LICENSE)

A client-side Fabric mod for Minecraft 26.4.1 that adds a search-only YouTube browser and a draggable, resizable overlay player.

- **Default mode (`BROWSER`):** Opens the official YouTube watch page in your system browser and shows a handoff card in the overlay.
- **Experimental mode (`DIRECT`):** Streams video and audio inside the game using external `yt-dlp` and `FFmpeg` pipes.
- **No feed bloat:** Search results only. No home feed, recommendations, or Shorts shelf.

---

## Quick Start

1. Install **Fabric Loader**, **Fabric API**, and **Java 25** for Minecraft `26.4.1`.
2. Drop `build/libs/tubeoverlay-0.1.0.jar` into your `mods` folder.
3. Launch Minecraft, press `Y` to open the search screen, and open **Settings**.
4. Save a **YouTube Data API v3 key** (recommended) or configure optional Google OAuth sign-in.
5. Search, pick a result, and use **Arrange** to position the overlay.

---

## Features

- **Resizable overlay:** Half-screen top-right default, draggable anywhere, resizable from all 4 edges and corners (4 px edge border + grip), saved as GUI fractions.
- **HUD + Pause integration:** Display-only HUD during active playback; interactive overlay on the pause screen.
- **Controls:** Play/pause, seek bar with timestamps, audio-only toggle (skips video pipe), open in browser, volume readout, and close.
- **Dual search backends:** YouTube Data API v3 (`API`) or external `yt-dlp` search (`yt-dlp`, off by default, up to 20 results).
- **Dual playback backends:** System browser handoff (`BROWSER`, default) or external `yt-dlp` + `FFmpeg` pipes (`DIRECT`, off by default).

---

## Setup Guides

### 1. API Key Setup (Recommended, ~2 min)

1. Create or select a project in Google Cloud Console.
2. Enable **YouTube Data API v3**.
3. Go to **APIs and Services > Credentials > Create credentials > API key**.
4. In Minecraft (`Y` > **Settings**), paste the key and save.

Keep your API key out of screenshots, configs shared with others, and commits.

### 2. Optional Google Sign-In (OAuth 2.0)

Only needed if you want OAuth instead of an API key (a saved API key takes precedence).

1. Configure **OAuth consent screen** as **External**, add your account as a test user, and add `https://www.googleapis.com/auth/youtube.readonly`.
2. Create a **Desktop app** OAuth client ID (no client secret required for new Desktop clients).
3. Paste the client ID in **Settings**, save, and click **Sign in**.
4. Approve access in your browser; the mod captures the loopback callback on `http://127.0.0.1:<ephemeral-port>/callback`.

Notes:
- Read-only scope only (no uploads, comments, or channel edits).
- Test-mode consent screens expire every 7 days.
- Changing client ID/secret signs you out and clears stored tokens.
- Sign-out deletes `config/tubeoverlay-tokens.json` and requests token revocation.

---

## Build & Verification

```bash
export JAVA_HOME=/path/to/jdk-25
./gradlew build


small note: it's still in beta. if you experience any bugs, contact @Musozorin in telegram or make an issue.