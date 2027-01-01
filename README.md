# GemaMusic MC (Fabric 1.21.11)

Client-side Minecraft Java 1.21.11 Fabric mod for searching and streaming YouTube Music inside the game, built on the GemaMusic InnerTube audio engine and LWJGL OpenAL.

## Highlights

- 100% client-side mod for **Minecraft 1.21.11 (Fabric)**, Java 21.
- Runs on both **PC** and **Zalith Launcher (Android)** without native audio library crashes:
  - Uses Minecraft's existing **LWJGL OpenAL** context for 2D stereo music streaming.
  - Bundles pure-Java **Concentus** (Opus) and **JLayer** (MP3) via Fabric Jar-in-Jar.
- Uses the GemaMusic YTMusic InnerTube search + full-length stream resolver (`WEB_REMIX`, `ANDROID_VR 1.60.19`, `ANDROID 21.26.364`, `VISIONOS 1.02`, and Piped fallback).
- Optional custom API override in `config/gemamusicmc.json`.
- Touch-friendly in-game UI for searching, playing, queuing, volume control, looping, HUD toggle, and auto-muting Minecraft BGM.

## Controls (PC & Zalith Launcher)

- Press **`M`** (customizable in Controls) or type **`/gm`** in chat (handy on Zalith Launcher touch controls) to open the GemaMusic Player UI.
- Press **`P`** to play/pause, **`]`** for next track.

## Build via GitHub Actions

Push this repository to GitHub (`main` branch). The workflow `.github/workflows/build-mod.yml` compiles the Fabric JAR with Java 21 and Gradle 8.14 and uploads `GemaMusicMC-1.0.0-1.21.11-fabric-jar` under **Actions -> Artifacts**.

Drop the built `gemamusicmc-1.0.0+1.21.11.jar` into your Zalith Launcher `mods/` folder alongside **Fabric API** for 1.21.11.
