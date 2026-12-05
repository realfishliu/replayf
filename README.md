# ReplayF

Replay your gameplay in the first person.

Have you ever realized after a match ends that you forgot to turn on recording, or avoided traditional screen recorders like OBS because encoding lowers in-game frame rates?

ReplayF solves this by silently buffering incoming clientbound packets alongside your actual first-person client state during matches on a lightweight background thread. You keep nearly full in-game FPS while still being able to step back into any recorded match offline from your exact original point of view.

ReplayF supports not only Hypixel but also Compmc.

## Features and Highlights

### 1. True First-Person Playback
Captures your exact camera look angles (yaw, pitch, head yaw) along with first-person and third-person perspective toggles.
Records cursor movement and opened inventory or chest/shop interfaces, replaying GUI mouse motion and cursor sprites during playback.
Synthesizes locally triggered feedback such as block break progress, break particles, arm swings, potion effect durations, and client-side sounds.

### 2. Automatic Match Detection
Detects pre-game staging, active match start, and match completion automatically.
Pre-match arena buffering ensures chunks, players, and teams are captured from the moment you join, then automatically trims dead lobby wait time down to the match start.

### 3. Game Mode Filtering and Integration
- **Game Filters**: Choose exactly which game modes ReplayF should record in OneConfig (`BedWars`, `Duels`, `SkyWars`, `Murder Mystery`, `Arcade`, `TNT Games`, `Build Battle`, and `Other Modes`).
- **Saved Notifications**: Toggle whether a chat prompt and OneConfig notification toast appear after a match finishes saving.
- **Native Recording Badge HUD**: Integrated into OneConfig's HUD editor (`ReplayF Recording`) so you can reposition and resize the indicator freely.

### 4. Timeline Control, Notes, and Render Filters
Drag the interactive timeline scrubber to seek to any point in a replay, pause/resume anytime, or cycle playback speeds (`0.50x`, `1.00x`, `1.50x`, `2.00x`).
Protect important replays from automatic storage pruning using **Pin**, and attach custom text **Notes** to label specific moments.
Open **Filters** to toggle vanilla HUD layers (Chat, Tab List, Scoreboard, Titles, Hotbar & HUD, ReplayF Watermark) as well as third-party mod overlays and OneClient HUDs during playback.

![filter](https://cdn.modrinth.com/data/cached_images/fa345a4433ccfe358aabc78869964f64da015ee2.png)

### 5. Bundled Metadata Sharing and Safe Link Import
Click **Share File** in the ReplayF manager to copy the self-contained `.rplus` file directly to your system clipboard so you can paste (`Ctrl+V`) straight into Discord or Explorer.
Click **+ Open Link** or run `/rpf link <url>` to paste a friend's direct HTTPS link (supports direct `.rplus` files plus normalized Dropbox, Google Drive, and GitHub links) and watch immediately after validation.

**Right click the file and click Copy Link on Discord to share with friends!**

## Known Issues and Limitations

Because ReplayF records game packets and client state rather than raw screen video pixels, keep the following behaviors in mind:

1. **Third-Party Live HUD Counters (Such as CPS) Do Not Sync**
   ReplayF does not hook into or spoof internal counters of third-party statistical mods. If you keep overlays like **CPS**, **Keystrokes**, **Ping**, or **FPS** visible while watching a replay, those counters reflect your current live input or playback frame rate rather than your real CPS during the original match.
   To avoid misleading numbers or clutter during playback, use the **Filters** menu in ReplayF to hide external stat overlays while watching replays.

2. **Network Latency Is Preserved As Experienced**
   Because packets are recorded as they arrived at your client during the match, severe lag spikes or packet loss experienced in real time will appear the same way during playback.

3. **Resource Pack and Client Visual Differences**
   Playback renders using your currently loaded resource pack and visual mods, rather than baking textures from the time of recording.

4. **Shared Link Restrictions and Safety**
   For client safety, **+ Open Link** only permits HTTPS URLs up to `100 MB`, blocks local/private network addresses and redirects to insecure protocols, rejects oversized or malformed payloads, and blocks chat click actions during playback.
   Never enter links from untrusted sources. Some cloud preview pages (such as large-file scan warnings) return HTML instead of raw binary data and will be rejected.

## How to Use

### Installation
1. Ensure you are running Minecraft `1.8.9` with Fabric Loader (`0.14.0 or newer`, Ornithe) and OneConfig v1 (`1.4.0 or newer`).
2. Place `replayf-1.0.0+1.8.9.jar` into your `mods` folder.
3. Launch the game. Recorded matches are saved automatically inside `.minecraft/replayf/`.

### Opening ReplayF
- Click **ReplayF** in the top-right corner of the Multiplayer Server Selection screen.
- Click **ReplayF** in the bottom-left corner of the Pause Menu (`ESC`).
- Type `/rpf` in chat (or bind a hotkey under **Keybinds** in OneConfig).

### Commands
- `/rpf` or `/rpf gui`: Open the ReplayF Match Manager.
- `/rpf play [filename]`: Play a specific replay (or the latest recorded match if omitted).
- `/rpf pause`: Pause or resume playback.
- `/rpf filter`: Open the HUD and mod visibility filter screen.
- `/rpf link <https-url>`: Open the link import dialog pre-filled with the provided URL.
- `/rpf exit`: Stop playback and return to your previous screen.

### Sharing and Watching External Replays
- **To Share**: Open `/rpf`, select a replay, and click **Share File**. Paste directly into Discord or any folder with `Ctrl+V`.
- **To Watch**: Open `/rpf`, click **+ Open Link**, paste a trusted HTTPS `.rplus` link, and click **Import & Play**. If you are currently connected to a server, ReplayF will prompt you to confirm disconnecting before starting offline playback.

### Requirements
- **Minecraft**: `1.8.9`
- **Mod Loader**: Fabric Loader (`0.14.0 or newer`, Ornithe 1.8.9 environment)
- **Dependency**: OneConfig v1 (`1.4.0 or newer`)
- **Platform**: Only `Windows` is verified

## Building from Source

```powershell
# Build replayf-1.0.0+1.8.9.jar against an installed OneClient / Ornithe 1.8.9 instance
powershell -ExecutionPolicy Bypass -File scripts/build_oneclient.ps1 -OneClientDir "<path-to-OneClient>"
```

Output JAR is written to `build/libs/replayf-1.0.0+1.8.9.jar`.

## License

Licensed under [LGPL-3.0-or-later](LICENSE).
